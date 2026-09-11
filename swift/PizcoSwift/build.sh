#!/usr/bin/env bash
#
# Builds the Apple XCFramework and runs the Swift consumer suite against it, on macOS and on an
# iOS Simulator.
#
# The package points `binaryTarget` at `pizco-interop-apple/build/XCFrameworks/release`, so the
# Gradle task below is what the tests actually consume; the log is then grepped for the resolved
# framework path, and the script fails if the package linked anything else.
#
# The scheme is `PizcoSwift-Package`: SwiftPM's per-product schemes (`PizcoSwift`,
# `PizcoScripted`) carry no test action, and only the package scheme does.
#
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
scheme="PizcoSwift-Package"
derived="$here/.build/xcodebuild"
xcframework="$root/pizco-interop-apple/build/XCFrameworks/release/Pizco.xcframework"

echo "== toolchain"
xcodebuild -version
swift --version
echo "Simulator runtimes:"
xcrun simctl list runtimes | grep -E '^iOS' || true

echo
echo "== gradle: assemble the release XCFramework"
(cd "$root" && ./gradlew :pizco-interop-apple:assemblePizcoReleaseXCFramework)
test -d "$xcframework" || { echo "missing $xcframework"; exit 1; }

# The first iPhone simulator xcodebuild itself considers eligible for this scheme.
simulator_id="$(
  cd "$here" && xcodebuild -scheme "$scheme" -showdestinations 2>/dev/null \
    | sed -n '/Available destinations/,/Ineligible destinations/p' \
    | grep 'platform:iOS Simulator' \
    | grep 'name:iPhone' \
    | head -1 \
    | sed -E 's/.*id:([0-9A-Fa-f-]+).*/\1/'
)"
if [ -z "$simulator_id" ]; then
  echo "no eligible iPhone simulator for scheme $scheme"
  exit 1
fi
echo
echo "== iOS Simulator destination"
xcrun simctl list devices | grep "$simulator_id" || true
# Boot it here rather than letting xcodebuild do it: xcodebuild gives up after 60 s, which a cold
# simulator on this machine exceeds.
xcrun simctl bootstatus "$simulator_id" -b

run_tests() {
  local label="$1"
  local destination="$2"
  local log="$here/.build/test-$label.log"
  mkdir -p "$here/.build"
  echo
  echo "== xcodebuild test ($label)"
  echo "xcodebuild test -scheme $scheme -destination '$destination'"
  set +e
  xcodebuild test \
    -scheme "$scheme" \
    -destination "$destination" \
    -derivedDataPath "$derived-$label" \
    >"$log" 2>&1
  local status=$?
  set -e
  tail -30 "$log"
  echo "exit code: $status"
  if [ $status -ne 0 ]; then
    exit $status
  fi
  # Proof the package consumed the artifact Gradle just wrote, not a copy from somewhere else.
  if ! grep -q "$xcframework" "$log"; then
    echo "the build log never names $xcframework; the package linked something else"
    exit 1
  fi
  echo "linked from: $(grep -o "$xcframework[^ \"]*" "$log" | sort -u | head -3)"
}

run_tests macos "platform=macOS"
run_tests ios "platform=iOS Simulator,id=$simulator_id"

echo
echo "== all destinations passed"
