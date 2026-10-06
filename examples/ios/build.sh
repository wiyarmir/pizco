#!/usr/bin/env bash
#
# The iOS example on the simulator (design §4.3, §5). Runnable from any directory.
#
#     examples/ios/build.sh
#
# What it does, in order:
#   1. builds the XCFrameworks the local Swift package points at — `Pizco.xcframework` and the two
#      llama.cpp ones. **All three must exist on disk**, even for the simulator: SwiftPM resolves
#      every `binaryTarget` path in `Package.swift` before it will load the package at all, and
#      `PizcoLlama` is declared there whether or not this destination builds it;
#   2. regenerates `PizcoExample.xcodeproj` from `project.yml` and fails if the committed project
#      is not what XcodeGen produces, so the two cannot drift; and first regenerates it once more in
#      a detached worktree under a differently-named directory, so the committed project is proven
#      independent of where the repository is checked out rather than of this machine only (R-206);
#   3. runs `xcodebuild test` on an iPhone simulator: the unit suites and both XCUITest death
#      cases;
#   4. proves the simulator app did **not** link llama.cpp, which is what R-152/R-191 mean in
#      practice, and that the device-subset diagnostic self-test actually ran (R-204): the whole
#      attempt machinery over a scripted adapter that answers one scenario wrongly on purpose, which
#      is what proves a wrong model answer still produces a complete, honestly graded record set
#      while the suite passes;
#   5. prints the executed, failed and skipped counts, and the skip reasons, so a suite that
#      silently did not run cannot pass for one that did.
#
# The embedded device subset is **not** in this scheme. It lives in `PizcoExampleDeviceTests`,
# hosted by the app target that links `PizcoLlama`, which has no iOS Simulator slice. That is what
# `EmbeddedSubsetAbsenceTests` skips to say out loud, and step 5 prints its reason.
#
# Label for the evidence this produces: **iOS Simulator**, never device.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
project="$here/PizcoExample"
scheme="PizcoExample"
derived="$project/.build/xcodebuild"
xcframework="$root/pizco-interop-apple/build/XCFrameworks/release/Pizco.xcframework"
llama_xcframework="$root/pizco-model-llama/build/llama-b10978.xcframework"
shim_xcframework="$root/pizco-model-llama/build/PizcoLlamaC.xcframework"

echo "== toolchain"
xcodebuild -version
xcodegen --version
sw_vers

echo
echo "== gradle: the XCFrameworks the local package points at"
(cd "$root" && ./gradlew :pizco-interop-apple:assemblePizcoReleaseXCFramework \
  :pizco-model-llama:buildNativeApple)
for framework in "$xcframework" "$llama_xcframework" "$shim_xcframework"; do
  test -d "$framework" || { echo "missing $framework"; exit 1; }
done

echo
echo "== xcodegen"
# Deliberately with DEVELOPMENT_TEAM unset: `project.yml` never names a team, and neither may the
# generated project. `device.sh` passes the team to xcodebuild instead.
(cd "$project" && env -u DEVELOPMENT_TEAM xcodegen generate --quiet)
# Determinism first: the drift check below only proves the committed project matches `project.yml`
# *in this directory*. R-206 is the case where it matched here and nowhere else.
"$here/tests/xcodeproj-determinism-test.sh"
if ! (cd "$root" && git diff --quiet -- "examples/ios/PizcoExample/PizcoExample.xcodeproj" \
  "examples/ios/PizcoExample/App/Info.plist"); then
  echo "the committed PizcoExample.xcodeproj is not what project.yml generates;" >&2
  echo "commit the regenerated project (git diff examples/ios/PizcoExample)" >&2
  exit 1
fi
echo "the committed project matches project.yml"

# The first iPhone simulator xcodebuild itself considers eligible for this scheme. Selecting by
# name is not enough: `simctl list devices available` lists runtimes this scheme cannot use.
simulator_id="$(
  cd "$project" && xcodebuild -scheme "$scheme" -showdestinations 2>/dev/null \
    | awk '/platform:iOS Simulator/ && /name:iPhone/ && !/error:/ && !found {
        if (match($0, /id:[0-9A-Fa-f-]+/)) {
          print substr($0, RSTART + 3, RLENGTH - 3); found = 1
        }
      }'
)"
if [ -z "$simulator_id" ]; then
  echo "no eligible iPhone simulator for scheme $scheme" >&2
  exit 1
fi
echo
echo "== iOS Simulator destination"
xcrun simctl list devices | grep "$simulator_id" || true
# Boot it here rather than letting xcodebuild do it: xcodebuild gives up after 60 s, which a cold
# simulator on this machine exceeds.
xcrun simctl bootstatus "$simulator_id" -b

log="$project/.build/test-simulator.log"
mkdir -p "$project/.build"
echo
echo "== xcodebuild test (iOS Simulator)"
echo "xcodebuild test -scheme $scheme -destination 'platform=iOS Simulator,id=$simulator_id'"
set +e
(cd "$project" && xcodebuild test \
  -scheme "$scheme" \
  -destination "platform=iOS Simulator,id=$simulator_id" \
  -derivedDataPath "$derived" \
  SWIFT_TREAT_WARNINGS_AS_ERRORS=YES \
  GCC_TREAT_WARNINGS_AS_ERRORS=YES) >"$log" 2>&1
