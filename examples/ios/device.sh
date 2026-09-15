#!/usr/bin/env bash
# Physical-device run for the iOS consumer (design §4.3, §5, §6.3).
#
#     DEVELOPMENT_TEAM=XXXXXXXXXX examples/ios/device.sh <udid>
#
# Everything here is addressed to one device, by UDID, with `--device`: this script never talks to
# "the" device, because a workstation with a simulator booted would otherwise silently produce
# simulator evidence under a physical-device label.
#
# What it does, in order:
#   1. checks the UDID is a real, paired device and records what it is;
#   2. builds the **device** scheme for testing — `PizcoExampleDevice`, the app target that links
#      `PizcoLlama` — and installs it; nothing below may run before this, because every file
#      operation on the app's container goes through `devicectl --domain-type appDataContainer`,
#      which needs the app installed;
#   3. copies the pinned GGUF into the container and verifies its SHA-256 **on the device**,
#      through the debug-only `-pizco.checksum <path>` launch, which is the only thing that can
#      read inside the container;
#   4. runs the XCUITest death cases on that device (design §5, label below);
#   5. runs the embedded subset with `TEST_RUNNER_PIZCO_EMBEDDED_MODEL` set, so it actually runs —
#      a requested embedded run whose suite skipped is a run that did not happen (R-136), and the
#      check below fails the script rather than letting the record claim one;
#   6. copies the DeviceAttempt records out into docs/evidence/<date>-iphone-13-mini/.
#
# Label for the death-test evidence this produces:
# "XCUITest termination and relaunch on iPhone 13 mini".
#
# Environment:
#   DEVELOPMENT_TEAM      the signing team; required, and never committed to this repository
#   PIZCO_MODEL_DIR       where the GGUF lives (default ~/models)
#   PIZCO_EMBEDDED_MODE   narrows the embedded matrix to one mode
#   PIZCO_SCENARIOS       narrows the embedded matrix to named scenarios
#   PIZCO_DRY_RUN         trace every device and build command instead of running it, and answer
#                         each read-back with a fixture. Nothing touches a device. It exists so the
#                         *order* of the steps above is checkable without one:
#                         tests/device-ordering-test.sh asserts it.
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "usage: ${BASH_SOURCE[0]##*/} <device udid>" >&2
  exit 2
fi
udid="$1"

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
project="$here/PizcoExample"
scheme="PizcoExampleDevice"
derived="$project/.build/xcodebuild-device"
app_id="es.wiyarmir.pizco.example"

dry_run() { [[ -n "${PIZCO_DRY_RUN:-}" ]]; }

# Every device and build command this script issues goes through one of these two, so a dry run
# traces all of them and performs none. The trace goes to stderr, because a read-back's *value* is
# what its caller captures on stdout.
trace() { echo "+ $*" >&2; }

act() {
  if dry_run; then trace "$@"; else "$@"; fi
}

read_back() {
  local fixture="$1"
  shift
  if dry_run; then
    trace "$@"
    echo "$fixture"
  else
    "$@"
  fi
}

if dry_run; then
  team="${DEVELOPMENT_TEAM:-DRYRUNTEAM}"
else
  : "${DEVELOPMENT_TEAM:?set DEVELOPMENT_TEAM to the signing team; it is never committed}"
  team="$DEVELOPMENT_TEAM"
fi

# ---------------------------------------------------------------------------------------------
# 1. The device
# ---------------------------------------------------------------------------------------------
devices="$(read_back "$udid  iPhone 13 mini  iOS 18.2" xcrun devicectl list devices)"
if ! grep -q "$udid" <<<"$devices"; then
  echo "devicectl does not list $udid as a paired device" >&2
  exit 1
fi
device_line="$(grep -m1 "$udid" <<<"$devices")"
echo "== device: $udid — $device_line"

# ---------------------------------------------------------------------------------------------
# 2. The app, before anything that needs the container
# ---------------------------------------------------------------------------------------------
echo "== xcodegen"
act env -u DEVELOPMENT_TEAM sh -c "cd '$project' && xcodegen generate --quiet"

echo "== building $scheme for testing on $udid"
act xcodebuild build-for-testing \
  -project "$project/PizcoExample.xcodeproj" \
  -scheme "$scheme" \
  -destination "id=$udid" \
  -derivedDataPath "$derived" \
  DEVELOPMENT_TEAM="$team"

app_bundle="$derived/Build/Products/Debug-iphoneos/PizcoExampleDevice.app"
echo "== installing $app_bundle"
act xcrun devicectl device install app --device "$udid" "$app_bundle"

installed="$(read_back "$app_id" xcrun devicectl device info apps --device "$udid" \
  --bundle-id "$app_id")"
if ! grep -q "$app_id" <<<"$installed"; then
  echo "devicectl found no installed $app_id on $udid after the install" >&2
  exit 1
fi
echo "   installed: $app_id"

# ---------------------------------------------------------------------------------------------
# 3. The model, and its checksum on the device
# ---------------------------------------------------------------------------------------------
pinned="$root/pizco-model-llama/pinned.properties"
model_file="$(sed -n 's/^modelFile=//p' "$pinned")"
model_sha="$(sed -n 's/^modelSha256=//p' "$pinned")"
local_model="${PIZCO_MODEL_DIR:-$HOME/models}/$model_file"
if [[ ! -f "$local_model" ]] && ! dry_run; then
  echo "no model at $local_model (set PIZCO_MODEL_DIR to where $model_file lives)" >&2
  exit 1
fi

echo "== copying $model_file into the app container on $udid"
act xcrun devicectl device copy to --device "$udid" \
  --domain-type appDataContainer --domain-identifier "$app_id" \
  --source "$local_model" --destination "Documents/$model_file"

