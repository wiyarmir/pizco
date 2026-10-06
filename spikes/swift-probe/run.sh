#!/usr/bin/env bash
# Swift probe (M2.1 spec §7). Run from the repository root:
#
#     spikes/swift-probe/run.sh
#
# Two steps, in order:
#   1. the executable probe — `swift/main.swift` against the `PizcoProbe` framework, asserting a
#      deterministic scripted run through the spike-local `ProbeSession` wrapper. Its exit code
#      (0 pass, 1 assertion failure, 2 timeout) becomes this script's exit code.
#   2. the direct-export probe — `swift/Direct.swift` type-checked on its own. It is NOT expected
#      to compile: its diagnostics are the artefact and land in `direct-probe.log`, which is
#      committed as the observation record.
#
# Two build settings are deliberate and load-bearing:
#
#   * the RELEASE framework, not debug. A debug Kotlin/Native binary keeps every unreferenced
#     cinterop stub, including `platform.darwin` bindings for libSystem symbols that exist in the
#     Xcode 26.4 SDK but not yet in the running macOS 26.3 dyld cache, so the debug executable dies
#     at load with `Symbol not found: _mach_memory_info_redacted`. Release dead-code elimination
#     drops the unused stubs and the same source runs. A spike executable has no use for debug info.
#   * `-parse-as-library`, because a file named `main.swift` is otherwise treated as top-level code
#     and `@main` is rejected.
#
# No `-rpath` is needed: the framework is static (`isStatic = true`), so it is linked in whole.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$root"

spike="spikes/swift-probe"
out="$spike/build"
mkdir -p "$out"

echo "==> linking the PizcoProbe framework"
./gradlew :spikes:swift-probe:kotlin:linkReleaseFrameworkMacosArm64

echo "==> linking the iOS simulator framework (link-only evidence for the second target)"
./gradlew :spikes:swift-probe:kotlin:linkReleaseFrameworkIosSimulatorArm64

framework_dir="$spike/kotlin/build/bin/macosArm64/PizcoProbeReleaseFramework"
[ -d "$framework_dir/PizcoProbe.framework" ] || {
  echo "no framework at $framework_dir" >&2
  exit 3
}

echo "==> compiling the executable probe"
swiftc -swift-version 6 -parse-as-library \
  -F "$framework_dir" -framework PizcoProbe \
  -o "$out/probe" "$spike/swift/main.swift"

echo "==> running the executable probe"
set +e
"$out/probe"
probe_status=$?
set -e

echo "==> type-checking the direct-export probe (failures expected; the log is the artefact)"
# The raw log is scratch: removed on every exit, so a failure between the type-check and the
# rewrite below cannot leave it behind and dirty the tree that CI diffs.
raw="$spike/direct-probe.log.raw"
trap 'rm -f "$raw"' EXIT
swiftc -typecheck -swift-version 6 \
  -F "$framework_dir" -framework PizcoProbe \
  "$spike/swift/Direct.swift" 2> "$raw" || true

# swiftc prints absolute paths for the framework headers; rewrite them relative to the repository
# root so the committed log is identical wherever it was produced.
# The first line names the toolchain: the diagnostics' context lines and line numbers are rendered by
# the compiler, so the log is only reproducible under the toolchain that wrote it.
{
  echo "// toolchain: $(xcodebuild -version | tr '\n' ' ')/ $(swiftc --version 2>&1 | head -1)"
  sed "s|$root/||g" "$raw"
} > "$spike/direct-probe.log"

errors=$(grep -c '^spikes/.*: error: ' "$spike/direct-probe.log" || true)
echo
echo "==> summary"
echo "    executable probe : exit $probe_status (0 pass, 1 assertion failure, 2 timeout)"
echo "    direct probe     : $errors compiler errors recorded in $spike/direct-probe.log"
exit "$probe_status"
