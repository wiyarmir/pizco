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
# Two schemes, one per destination. `PizcoSwift-Package` is SwiftPM's own and builds every target,
# which on macOS is what is wanted: `PizcoLlama` and its engine contract suite included. The pinned
# llama.cpp XCFramework has no iOS Simulator slice (R-152), so nothing that links it can build
# there; the committed `PizcoSwift-Simulator` scheme (.swiftpm/xcode/xcshareddata/xcschemes) builds
# `PizcoSwift`, `PizcoScripted` and `PizcoSwiftTests` and leaves `PizcoLlama` out. The bridge parity
# suite lives in `PizcoSwiftTests` for the same reason: it is pure Kotlin and runs on both.
#
# SwiftPM's per-product schemes (`PizcoSwift`, `PizcoScripted`, `PizcoLlama`) carry no test action,
# so neither destination can use one.
#
# The engine contract suite additionally needs the pinned GGUF:
#
#     PIZCO_LLAMA_MODEL=~/models/Qwen3-1.7B-Q4_K_M.gguf swift/PizcoSwift/build.sh
#
# Without it those tests are skipped, visibly, and this script prints which.
#
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
macos_scheme="PizcoSwift-Package"
simulator_scheme="PizcoSwift-Simulator"
derived="$here/.build/xcodebuild"
xcframework="$root/pizco-interop-apple/build/XCFrameworks/release/Pizco.xcframework"
llama_xcframework="$root/pizco-model-llama/build/llama-b10978.xcframework"
shim_xcframework="$root/pizco-model-llama/build/PizcoLlamaC.xcframework"

echo "== toolchain"
xcodebuild -version
swift --version
echo "Host:"
sw_vers
echo "Simulator runtimes:"
xcrun simctl list runtimes | grep -E '^iOS' || true
(cd "$root" && ./gradlew --version | grep -E '^(Gradle|JVM):? ' || true)

echo
echo "== gradle: assemble the release XCFramework and the llama Apple slices"
(cd "$root" && ./gradlew :pizco-interop-apple:assemblePizcoReleaseXCFramework \
  :pizco-model-llama:buildNativeApple)
test -d "$xcframework" || { echo "missing $xcframework"; exit 1; }
test -d "$llama_xcframework" || { echo "missing $llama_xcframework"; exit 1; }
test -d "$shim_xcframework" || { echo "missing $shim_xcframework"; exit 1; }
echo "llama.cpp slices: $(ls "$llama_xcframework" | tr '\n' ' ')"
echo "shim slices:      $(ls "$shim_xcframework" | tr '\n' ' ')"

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

# `xcodebuild` does not hand the test process its own environment: a variable reaches the runner
# only when it is prefixed `TEST_RUNNER_`, which Xcode strips before launching. That is how the
# env-gated suites documented above are switched on from a shell.
for gate in PIZCO_LLAMA_MODEL PIZCO_HTTP_BASE_URL PIZCO_HTTP_MODEL PIZCO_HTTP_API_KEY; do
  value="${!gate:-}"
  [ -n "$value" ] || continue
  export "TEST_RUNNER_$gate=$value"
  echo "forwarding $gate to the test runner"
done

# The first iPhone simulator xcodebuild itself considers eligible for this scheme. Selecting by
# name is not enough: `simctl list devices available` lists runtimes this scheme cannot use.
simulator_id="$(
  cd "$here" && xcodebuild -scheme "$simulator_scheme" -showdestinations 2>/dev/null \
    | awk '/platform:iOS Simulator/ && /name:iPhone/ && !/error:/ && !found {
        if (match($0, /id:[0-9A-Fa-f-]+/)) {
          print substr($0, RSTART + 3, RLENGTH - 3); found = 1
        }
      }'
)"
if [ -z "$simulator_id" ]; then
  echo "no eligible iPhone simulator for scheme $simulator_scheme"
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

# $1 build-products directory. On macOS the engine target must be there and must really carry the
# shim and llama.cpp; on the simulator it must be absent, which is what R-152 means in practice.
verify_llama() {
  local products="$1"
  local expected="$2"
  local bundle="$products/PizcoLlamaTests.xctest"
  if [ "$expected" = "absent" ]; then
    if [ -e "$bundle" ]; then
      echo "PizcoLlama was built for the simulator; it links llama.cpp, which has no such slice"
      exit 1
    fi
    echo "PizcoLlama correctly not built on this destination"
    return
  fi
  local binary defined undefined
  binary="$(find "$bundle" -type f -name PizcoLlamaTests | head -1)"
  if [ -z "$binary" ]; then
    echo "PizcoLlama was not built: no $bundle"
    exit 1
  fi
  # Read once into a variable rather than piping into `grep -q`: `grep -q` closes the pipe on its
  # first match, `nm` then dies of SIGPIPE, and `set -o pipefail` turns that success into a failure
  # whenever the match is early enough. It was, intermittently.
  defined="$(nm "$binary")"
  undefined="$(nm -u "$binary")"
  for symbol in _pl_gen_start _pl_engine_open; do
    grep -q " T $symbol\$" <<<"$defined" || {
      echo "$binary does not define $symbol; it did not link the shim"
      exit 1
    }
  done
  grep -q '_llama_decode' <<<"$undefined" || {
    echo "$binary does not reference llama_decode; it did not link llama.cpp"
    exit 1
  }
  echo "PizcoLlama links the shim and llama.cpp: $binary"
}

run_tests() {
  local label="$1"
  local destination="$2"
  local products="$3"
  local slice="$4"
  local scheme="$5"
  local llama="$6"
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
  verify_llama "$derived-$label/Build/Products/$products" "$llama"
  # The env-gated live subset must be reported as *skipped*, never as passed (spec §4). The count
  # is read back out of this destination's own log so the evidence is in the script's output.
  local skipped
  skipped="$(grep -c '➜ Test .* skipped\.' "$log" || true)"
  echo "tests skipped on $label: $skipped"
  grep -o 'live subset [A-Z]* on [^:]*' "$log" | head -1 || true
  grep -o 'llama engine contract tests [A-Z]*' "$log" | head -1 || true
  # Secondary, and absent on a warm build that re-ran no link step.
  if grep -q "$xcframework" "$log"; then
    echo "log also names the artifact"
  else
    echo "log does not name the artifact (incremental build; the product checks above stand)"
  fi
}

run_tests macos "platform=macOS" "Debug" "macos-arm64" "$macos_scheme" present
run_tests ios "platform=iOS Simulator,id=$simulator_id" "Debug-iphonesimulator" \
  "ios-arm64-simulator" "$simulator_scheme" absent

echo
echo "== all destinations passed"
