#!/usr/bin/env bash
# Physical-device run for the Android consumer (design §4.2, §5, §6.3).
#
#     examples/android/device.sh <serial>
#
# Everything here is addressed to one device, by serial, with `adb -s`: this script never talks to
# "the" device, because a workstation with an emulator running would otherwise silently produce
# emulator evidence under a physical-device label. It starts no emulator and kills none.
#
# What it does, in order:
#   1. checks the serial is a real, authorised device and records what it is;
#   2. pushes the pinned GGUF and verifies its SHA-256 *on the device* against pinned.properties;
#   3. runs the JVM unit suite;
#   4. runs the black-box death test on that device (design §5, label below);
#   5. runs the app's instrumented suite with pizcoEmbeddedModel set, so the embedded device subset
#      actually runs — a requested embedded run whose suite skipped is a run that did not happen
#      (R-136), and the check below fails the script rather than letting the record claim one;
#   6. pulls the DeviceAttempt records into docs/evidence/<date>-<device>/.
#
# Label for the death-test evidence this produces: "`am kill` and relaunch on Pixel 11 Pro".
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "usage: ${BASH_SOURCE[0]##*/} <adb serial>" >&2
  exit 2
fi
serial="$1"

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
app="es.wiyarmir.pizco.example"

adb="$(command -v adb || echo "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}/platform-tools/adb")"
if [[ ! -x "$adb" ]]; then
  echo "no adb at $adb" >&2
  exit 2
fi

# ---------------------------------------------------------------------------------------------
# 1. The device
# ---------------------------------------------------------------------------------------------
state="$("$adb" devices | awk -v s="$serial" '$1 == s { print $2 }')"
if [[ "$state" != "device" ]]; then
  echo "adb does not list $serial as an authorised device (state: ${state:-absent})" >&2
  exit 1
fi
device_model="$("$adb" -s "$serial" shell getprop ro.product.model | tr -d '\r')"
device_release="$("$adb" -s "$serial" shell getprop ro.build.version.release | tr -d '\r')"
device_sdk="$("$adb" -s "$serial" shell getprop ro.build.version.sdk | tr -d '\r')"
device_abi="$("$adb" -s "$serial" shell getprop ro.product.cpu.abi | tr -d '\r')"
echo "== device: $serial — $device_model, Android $device_release (API $device_sdk), $device_abi"

# ---------------------------------------------------------------------------------------------
# 2. The model, and its checksum on the device
# ---------------------------------------------------------------------------------------------
pinned="$root/pizco-model-llama/pinned.properties"
model_file="$(sed -n 's/^modelFile=//p' "$pinned")"
model_sha="$(sed -n 's/^modelSha256=//p' "$pinned")"
local_model="${PIZCO_MODEL_DIR:-$HOME/models}/$model_file"
if [[ ! -f "$local_model" ]]; then
  echo "no model at $local_model (set PIZCO_MODEL_DIR to where $model_file lives)" >&2
  exit 1
fi

# The app's own files directory is where AdapterConfig.Llama expects it (design §4.2). adb cannot
# write there directly, so it goes through /data/local/tmp and `run-as`.
staged="/data/local/tmp/$model_file"
on_device="files/models/$model_file"
echo "== pushing $model_file to $serial"
"$adb" -s "$serial" push "$local_model" "$staged" >/dev/null
"$adb" -s "$serial" shell "run-as $app mkdir -p files/models"
"$adb" -s "$serial" shell "run-as $app sh -c 'cat $staged > $on_device'"
"$adb" -s "$serial" shell "rm -f $staged"

echo "== verifying the model's SHA-256 on the device"
device_sha="$("$adb" -s "$serial" shell "run-as $app sha256sum $on_device" | tr -d '\r' | awk '{print $1}')"
if [[ "$device_sha" != "$model_sha" ]]; then
  echo "the model on $serial has sha256 $device_sha; $pinned pins $model_sha" >&2
  exit 1
fi
echo "   $device_sha matches pinned.properties"

model_path="$("$adb" -s "$serial" shell "run-as $app sh -c 'cd files/models && pwd'" | tr -d '\r')/$model_file"
echo "== model path for the instrumented run: $model_path"

# ---------------------------------------------------------------------------------------------
# 3-5. The suites, all on this serial
# ---------------------------------------------------------------------------------------------
# ANDROID_SERIAL is what AGP's connectedAndroidTest honours; it is exported for the Gradle process
# so `connectedDebugAndroidTest` can only reach this one device.
export ANDROID_SERIAL="$serial"

echo "== unit tests"
(cd "$here" && ./gradlew :app:testDebugUnitTest --rerun)

