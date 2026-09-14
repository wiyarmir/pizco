#!/usr/bin/env bash
#
# Builds the Apple XCFramework and runs the Swift consumer suite against it, on macOS and on an
# iOS Simulator. Runnable from any directory, and re-runnable on a warm derivedData.
#
# Proving the tests consumed the artifact Gradle just wrote is done **from the products**, not
# from the build log: an incremental build re-runs no link step and prints no path, so a log grep
# passes cold and fails warm. Instead, after each destination:
#
#   1. the `Pizco.framework` binary xcodebuild copied into the build products is compared
#      byte-for-byte (shasum) with the slice under `pizco-interop-apple/build/XCFrameworks`;
#   2. the test bundle's own executable is checked for the framework's Objective-C classes. The
#      framework is a **static** archive (`current ar archive random library`), so it has no
#      `LC_LOAD_DYLIB` and `otool -L` cannot see it; the symbols are the link.
#
# The log grep is kept as a secondary signal and may legitimately be absent on a warm run.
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
echo "Host:"
sw_vers
echo "Simulator runtimes:"
xcrun simctl list runtimes | grep -E '^iOS' || true
(cd "$root" && ./gradlew --version | grep -E '^(Gradle|JVM):? ' || true)

echo
echo "== gradle: assemble the release XCFramework"
(cd "$root" && ./gradlew :pizco-interop-apple:assemblePizcoReleaseXCFramework)
test -d "$xcframework" || { echo "missing $xcframework"; exit 1; }

# The deployment targets are set through Konan properties (R-80), so the linked binary is the only
# place they can be read back from. It is a static archive, so `vtool` (which wants a mach-o) needs
# an extracted member; `otool -l` reads the archive directly and prints the first member's
# LC_BUILD_VERSION, which is what the whole slice was linked with.
echo "Deployment targets (otool -l, LC_BUILD_VERSION):"
for slice in macos-arm64 ios-arm64 ios-arm64-simulator; do
  binary="$(find "$xcframework/$slice/Pizco.framework" -type f -name Pizco | head -1)"
  [ -n "$binary" ] || continue
  echo "  $slice:$(xcrun otool -l "$binary" 2>/dev/null | grep -m1 -A3 LC_BUILD_VERSION | grep -E 'platform|minos' | tr -s ' \n' ' ')"
done

# The first iPhone simulator xcodebuild itself considers eligible for this scheme. Selecting by
# name is not enough: `simctl list devices available` lists runtimes this scheme cannot use.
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

# $1 build-products directory, $2 the xcframework slice directory name
verify_products() {
  local products="$1"
  local slice="$2"
  local built copied bundle binary

  # 1. The framework in the products is the very file Gradle wrote.
  built="$(find "$xcframework/$slice/Pizco.framework" -type f -name Pizco | head -1)"
  copied="$(find "$products/Pizco.framework" -type f -name Pizco | head -1)"
  if [ -z "$built" ] || [ -z "$copied" ]; then
    echo "could not find the Pizco binary (built='$built' copied='$copied')"
    exit 1
  fi
  if [ "$(shasum -a 256 "$built" | cut -d' ' -f1)" != "$(shasum -a 256 "$copied" | cut -d' ' -f1)" ]; then
    echo "the framework in the build products is not the one Gradle wrote"
    echo "  gradle:   $built"
    echo "  products: $copied"
    exit 1
  fi
  echo "framework matches Gradle output: $built"

  # 2. The test bundle really linked it. Static archive: look for its Objective-C classes.
  bundle="$(find "$products" -maxdepth 1 -name 'PizcoSwiftTests.xctest' | head -1)"
  binary="$(find "$bundle" -type f -name PizcoSwiftTests | head -1)"
  if [ -z "$binary" ]; then
    echo "could not find the test bundle executable under $products"
    exit 1
  fi
  local classes
  classes="$(nm "$binary" | grep -c 'OBJC_CLASS_\$_Pizco' || true)"
  if [ "$classes" -lt 10 ]; then
    echo "the test bundle $binary carries $classes Pizco classes; it did not link the framework"
    exit 1
  fi
  echo "test bundle links the framework: $classes Pizco Objective-C classes in $binary"
}

run_tests() {
  local label="$1"
  local destination="$2"
  local products="$3"
  local slice="$4"
  local log="$here/.build/test-$label.log"
  mkdir -p "$here/.build"
  echo
  echo "== xcodebuild test ($label)"
  echo "xcodebuild test -scheme $scheme -destination '$destination'"
  set +e
  (cd "$here" && xcodebuild test \
    -scheme "$scheme" \
    -destination "$destination" \
    -derivedDataPath "$derived-$label" \
    SWIFT_TREAT_WARNINGS_AS_ERRORS=YES \
    GCC_TREAT_WARNINGS_AS_ERRORS=YES) >"$log" 2>&1
  local status=$?
  set -e
  tail -30 "$log"
  echo "exit code: $status"
  if [ $status -ne 0 ]; then
    exit $status
  fi
  verify_products "$derived-$label/Build/Products/$products" "$slice"
  # The env-gated live subset must be reported as *skipped*, never as passed (spec §4). The count
  # is read back out of this destination's own log so the evidence is in the script's output.
  local skipped
  skipped="$(grep -c '➜ Test .* skipped\.' "$log" || true)"
  echo "tests skipped on $label: $skipped"
  grep -o 'live subset [A-Z]* on [^:]*' "$log" | head -1 || true
  # Secondary, and absent on a warm build that re-ran no link step.
  if grep -q "$xcframework" "$log"; then
    echo "log also names the artifact"
  else
    echo "log does not name the artifact (incremental build; the product checks above stand)"
  fi
}

run_tests macos "platform=macOS" "Debug" "macos-arm64"
run_tests ios "platform=iOS Simulator,id=$simulator_id" "Debug-iphonesimulator" "ios-arm64-simulator"

echo
echo "== all destinations passed"
