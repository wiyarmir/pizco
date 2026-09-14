#!/usr/bin/env bash
# Evidence run for the Android consumer (spec §5).
#
# Publishes pizco-core and pizco-model-http into a fresh, build-local Maven repository, then builds
# and tests examples/android against that repository alone — no mavenLocal(), no included build —
# and prints the evidence record. Run it from anywhere; it locates the repository itself.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"

# ---------------------------------------------------------------------------------------------
# Live subset: task 6. PIZCO_LIVE will add -PpizcoLiveBaseUrl / -PpizcoLiveModel to the
# instrumented run and then fail if any live test was skipped. Until then it is refused rather
# than silently ignored, so nobody records a live run that never happened.
# ---------------------------------------------------------------------------------------------
if [[ -n "${PIZCO_LIVE:-}" ]]; then
  echo "PIZCO_LIVE is not handled yet: the live subset lands with consumer items 8-14." >&2
  exit 2
fi

repo="$(mktemp -d)"
trap 'rm -rf "$repo"' EXIT
echo "== evidence repository: $repo"

echo "== publishing pizco-core and pizco-model-http"
(cd "$root" && ./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo="$repo" -q)

# The record below is read out of these files, so they must describe *this* run and not a previous
# one. Removing them also removes the tasks' declared outputs, which is what makes Gradle re-execute
# tasks it would otherwise report up to date — an evidence run that printed yesterday's counts
# without running a test would be worse than no evidence at all.
rm -rf \
  "$here/app/build/outputs/androidTest-results" \
  "$here/app/build/test-results/testDebugUnitTest" \
  "$here/app/build/pizco-resolution.txt"

echo "== building and testing the consumer against the published artifacts"
(cd "$here" && ./gradlew -PpizcoRepo="$repo" \
  :app:verifyPizcoResolution \
  :app:testDebugUnitTest \
  :app:api34DebugAndroidTest)

# ---------------------------------------------------------------------------------------------
# The record.
# ---------------------------------------------------------------------------------------------
resolution="$here/app/build/pizco-resolution.txt"
results="$here/app/build/outputs/androidTest-results/managedDevice"
unit_results="$here/app/build/test-results/testDebugUnitTest"

echo
echo "=============================== evidence record ==============================="
echo "revision:            $(cd "$root" && git rev-parse HEAD)"
echo "working tree:        $(cd "$root" && { git diff --quiet && git diff --cached --quiet && echo clean || echo dirty; })"
echo
echo "resolved coordinates (from ${resolution#"$root"/}):"
sed 's/^/  /' "$resolution"
echo

# The emulator the instrumented run actually used: its name and serial come from the managed
# device's own report, and the image it booted from that AVD's configuration.
device_info="$(find "$results" -name device-info.pb -print -quit)"
avd="$(strings "$device_info" | head -n 1)"
serial="$(strings "$device_info" | grep -m 1 -oE 'emulator-[0-9]+' || echo unknown)"
avd_config="${ANDROID_AVD_HOME:-$HOME/.android/avd}/gradle-managed/$avd.avd/config.ini"
echo "emulator:            $avd ($serial)"
if [[ -f "$avd_config" ]]; then
  echo "  api level:         $(sed -n 's/^target *= *android-//p' "$avd_config")"
  echo "  abi:               $(sed -n 's/^abi.type *= *//p' "$avd_config")"
  echo "  system image:      $(sed -n 's/^image.sysdir.1 *= *//p' "$avd_config")"
else
  echo "  (no AVD configuration at $avd_config)"
fi
echo

echo "test counts per suite:"
python3 - "$unit_results" "$results" <<'PY'
import sys, glob, os, xml.etree.ElementTree as ET

def report(label, pattern):
    files = sorted(glob.glob(pattern, recursive=True))
    if not files:
        print(f"  {label}: no JUnit XML found at {pattern}")
        return
    for path in files:
        root = ET.parse(path).getroot()
        suites = [root] if root.tag == "testsuite" else list(root.iter("testsuite"))
        for suite in suites:
            get = lambda k: int(suite.get(k) or 0)
            total, skipped = get("tests"), get("skipped")
            print(
                f"  {label}: {suite.get('name') or os.path.basename(path)}: "
                f"executed {total - skipped}, skipped {skipped}, "
                f"failures {get('failures')}, errors {get('errors')}"
            )

report("unit", os.path.join(sys.argv[1], "*.xml"))
report("instrumented", os.path.join(sys.argv[2], "**", "TEST-*.xml"))
PY
echo "==============================================================================="
