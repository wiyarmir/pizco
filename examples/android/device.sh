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
#   2. **installs the debug app** and checks `pm path` finds it — nothing below may run before this,
#      because every file operation on the app's own directory goes through `run-as`, which answers
#      `unknown package` until a debug-signed build is installed;
#   3. pushes the pinned GGUF and verifies its SHA-256 *on the device* against pinned.properties;
#   4. runs the JVM unit suite;
#   5. runs the black-box death test on that device (design §5, label below);
#   6. runs the app's instrumented suite with pizcoEmbeddedModel set, so the embedded device subset
#      actually runs — **without `set -e` killing the script on a failing suite**, because the
#      records are the evidence and they must be pulled whatever the suite's verdict was (R-204);
#   7. pulls the DeviceAttempt records into docs/evidence/<date>-<device>/;
#   8. only then applies the gate: a requested embedded run whose suite skipped is a run that did
#      not happen (R-136), and a harness failure fails this script — a model-quality miss does not,
#      it is counted in the summary below.
#
# Label for the death-test evidence this produces: "`am kill` and relaunch on Pixel 11 Pro".
#
# Environment:
#   PIZCO_MODEL_DIR       where the GGUF lives (default ~/models)
#   PIZCO_EMBEDDED_MODE   narrows the embedded matrix to one mode
#   PIZCO_SCENARIOS       narrows the embedded matrix to named scenarios
#   PIZCO_DRY_RUN         trace every device and Gradle command instead of running it, and answer
#                         each read-back with a fixture. Nothing touches a device. It exists so the
#                         *order* of the steps above is checkable without one:
#                         tests/device-ordering-test.sh asserts it.
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "usage: ${BASH_SOURCE[0]##*/} <adb serial>" >&2
  exit 2
fi
serial="$1"

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
app="es.wiyarmir.pizco.example"

dry_run() { [[ -n "${PIZCO_DRY_RUN:-}" ]]; }

# Every device and Gradle command this script issues goes through one of these two, so a dry run
# traces all of them and performs none. The trace goes to stderr, because a read-back's *value* is
# what its caller captures on stdout.
trace() { echo "+ $*" >&2; }

# Runs the command, or traces it under PIZCO_DRY_RUN.
act() {
  if dry_run; then trace "$@"; else "$@"; fi
}

# Runs the command and prints its output, or traces it and prints the fixture in $1 under
# PIZCO_DRY_RUN.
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

adb="$(command -v adb || echo "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}/platform-tools/adb")"
if [[ ! -x "$adb" ]] && ! dry_run; then
  echo "no adb at $adb" >&2
  exit 2
fi

# ---------------------------------------------------------------------------------------------
# 1. The device
# ---------------------------------------------------------------------------------------------
state="$(read_back "$serial	device" "$adb" devices | awk -v s="$serial" '$1 == s { print $2 }')"
if [[ "$state" != "device" ]]; then
  echo "adb does not list $serial as an authorised device (state: ${state:-absent})" >&2
  exit 1
fi
device_model="$(read_back "Pixel 11 Pro" "$adb" -s "$serial" shell getprop ro.product.model | tr -d '\r')"
device_release="$(read_back "17" "$adb" -s "$serial" shell getprop ro.build.version.release | tr -d '\r')"
device_sdk="$(read_back "36" "$adb" -s "$serial" shell getprop ro.build.version.sdk | tr -d '\r')"
device_abi="$(read_back "arm64-v8a" "$adb" -s "$serial" shell getprop ro.product.cpu.abi | tr -d '\r')"
echo "== device: $serial — $device_model, Android $device_release (API $device_sdk), $device_abi"

# ANDROID_SERIAL is what AGP's install and connectedAndroidTest tasks honour; exported here, before
# the first Gradle invocation, so every one of them can only reach this device.
export ANDROID_SERIAL="$serial"

# ---------------------------------------------------------------------------------------------
# 2. The app, before anything that needs `run-as`
# ---------------------------------------------------------------------------------------------
# `run-as <package>` works only for an installed, debuggable package: without this step the model
# push below dies with "run-as: unknown package", and the first Gradle task that would have
# installed anything is the connected test run, several steps too late.
echo "== installing the debug app on $serial"
act "$here/gradlew" -p "$here" :app:installDebug

installed="$(read_back "package:/data/app/$app/base.apk" "$adb" -s "$serial" shell pm path "$app" | tr -d '\r')"
if [[ "$installed" != package:* ]]; then
  echo "pm path $app found no installed package on $serial after :app:installDebug: ${installed:-nothing}" >&2
  exit 1
fi
echo "   installed: $installed"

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

# The app's own files directory is where AdapterConfig.Llama expects it (design §4.2). adb cannot
# write there directly, so it goes through /data/local/tmp and `run-as`.
staged="/data/local/tmp/$model_file"
on_device="files/models/$model_file"
echo "== pushing $model_file to $serial"
act "$adb" -s "$serial" push "$local_model" "$staged"
act "$adb" -s "$serial" shell "run-as $app mkdir -p files/models"
act "$adb" -s "$serial" shell "run-as $app sh -c 'cat $staged > $on_device'"
act "$adb" -s "$serial" shell "rm -f $staged"

echo "== verifying the model's SHA-256 on the device"
device_sha="$(read_back "$model_sha  $on_device" "$adb" -s "$serial" shell "run-as $app sha256sum $on_device" | tr -d '\r' | awk '{print $1}')"
if [[ "$device_sha" != "$model_sha" ]]; then
  echo "the model on $serial has sha256 $device_sha; $pinned pins $model_sha" >&2
  exit 1
fi
echo "   $device_sha matches pinned.properties"

