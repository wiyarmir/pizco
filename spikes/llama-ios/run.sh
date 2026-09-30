#!/usr/bin/env bash
# M3.3 feasibility spike. Run from anywhere:
#
#     spikes/llama-ios/run.sh macos                            # the Mac, no device needed
#     DEVELOPMENT_TEAM=XXXXXXXXXX spikes/llama-ios/run.sh <device-udid>   # the iPhone
#
# Both modes generate the Xcode project, run one test per candidate GGUF — each its own
# `xcodebuild` invocation, so every candidate's load timing and footprint come from a process that
# has not loaded a model before — and assemble `spike.log` from the per-candidate logs.
#
# The device mode additionally installs the signed host app and copies the GGUFs into its data
# container with `devicectl`. It is the mode the milestone needs: only a 4 GB iPhone can answer what
# the jetsam footprint, the decode rate and the Metal cancellation behaviour are on the phone. The
# macOS mode was added because the device was unavailable; it links the XCFramework's
# macos-arm64_x86_64 slice and answers everything that is not device-specific (what the template
# renders, whether the `tool` role survives, the generation prefix, thinking, grammar compliance)
# plus an upper-bound reading of the rest.
#
# CI runs neither mode: one needs a paired phone, the other a 5 GB model set.
#
# Models are expected in ~/models (override with PIZCO_SPIKE_MODEL_DIR). Their SHA-256 goes into the
# log, because the ruling pins the file by checksum.
set -euo pipefail

target="${1:?usage: run.sh <device-udid>|macos}"

spike="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$spike"

model_dir="${PIZCO_SPIKE_MODEL_DIR:-$HOME/models}"
# Each candidate GGUF and the test method that runs it.
candidates=(Qwen3-1.7B-Q4_K_M.gguf Qwen3-1.7B-Q6_K.gguf Qwen3-4B-Q4_K_M.gguf)
tests=(testQwen3_1_7B_Q4_K_M testQwen3_1_7B_Q6_K testQwen3_4B_Q4_K_M)
app_id="es.wiyarmir.pizco.spike.llama"
out="$spike/build/out"
rm -rf "$out"
mkdir -p "$out"
# Stale per-candidate logs must not be collected as if this run had produced them.
rm -f "$model_dir"/spike-*.gguf.log

if [ "$target" = "macos" ]; then
  scheme=LlamaSpikeMac
  suite=LlamaSpikeMacTests
  destination="platform=macOS"
  dd="$spike/build/dd-macos"
  # Ad-hoc signing: the machine has an "Apple Development" identity but no "Mac Development" one,
  # and a locally run, unsandboxed test bundle needs nothing more.
  sign=(CODE_SIGN_STYLE=Manual CODE_SIGN_IDENTITY=- DEVELOPMENT_TEAM= PROVISIONING_PROFILE_SPECIFIER=)
  host="macOS host (Apple silicon, $(sw_vers -productVersion)), not device — device run pending"
else
  : "${DEVELOPMENT_TEAM:?set DEVELOPMENT_TEAM to the signing team, e.g. DEVELOPMENT_TEAM=XXXXXXXXXX}"
  scheme=LlamaSpike
  suite=LlamaSpikeTests
  destination="id=$target"
  dd="$spike/build/dd-ios"
  sign=(-allowProvisioningUpdates DEVELOPMENT_TEAM="$DEVELOPMENT_TEAM")
  host="iPhone $target"
fi

echo "==> tool versions"
{
  echo "run=$host"
  echo "date=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "macos=$(sw_vers -productVersion) hardware=$(sysctl -n machdep.cpu.brand_string)"
  echo "xcode=$(xcodebuild -version | head -1) swift=$(swift --version 2>&1 | head -1)"
  echo "cmake=$(cmake --version | head -1) xcodegen=$(xcodegen --version | head -1)"
  echo "llama.cpp=b10978 (SwiftPM binaryTarget, see Package.swift for the checksum)"
} | tee "$out/00-environment.txt"

echo "==> candidate checksums"
for gguf in "${candidates[@]}"; do
  shasum -a 256 "$model_dir/$gguf"
done | tee "$out/01-models.txt"

