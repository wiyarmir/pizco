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

# ---------------------------------------------------------------------------------------------
# A managed-device run needs the gradle-managed AVD to itself: an emulator left behind by an
# earlier run makes GMD fail with "Running multiple emulators with the same AVD", which AGP
# reports as a misleading GPU-option error. Only emulators actually running a gradle-managed
# device (dev*) are killed, and each one is named before it goes; never a blanket process kill.
# ---------------------------------------------------------------------------------------------
adb="$(command -v adb || echo "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}/platform-tools/adb")"
if [[ -x "$adb" ]]; then
  echo "== checking for stale managed emulators"
  killed=0
  for serial in $("$adb" devices | awk '/^emulator-[0-9]+[[:space:]]/ { print $1 }'); do
    name="$("$adb" -s "$serial" emu avd name 2>/dev/null | head -n 1 | tr -d '\r')"
    case "$name" in
      dev*)
        echo "   killing $serial (gradle-managed AVD $name)"
        "$adb" -s "$serial" emu kill >/dev/null 2>&1 || true
        killed=1
        ;;
      *) echo "   leaving $serial (${name:-unknown AVD}) alone" ;;
    esac
  done
  if (( killed )); then
    for _ in $(seq 1 30); do
      "$adb" devices | grep -qE '^emulator-[0-9]+[[:space:]]' || break
      sleep 1
    done
  fi
  [[ $killed == 0 ]] && echo "   none"
else
  echo "== no adb found at $adb; skipping the stale-emulator check" >&2
fi

# The record below is read out of this run's reports, so this run must actually produce them.
# `--rerun` is a per-task option: it forces the two test tasks to execute even when Gradle would
# call them up to date or serve them from the build cache. verifyPizcoResolution needs no flag —
# its evidence-repository input is a fresh mktemp directory on every run. The grep afterwards is
# what makes the guarantee checkable rather than merely intended.
echo "== building and testing the consumer against the published artifacts"
log="$(mktemp)"
trap 'rm -rf "$repo" "$log"' EXIT
(cd "$here" && ./gradlew -PpizcoRepo="$repo" \
  :app:verifyPizcoResolution \
  :app:testDebugUnitTest --rerun \
  :app:api34DebugAndroidTest --rerun) | tee "$log"

for task in testDebugUnitTest api34DebugAndroidTest; do
  if grep -qE "^> Task :app:$task (UP-TO-DATE|FROM-CACHE|SKIPPED|NO-SOURCE)" "$log"; then
    echo "$task did not execute (Gradle reported it up to date, cached or skipped); the record" \
      "would describe an earlier run" >&2
    exit 1
  fi
  if ! grep -qE "^> Task :app:$task\$" "$log"; then
    echo "$task does not appear in the Gradle output at all" >&2
    exit 1
  fi
done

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
if [[ -z "$device_info" || ! -s "$device_info" ]]; then
  echo "no device-info.pb under $results: the emulator identity cannot be recorded" >&2
  exit 1
fi
avd="$(strings "$device_info" | head -n 1)"
serial="$(strings "$device_info" | grep -m 1 -oE 'emulator-[0-9]+' || echo unknown)"
if [[ -z "$avd" ]]; then
  echo "device-info.pb at $device_info names no AVD" >&2
  exit 1
fi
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