model_dir="$(read_back "/data/user/0/$app/files/models" "$adb" -s "$serial" shell "run-as $app sh -c 'cd files/models && pwd'" | tr -d '\r')"
model_path="$model_dir/$model_file"
echo "== model path for the instrumented run: $model_path"

# ---------------------------------------------------------------------------------------------
# 4-6. The suites, all on this serial
# ---------------------------------------------------------------------------------------------
echo "== unit tests"
act "$here/gradlew" -p "$here" :app:testDebugUnitTest --rerun

echo "== process-death test on $device_model"
act "$here/gradlew" -p "$here" :deathtest:connectedDebugAndroidTest --rerun

# `set +e` around the invocation, deliberately: the DeviceAttempt records are what this run exists
# to produce, and a suite that failed is exactly the run whose records need reading. They are pulled
# below, and only then is this status turned into a verdict (R-204).
echo "== embedded device subset on $device_model"
set +e
act "$here/gradlew" -p "$here" :app:connectedDebugAndroidTest --rerun \
  "-PpizcoEmbeddedModel=$model_path" \
  ${PIZCO_EMBEDDED_MODE:+"-PpizcoEmbeddedMode=$PIZCO_EMBEDDED_MODE"} \
  ${PIZCO_SCENARIOS:+"-PpizcoScenarios=$PIZCO_SCENARIOS"}
embedded_status=$?
set -e

connected_results="$here/app/build/outputs/androidTest-results/connected"
death_results="$here/deathtest/build/outputs/androidTest-results/connected"

# ---------------------------------------------------------------------------------------------
# 7. The records
# ---------------------------------------------------------------------------------------------
slug="$(echo "$device_model" | tr '[:upper:] ' '[:lower:]-')"
evidence="$root/docs/evidence/$(date +%Y-%m-%d)-$slug"
echo "== pulling DeviceAttempt records into ${evidence#"$root"/}"
if ! dry_run; then
  mkdir -p "$evidence"
  "$adb" -s "$serial" shell "run-as $app ls files/attempts" | tr -d '\r' | while read -r name; do
    [[ -n "$name" ]] || continue
    "$adb" -s "$serial" shell "run-as $app cat files/attempts/$name" >"$evidence/$name"
  done
  pulled="$(find "$evidence" -name '*.json' | wc -l | tr -d ' ')"
else
  trace "$adb" -s "$serial" shell "run-as $app ls files/attempts"
  trace "$adb" -s "$serial" shell "run-as $app cat files/attempts/<each>"
  pulled=0
fi

# ---------------------------------------------------------------------------------------------
# 8. The gate, after the records are safely on disk
# ---------------------------------------------------------------------------------------------
# R-136 semantics: an embedded run was *requested*, so a skipped suite is a failure of this script.
# R-204 semantics: the suite itself fails only for harness, recovery and cancellation-contract
# failures; a model-quality miss is recorded as `outcome: failed` and counted below, never here.
embedded_counts() {
  python3 - "$1" <<'PYCOUNTS'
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
PYCOUNTS
}

# The outcome counts of the records this run actually produced, and every model-quality miss they
# name. This is the summary design §6.3 asks for, and it is printed whatever the gate decides.
outcome_counts() {
  python3 - "$1" <<'PYOUTCOMES'
import glob, json, os, sys
from collections import Counter

tally = Counter()
misses = []
for path in sorted(glob.glob(os.path.join(sys.argv[1], "*.json"))):
    try:
        record = json.load(open(path))
    except Exception as error:  # a record that will not parse is itself worth saying out loud
        tally["unreadable"] += 1
        misses.append(f"{os.path.basename(path)}: {error}")
        continue
    tally[record.get("outcome", "unknown")] += 1
    harness = record.get("harnessFailures", [])
    for failure in record.get("failures", []):
        if failure not in harness:
            name = f"{record.get('scenario')}/{record.get('mode')}/{record.get('repeat')}"
            misses.append(f"{name}: {failure}")
print(" ".join(f"{name} {count}" for name, count in sorted(tally.items())) or "no records")
for line in misses:
    print("model-quality miss:", line)
PYOUTCOMES
}

echo "== embedded gate: applied after the records were pulled, never before (R-204)"
if ! dry_run; then
  read -r embedded_total embedded_skipped embedded_failed <<<"$(embedded_counts "$connected_results")"
  if (( embedded_total == 0 || embedded_skipped > 0 )); then
    echo "the embedded subset was requested with a verified model on $serial, but the report holds" \
      "$embedded_total cases and $embedded_skipped skipped" >&2
    exit 1
  fi
  if (( embedded_failed > 0 || embedded_status != 0 )); then
    echo "the embedded subset reported a harness failure ($embedded_failed failed cases, gradle" \
      "exit $embedded_status); the records pulled into ${evidence#"$root"/} say what happened" >&2
    exit 1
  fi
  echo "== embedded subset: $embedded_total cases executed, none skipped, no harness failure"
fi

echo
echo "=========================== device evidence record ============================"
echo "revision:            $(cd "$root" && git rev-parse HEAD)"
echo "working tree:        $(cd "$root" && { git diff --quiet && git diff --cached --quiet && echo clean || echo dirty; })"
echo "device:              $serial — $device_model, Android $device_release (API $device_sdk), $device_abi"
echo "installed package:   $installed"
echo "model:               $model_file, sha256 $device_sha (verified on device), at $model_path"
echo "death test:          '\`am kill\` and relaunch on $device_model'"
if dry_run; then
  echo "DRY RUN: nothing above was executed and no evidence was produced"
else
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
  echo "attempt outcomes:"
  outcome_counts "$evidence" | sed 's/^/  /'
fi
echo "==============================================================================="