echo "== process-death test on $device_model"
(cd "$here" && ./gradlew :deathtest:connectedDebugAndroidTest --rerun)

echo "== embedded device subset on $device_model"
(cd "$here" && ./gradlew ":app:connectedDebugAndroidTest" --rerun \
  "-PpizcoEmbeddedModel=$model_path" \
  ${PIZCO_EMBEDDED_MODE:+"-PpizcoEmbeddedMode=$PIZCO_EMBEDDED_MODE"} \
  ${PIZCO_SCENARIOS:+"-PpizcoScenarios=$PIZCO_SCENARIOS"})

# R-136 semantics: an embedded run was *requested*, so a skipped suite is a failure of this script.
connected_results="$here/app/build/outputs/androidTest-results/connected"
embedded_counts() {
  python3 - "$1" <<'PY'
import glob, os, sys, xml.etree.ElementTree as ET

total = skipped = failed = 0
for path in glob.glob(os.path.join(sys.argv[1], "**", "TEST-*.xml"), recursive=True):
    for case in ET.parse(path).getroot().iter("testcase"):
        if "EmbeddedLiveTest" not in (case.get("classname") or ""):
            continue
        total += 1
        failure = case.find("failure")
        if case.find("skipped") is not None:
            skipped += 1
        elif failure is None:
            continue
        elif "AssumptionViolatedException" in (failure.text or ""):
            skipped += 1
        else:
            failed += 1
print(total, skipped, failed)
PY
}
read -r embedded_total embedded_skipped embedded_failed <<<"$(embedded_counts "$connected_results")"
if (( embedded_total == 0 || embedded_skipped > 0 || embedded_failed > 0 )); then
  echo "the embedded subset was requested with a verified model on $serial, but the report holds" \
    "$embedded_total cases, $embedded_skipped skipped and $embedded_failed failed" >&2
  exit 1
fi
echo "== embedded subset: $embedded_total cases executed, none skipped"

death_results="$here/deathtest/build/outputs/androidTest-results/connected"

# ---------------------------------------------------------------------------------------------
# 6. The records
# ---------------------------------------------------------------------------------------------
slug="$(echo "$device_model" | tr '[:upper:] ' '[:lower:]-')"
evidence="$root/docs/evidence/$(date +%Y-%m-%d)-$slug"
mkdir -p "$evidence"
echo "== pulling DeviceAttempt records into ${evidence#"$root"/}"
"$adb" -s "$serial" shell "run-as $app ls files/attempts" | tr -d '\r' | while read -r name; do
  [[ -n "$name" ]] || continue
  "$adb" -s "$serial" shell "run-as $app cat files/attempts/$name" >"$evidence/$name"
done
pulled="$(find "$evidence" -name '*.json' | wc -l | tr -d ' ')"

echo
echo "=========================== device evidence record ============================"
echo "revision:            $(cd "$root" && git rev-parse HEAD)"
echo "working tree:        $(cd "$root" && { git diff --quiet && git diff --cached --quiet && echo clean || echo dirty; })"
echo "device:              $serial — $device_model, Android $device_release (API $device_sdk), $device_abi"
echo "model:               $model_file, sha256 $device_sha (verified on device), at $model_path"
echo "death test:          '\`am kill\` and relaunch on $device_model'"
python3 - "$death_results" "$connected_results" <<'PY'
import sys, glob, os, xml.etree.ElementTree as ET

def counts(suite):
    executed = skipped = failed = errored = 0
    for case in suite.iter("testcase"):
        error, failure = case.find("error"), case.find("failure")
        if error is not None:
            errored += 1
        elif case.find("skipped") is not None:
            skipped += 1
        elif failure is None:
            executed += 1
        elif "AssumptionViolatedException" in (failure.text or ""):
            skipped += 1
        else:
            failed += 1
    return executed, skipped, failed, errored

def report(label, pattern):
    files = sorted(glob.glob(pattern, recursive=True))
    if not files:
        print(f"  {label}: no JUnit XML found at {pattern}")
        return
    for path in files:
        root = ET.parse(path).getroot()
        for suite in ([root] if root.tag == "testsuite" else list(root.iter("testsuite"))):
            executed, skipped, failed, errored = counts(suite)
            print(
                f"  {label}: {suite.get('name') or os.path.basename(path)}: "
                f"executed {executed}, skipped {skipped}, failures {failed}, errors {errored}"
            )

report("death test", os.path.join(sys.argv[1], "**", "TEST-*.xml"))
report("instrumented", os.path.join(sys.argv[2], "**", "TEST-*.xml"))
PY
echo "attempt records:     $pulled pulled into ${evidence#"$root"/}"
echo "==============================================================================="