# The container is unreadable from the host, so the app is asked instead: a debug-only launch that
# hashes the file it was handed, prints the digest and exits (R-192).
echo "== verifying the model's SHA-256 on the device"
checksum_output="$(read_back "pizco.checksum $model_sha /var/mobile/Containers/.../$model_file" \
  xcrun devicectl device process launch --device "$udid" --console --terminate-existing \
  "$app_id" -pizco.checksum "$model_file")"
device_sha="$(grep -m1 '^pizco.checksum ' <<<"$checksum_output" | awk '{print $2}')"
if [[ "$device_sha" != "$model_sha" ]]; then
  echo "the model on $udid has sha256 ${device_sha:-nothing}; $pinned pins $model_sha" >&2
  exit 1
fi
echo "   $device_sha matches pinned.properties"

# ---------------------------------------------------------------------------------------------
# 4-5. The suites, all on this device
# ---------------------------------------------------------------------------------------------
results="$derived/results"
rm -rf "$results" 2>/dev/null || true

echo "== process-death test on $udid"
act xcodebuild test-without-building \
  -project "$project/PizcoExample.xcodeproj" \
  -scheme "$scheme" \
  -destination "id=$udid" \
  -derivedDataPath "$derived" \
  -resultBundlePath "$results-death.xcresult" \
  -only-testing:PizcoExampleDeviceUITests \
  DEVELOPMENT_TEAM="$team"

# `xcodebuild` does not hand the test process its own environment: a variable reaches the runner
# only when it is prefixed `TEST_RUNNER_`, which Xcode strips before launching (R-188). That is how
# the env-gated embedded suite is switched on from a shell.
echo "== embedded device subset on $udid"
act env \
  TEST_RUNNER_PIZCO_EMBEDDED_MODEL="$model_file" \
  ${PIZCO_EMBEDDED_MODE:+TEST_RUNNER_PIZCO_EMBEDDED_MODE="$PIZCO_EMBEDDED_MODE"} \
  ${PIZCO_SCENARIOS:+TEST_RUNNER_PIZCO_SCENARIOS="$PIZCO_SCENARIOS"} \
  xcodebuild test-without-building \
  -project "$project/PizcoExample.xcodeproj" \
  -scheme "$scheme" \
  -destination "id=$udid" \
  -derivedDataPath "$derived" \
  -resultBundlePath "$results-embedded.xcresult" \
  -only-testing:PizcoExampleDeviceTests \
  DEVELOPMENT_TEAM="$team"

# R-136 semantics: an embedded run was *requested* with a verified model, so a skipped suite is a
# failure of this script rather than a quiet pass.
if ! dry_run; then
  summary="$(xcrun xcresulttool get test-results summary --path "$results-embedded.xcresult" \
    --format json)"
  read -r embedded_total embedded_skipped embedded_failed <<<"$(
    python3 -c 'import json,sys; s=json.load(sys.stdin); print(s.get("totalTestCount",0), s.get("skippedTests",0), s.get("failedTests",0))' <<<"$summary"
  )"
  if ((embedded_total == 0 || embedded_skipped > 0 || embedded_failed > 0)); then
    echo "the embedded subset was requested with a verified model on $udid, but the report holds" \
      "$embedded_total cases, $embedded_skipped skipped and $embedded_failed failed" >&2
    exit 1
  fi
  echo "== embedded subset: $embedded_total cases executed, none skipped"
fi

# ---------------------------------------------------------------------------------------------
# 6. The records
# ---------------------------------------------------------------------------------------------
evidence="$root/docs/evidence/$(date +%Y-%m-%d)-iphone-13-mini"
echo "== copying DeviceAttempt records into ${evidence#"$root"/}"
if ! dry_run; then
  mkdir -p "$evidence"
  xcrun devicectl device copy from --device "$udid" \
    --domain-type appDataContainer --domain-identifier "$app_id" \
    --source "Documents/attempts" --destination "$evidence"
  pulled="$(find "$evidence" -name '*.json' | wc -l | tr -d ' ')"
else
  trace xcrun devicectl device copy from --device "$udid" \
    --domain-type appDataContainer --domain-identifier "$app_id" \
    --source "Documents/attempts" --destination "$evidence"
  pulled=0
fi

echo
echo "=========================== device evidence record ============================"
echo "revision:            $(cd "$root" && git rev-parse HEAD)"
echo "working tree:        $(cd "$root" && { git diff --quiet && git diff --cached --quiet && echo clean || echo dirty; })"
echo "device:              $udid — $device_line"
echo "installed bundle:    $app_id (PizcoExampleDevice, links PizcoLlama)"
echo "model:               $model_file, sha256 $device_sha (verified on device), at Documents/$model_file"
echo "xcode:               $(xcodebuild -version | head -1)"
echo "death test:          'XCUITest termination and relaunch on iPhone 13 mini'"
if dry_run; then
  echo "DRY RUN: nothing above was executed and no evidence was produced"
else
  for bundle in "$results-death.xcresult" "$results-embedded.xcresult"; do
    [ -d "$bundle" ] || continue
    echo "  $(basename "$bundle"): $(xcrun xcresulttool get test-results summary --path "$bundle" \
      --format json | python3 -c 'import json,sys; s=json.load(sys.stdin); print("executed", s.get("totalTestCount",0), "passed", s.get("passedTests",0), "skipped", s.get("skippedTests",0), "failed", s.get("failedTests",0))')"
  done
  echo "attempt records:     $pulled copied into ${evidence#"$root"/}"
fi
echo "==============================================================================="