echo "==> hashing the pinned llama.cpp source tarball"
# Evidence for llamaSourceSha256 in pizco-model-llama/pinned.properties: the command and its output,
# not an assertion. Streamed, so nothing is kept on disk.
src_url="https://github.com/ggml-org/llama.cpp/archive/refs/tags/b10978.tar.gz"
{
  echo "\$ curl -sL $src_url | shasum -a 256"
  curl -sL "$src_url" | shasum -a 256
} | tee "$out/06-source-hash.txt"

echo "==> generating the Xcode project"
xcodegen generate --quiet

echo "==> building for testing"
xcodebuild build-for-testing \
  -project LlamaSpike.xcodeproj -scheme "$scheme" \
  -destination "$destination" -derivedDataPath "$dd" \
  "${sign[@]}" >"$out/02-build.txt" 2>&1 ||
  {
    tail -40 "$out/02-build.txt" >&2
    exit 1
  }

if [ "$target" != "macos" ]; then
  app="$dd/Build/Products/Debug-iphoneos/LlamaSpike.app"
  echo "==> installing $app"
  xcrun devicectl device install app --device "$target" "$app" >"$out/03-install.txt" 2>&1

  echo "==> copying models into the app container"
  for gguf in "${candidates[@]}"; do
    echo "    $gguf"
    xcrun devicectl device copy to --device "$target" \
      --domain-type appDataContainer --domain-identifier "$app_id" \
      --source "$model_dir/$gguf" --destination "Documents/$gguf" >>"$out/04-copy.txt" 2>&1
  done
fi

echo "==> running one test per candidate"
status=0
for test in "${tests[@]}"; do
  echo "    $test"
  xcodebuild test-without-building \
    -project LlamaSpike.xcodeproj -scheme "$scheme" \
    -destination "$destination" -derivedDataPath "$dd" \
    -only-testing:"$suite/SpikeTests/$test" \
    "${sign[@]}" >"$out/10-$test.txt" 2>&1 || status=1
done

echo "==> collecting the per-candidate logs"
for gguf in "${candidates[@]}"; do
  if [ "$target" = "macos" ]; then
    cp "$model_dir/spike-$gguf.log" "$out/spike-$gguf.log" 2>/dev/null ||
      echo "    no log for $gguf (the run did not finish)"
  else
    xcrun devicectl device copy from --device "$target" \
      --domain-type appDataContainer --domain-identifier "$app_id" \
      --source "Documents/spike-$gguf.log" --destination "$out/spike-$gguf.log" \
      >>"$out/05-collect.txt" 2>&1 || echo "    no log for $gguf (the run did not finish)"
  fi
done

{
  echo "# M3.3 llama.cpp feasibility spike"
  echo
  echo "Run: $host"
  echo
  echo "Produced by spikes/llama-ios/run.sh. Every number is labelled with what it includes; a"
  echo "measurement that could not be taken says so."
  echo
  echo '## Environment'
  echo
  sed 's/^/    /' "$out/00-environment.txt"
  echo
  echo '## Candidate checksums (SHA-256)'
  echo
  sed 's/^/    /' "$out/01-models.txt"
  for i in "${!candidates[@]}"; do
    gguf="${candidates[$i]}"
    echo
    echo "## $gguf"
    echo
    if [ -f "$out/spike-$gguf.log" ]; then
      sed 's/^/    /' "$out/spike-$gguf.log"
    else
      echo "    No log was written: the test process did not reach the end. Tail of its"
      echo "    xcodebuild output:"
      echo
      tail -30 "$out/10-${tests[$i]}.txt" 2>/dev/null | sed 's/^/    /' || true
    fi
  done
  echo
  echo '## Pinned engine provenance'
  echo
  echo "    SHA-256 of the llama.cpp source tarball for the pinned build, as recorded in"
  echo "    pizco-model-llama/pinned.properties. GitHub tag archives are not guaranteed to be"
  echo "    byte-stable, so a future mismatch means re-pinning against the commit archive, not a"
  echo "    defect in the engine or the model."
  echo
  sed 's/^/    /' "$out/06-source-hash.txt"
} >"$spike/spike.log"

echo "==> wrote $spike/spike.log"
exit "$status"