status=$?
set -e
tail -20 "$log"
echo "exit code: $status"
[ $status -eq 0 ] || exit $status

# R-204: the record-honesty regression is not optional and is not gated on anything. It runs in
# this scheme on every build, and a suite that quietly stopped running it must fail the script
# rather than pass for one that did.
if ! grep -q "DeviceSubsetDiagnosticTests.*passed" "$log"; then
  echo "the device-subset diagnostic self-test did not run and pass on the simulator;" >&2
  grep -n 'DeviceSubsetDiagnosticTests' "$log" >&2 || echo "  (it appears nowhere in $log)" >&2
  exit 1
fi
echo "the device-subset diagnostic self-test ran: a wrong answer is recorded, not thrown"

# Design §5 is two death cases, both green, and xcodebuild's exit status alone cannot say that: a
# scheme that silently stopped running one, or a case that was skipped, still exits 0. Each case
# must appear by name with "passed", exactly once each, or the script fails here rather than
# printing a record over it — as examples/android/death-gate.sh's require_death_executed does
# (R-240).
death_passed=0
for death_case in testGateA_ testGateB_; do
  count="$(grep -cE "ProcessDeathUITests ${death_case}[A-Za-z0-9_]*\]' passed" "$log" || true)"
  if [ "$count" -ne 1 ]; then
    echo "the death case ProcessDeathUITests.${death_case}* passed $count times in $log;" \
      "design §5 is two cases, both green" >&2
    grep -n "ProcessDeathUITests ${death_case}" "$log" >&2 || echo "  (it appears nowhere in $log)" >&2
    exit 1
  fi
  death_passed=$((death_passed + 1))
done
echo "== death test: $death_passed cases executed and passed on the simulator"

# R-152/R-191: the simulator app must carry no engine. A static archive has no LC_LOAD_DYLIB, so
# the symbols are the only evidence either way.
app="$derived/Build/Products/Debug-iphonesimulator/PizcoExample.app/PizcoExample"
python3 "$here/tests/kotlin-linkage-check.py" "$(dirname "$app")"
if [ ! -f "$app" ]; then
  echo "could not find the built simulator app at $app" >&2
  exit 1
fi
if nm -u "$app" 2>/dev/null | grep -q '_llama_decode'; then
  echo "the simulator app references llama_decode; it linked an engine that has no such slice" >&2
  exit 1
fi
echo "the simulator app links no engine: no llama.cpp symbols in $app"

# The release configuration must carry no gate at all: `TestLaunch`, `DeathGates` and the checksum
# launch are inside `#if DEBUG`, and this is what proves it rather than asserting it. (The app
# target does link `PizcoScripted`, because a target cannot take a per-configuration package
# dependency; what the check below shows is that none of the gate's own code or strings survives.)
echo
echo "== release configuration: builds, and carries no gate"
release_log="$project/.build/build-release.log"
(cd "$project" && xcodebuild build \
  -scheme "$scheme" \
  -configuration Release \
  -destination "platform=iOS Simulator,id=$simulator_id" \
  -derivedDataPath "$derived-release" \
  CODE_SIGNING_ALLOWED=NO) >"$release_log" 2>&1 || {
  tail -30 "$release_log"
  exit 1
}
release_app="$derived-release/Build/Products/Release-iphonesimulator/PizcoExample.app/PizcoExample"
gate_strings="$(strings "$release_app" | grep -c -e 'pizco\.script' -e 'pizco\.gate' \
  -e 'pizco\.storage' -e 'pizco\.freshNamespace' -e 'pizco\.checksum' -e 'gate\.ready' || true)"
if [ "$gate_strings" -ne 0 ]; then
  echo "the release binary carries $gate_strings gate strings; #if DEBUG did not exclude them" >&2
  exit 1
fi
echo "the release binary carries no launch argument, script name or gate identifier"

echo
echo "=========================== simulator evidence record ========================="
echo "revision:     $(cd "$root" && git rev-parse HEAD)"
echo "working tree: $(cd "$root" && { git diff --quiet && git diff --cached --quiet && echo clean || echo dirty; })"
echo "destination:  iOS Simulator $simulator_id (label: simulator, never device)"
echo "death tests:  'XCUITest termination and relaunch on the iOS Simulator'"
# One line per test bundle, not per nested suite: xcodebuild prints the same counts again for
# every enclosing suite, and repeating them would read like more tests than ran.
awk '
  /^Test Suite .*\.xctest. (passed|failed)/ { bundle = $3; next }
  bundle && /Executed [0-9]+ tests?,/ { sub(/^[ \t]+/, ""); print "  " bundle " " $0; bundle = "" }
' "$log"
echo "skipped, and why:"
grep -h 'SKIPPED ' "$log" | sort -u | sed 's/^/  /' || echo "  (none reported)"
echo "==============================================================================="
