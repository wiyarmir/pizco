#!/usr/bin/env bash
# Release-configuration runtime performance on one physical Android device (P-14, R-238).
#
#     examples/android/perf.sh <adb serial> <label>
#
# Everything is addressed to one device by serial with `adb -s`, as in device.sh. It starts no
# emulator and kills none, and it refuses an emulator: these figures are device figures or nothing.
# The one exception is a rehearsal of the pipeline itself: with PIZCO_PERF_ALLOW_EMULATOR=1 an
# emulator is accepted, the output directory is named <…>-perf-<label>-rehearsal-not-evidence,
# carries NOT-EVIDENCE.txt and `"rehearsal": true` in run.json, and is refused anywhere under
# docs/evidence (so PIZCO_PERF_EVIDENCE_ROOT must name another place).
#
# What it does, in order:
#   1. checks the serial is an authorised physical device and records what it is;
#   2. refuses a non-empty docs/evidence/<date>-<device>-perf-<label>/, before anything else;
#   3. assembles the `benchmark` app (R8, not debuggable, profileable) and the `:perf`
#      instrumentation, installs both, checks `pm path` finds them and that the installed app is not
#      DEBUGGABLE;
#   4. has the app create its external files directory, /sdcard/Android/data/<app>/files/models/
#      (`EmbeddedPerf#prepareModelDirectory`; a directory the shell creates there is the shell's and
#      the app cannot read through it, R-497), pushes the pinned GGUF into it, makes it readable to
#      the app (`chmod 0644`: the shell owns the file and `adb push` keeps the host file's mode),
#      verifies its SHA-256 there with `adb shell sha256sum` (pre-flight F-12), and then has the app
#      itself open it and check its size and SHA-256 against pinned.properties
#      (`EmbeddedPerf#verifyModel`), so a model the app cannot read stops the run at setup. The
#      build is not debuggable, so `run-as`, which device.sh uses for the app's private directory,
#      is refused by the platform and never used here. The two setup invocations measure nothing
#      and write no record; each is preceded by a fresh thermal probe through the same gate with no
#      cooldown, saved as gate-setup-<step>.json;
#   5. per case, one warm-up invocation and ten measured ones, each its own
#      `am instrument -w -e class … -e pizcoPerfRepeat <n> -e pizcoPerfWarmUp <0|1>` and so its own
#      fresh process, each preceded by the shared cooldown and thermal gate
#      (examples/perf/perf_gate.sh) with a fresh `dumpsys thermalservice` probe that must read
#      `Thermal Status: 0` or `1` (none or light). The gate's line is saved as
#      gate-<case>-<n>.json (valid JSON, `"timeout": true` when the gate timed out) and the
#      instrumentation's output as instrument-<case>-<n>.txt;
#   6. after every invocation, checks the record it must have written is on the device: an
#      invocation that leaves no record, or reports anything but `OK (1 test)`, stops the run with
#      exit 1 — a case is never summarised from nine records;
#   7. pulls the records into records/, copies the R8 seeds and configuration and the keep rules
#      into r8/ (P-20), writes run.json, then runs examples/perf/perf_summary.py, which exits 1
#      unless every case has one warm-up and ten measured records from eleven distinct pids.
#
# A gate timeout or a missing record stops the run after pulling the records produced so far; the
# case is then incomplete and this script exits 1.
#
# Environment:
#   PIZCO_MODEL_DIR               where the GGUF lives (default ~/models)
#   PIZCO_PERF_COOLDOWN_SECONDS   fixed cooldown before every invocation (default 60)
#   PIZCO_PERF_POLL_SECONDS       thermal probe interval (default 30)
#   PIZCO_PERF_TIMEOUT_SECONDS    thermal gate timeout (default 1200)
#   PIZCO_PERF_ALLOW_EMULATOR     1 to rehearse on an emulator (never evidence; see above)
#   PIZCO_PERF_EVIDENCE_ROOT      where the run's directory goes (default docs/evidence)
# For tests/perf-ordering-test.sh only, which replaces Gradle and its outputs:
#   PIZCO_PERF_GRADLEW, PIZCO_PERF_OUTPUTS
set -euo pipefail

if [[ $# -ne 2 ]]; then
  echo "usage: ${BASH_SOURCE[0]##*/} <adb serial> <label>" >&2
  exit 2
fi
serial="$1"
label="$2"

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
# shellcheck source=../perf/perf_gate.sh
source "$root/examples/perf/perf_gate.sh"

app="es.wiyarmir.pizco.example"
perf_app="es.wiyarmir.pizco.example.perf"
runner="$perf_app/androidx.test.runner.AndroidJUnitRunner"
# Where PerfRecord writes: the app's own externalMediaDirs[0]/perf. The instrumentation runs in the
# app's process, under its uid, which may write there and not under the instrumentation's (R-497).
device_records="/sdcard/Android/media/$app/perf"
device_models="/sdcard/Android/data/$app/files/models"

gradlew="${PIZCO_PERF_GRADLEW:-$here/gradlew}"
outputs="${PIZCO_PERF_OUTPUTS:-$here}"
evidence_root="${PIZCO_PERF_EVIDENCE_ROOT:-$root/docs/evidence}"

cases=(
  "RuntimeOverheadPerf#turn"
  "RuntimeOverheadPerf#toolCall"
  "RuntimeOverheadPerf#checkpoint"
  "EmbeddedPerf#subset"
)
measured_repeats=10
thermal_ok='Thermal Status: [01]$'

adb="$(command -v adb || echo "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}/platform-tools/adb")"
if [[ ! -x "$adb" ]]; then
  echo "no adb at $adb" >&2
  exit 2
fi
on_device() { "$adb" -s "$serial" "$@"; }

# ---------------------------------------------------------------------------------------------
# 1. The device
# ---------------------------------------------------------------------------------------------
state="$("$adb" devices | awk -v s="$serial" '$1 == s { print $2 }')"
if [[ "$state" != "device" ]]; then
  echo "adb does not list $serial as an authorised device (state: ${state:-absent})" >&2
  exit 1
fi
qemu="$(on_device shell getprop ro.kernel.qemu | tr -d '\r')$(on_device shell getprop ro.boot.qemu | tr -d '\r')"
rehearsal=false
if [[ -n "$qemu" && "$qemu" != 0 && "$qemu" != 00 ]]; then
  if [[ "${PIZCO_PERF_ALLOW_EMULATOR:-}" != 1 ]]; then
    echo "$serial is an emulator (ro.kernel.qemu/ro.boot.qemu: $qemu); performance figures are" \
      "recorded on a physical device only (PIZCO_PERF_ALLOW_EMULATOR=1 rehearses the pipeline," \
      "never as evidence)" >&2
    exit 1
  fi
  real() { python3 -c 'import os, sys; print(os.path.realpath(sys.argv[1]))' "$1"; }
  docs_evidence="$(real "$root/docs/evidence")"
  target="$(real "$evidence_root")"
  if [[ "$target" == "$docs_evidence" || "$target" == "$docs_evidence"/* ]]; then
    echo "a rehearsal on an emulator is not evidence and is never under docs/evidence: set" \
      "PIZCO_PERF_EVIDENCE_ROOT to a directory outside it" >&2
    exit 1
  fi
  rehearsal=true
  label="$label-rehearsal-not-evidence"
  echo "== $serial is an emulator: REHEARSAL, not evidence"
fi
device_model="$(on_device shell getprop ro.product.model | tr -d '\r')"
device_release="$(on_device shell getprop ro.build.version.release | tr -d '\r')"
device_sdk="$(on_device shell getprop ro.build.version.sdk | tr -d '\r')"
device_abi="$(on_device shell getprop ro.product.cpu.abi | tr -d '\r')"
echo "== device: $serial — $device_model, Android $device_release (API $device_sdk), $device_abi"
export ANDROID_SERIAL="$serial"

# ---------------------------------------------------------------------------------------------
# 2. Where this run's record goes, refused if occupied, before anything is installed
# ---------------------------------------------------------------------------------------------
slug="$(echo "$device_model" | tr '[:upper:] ' '[:lower:]-')"
evidence="$evidence_root/$(date +%Y-%m-%d)-$slug-perf-$label"
if [[ -d "$evidence" ]] && [[ -n "$(find "$evidence" -mindepth 1 -print -quit)" ]]; then
  echo "${evidence#"$root"/} already holds files: it is another run's evidence. Choose another" \
    "label." >&2
  exit 1
fi
mkdir -p "$evidence"
if [[ "$rehearsal" == true ]]; then
  echo "This is a rehearsal of perf.sh on an emulator: not evidence. Its figures describe nothing." \
    >"$evidence/NOT-EVIDENCE.txt"
fi
echo "== this run's record goes to ${evidence#"$root"/}"

# ---------------------------------------------------------------------------------------------
# 3. The benchmark build, installed
# ---------------------------------------------------------------------------------------------
echo "== assembling the benchmark app and the :perf instrumentation"
"$gradlew" -p "$here" :app:assembleBenchmark :perf:assembleBenchmark

app_apk="$outputs/app/build/outputs/apk/benchmark/app-benchmark.apk"
perf_apk="$outputs/perf/build/outputs/apk/benchmark/perf-benchmark.apk"
for apk in "$app_apk" "$perf_apk"; do
  [[ -f "$apk" ]] || { echo "no APK at $apk after assembling" >&2; exit 1; }
done

echo "== installing both benchmark APKs on $serial"
on_device install -r -t "$app_apk"
on_device install -r -t "$perf_apk"
for package in "$app" "$perf_app"; do
  installed="$(on_device shell pm path "$package" | tr -d '\r')"
  if [[ "$installed" != package:* ]]; then
    echo "pm path $package found nothing on $serial after the install: ${installed:-nothing}" >&2
    exit 1
  fi
  echo "   installed: $installed"
done
if on_device shell dumpsys package "$app" | grep -E 'pkgFlags=\[.*DEBUGGABLE' >/dev/null; then
  echo "the installed $app is DEBUGGABLE: it is not the benchmark build" >&2
  exit 1
fi

# ---------------------------------------------------------------------------------------------
# 4. The model, in the app's external files directory, and its checksum there
# ---------------------------------------------------------------------------------------------
pinned="$root/pizco-model-llama/pinned.properties"
model_file="$(sed -n 's/^modelFile=//p' "$pinned")"
model_sha="$(sed -n 's/^modelSha256=//p' "$pinned")"
local_model="${PIZCO_MODEL_DIR:-$HOME/models}/$model_file"
if [[ ! -f "$local_model" ]]; then
  echo "no model at $local_model (set PIZCO_MODEL_DIR to where $model_file lives)" >&2
  exit 1
fi
model_path="$device_models/$model_file"
model_bytes="$(wc -c <"$local_model" | tr -d ' ')"

probe="$(printf '%q ' "$adb" -s "$serial" shell dumpsys thermalservice)"
# A setup invocation: measures nothing and writes no record, but like every am instrument it runs
# only after a fresh thermal probe passes, here with no cooldown (there is no previous run to cool
# from). Prints the instrumentation's output and fails unless it reports OK (1 test).
setup_step() {
  local step="$1"
  shift
  local gate_file="$evidence/gate-setup-$step.json"
  if ! PIZCO_PERF_COOLDOWN_SECONDS=0 perf_gate "$probe" "$thermal_ok" 'Thermal Status:' \
    >"$gate_file"; then
    echo "thermal gate timeout before the $step setup step" >&2
    return 1
  fi
  local output="$evidence/instrument-setup-$step.txt"
  on_device shell am instrument -w -e class "$perf_app.EmbeddedPerf#$step" ${@+"$@"} "$runner" |
    tr -d '\r' >"$output"
  grep -q '^OK (1 test)' "$output"
}

if ! setup_step prepareModelDirectory; then
  echo "the app did not create $device_models; see instrument-setup-prepareModelDirectory.txt" >&2
  exit 1
fi
echo "== pushing $model_file to $model_path"
on_device push "$local_model" "$model_path"
on_device shell chmod 0644 "$model_path"
device_sha="$(on_device shell sha256sum "$model_path" | tr -d '\r' | awk '{print $1}')"
if [[ "$device_sha" != "$model_sha" ]]; then
  echo "the model at $model_path on $serial reads back sha256 '${device_sha:-nothing}';" \
    "$pinned pins $model_sha" >&2
  exit 1
fi
echo "   $device_sha matches pinned.properties"
if ! setup_step verifyModel -e pizcoPerfModel "$model_path" -e pizcoPerfModelSha256 "$model_sha" \
  -e pizcoPerfModelBytes "$model_bytes"; then
  echo "the app could not verify $model_path ($model_bytes bytes, sha256 $model_sha) from its own" \
    "process; see instrument-setup-verifyModel.txt. Nothing was measured." >&2
  exit 1
fi
echo "   the app reads the same $model_bytes bytes and SHA-256"

# ---------------------------------------------------------------------------------------------
# 5-6. The cases, one fresh process per record, each behind the gate
# ---------------------------------------------------------------------------------------------
on_device shell rm -rf "$device_records"
mkdir -p "$evidence/records"

pull_records() {
  on_device pull "$device_records/." "$evidence/records" >/dev/null || true
}

thermal_now() {
  on_device shell dumpsys thermalservice | tr -d '\r' | grep -m 1 'Thermal Status:' || true
}
thermal_at_start="$(thermal_now)"

for case in "${cases[@]}"; do
  case_name="${case/\#/.}"
  class="es.wiyarmir.pizco.example.perf.$case"
  for ((repeat = 0; repeat <= measured_repeats; repeat++)); do
    warm=0
    ((repeat == 0)) && warm=1
    gate_file="$evidence/gate-$case_name-$repeat.json"
    if ! perf_gate "$probe" "$thermal_ok" 'Thermal Status:' >"$gate_file"; then
      echo "thermal gate timeout before $case_name repeat $repeat: the run stops here, with the" \
        "records so far pulled into ${evidence#"$root"/}/records; the case is incomplete" >&2
      pull_records
      exit 1
    fi
    extra=()
    if [[ "$case" == EmbeddedPerf* ]]; then
      extra=(-e pizcoPerfModel "$model_path")
    fi
    echo "== $case_name repeat $repeat (warm-up: $warm)"
    output="$evidence/instrument-$case_name-$repeat.txt"
    on_device shell am instrument -w -e class "$class" -e pizcoPerfRepeat "$repeat" \
      -e pizcoPerfWarmUp "$warm" ${extra[@]+"${extra[@]}"} "$runner" | tr -d '\r' >"$output"
    record="$case_name-$repeat.json"
    if ! on_device shell ls "$device_records" | tr -d '\r' | grep -qxF "$record"; then
      echo "$case_name repeat $repeat left no record ($device_records/$record); the run stops" \
        "here rather than summarise fewer than ten measured records" >&2
      pull_records
      exit 1
    fi
    if ! grep -q '^OK (1 test)' "$output"; then
      echo "$case_name repeat $repeat did not report OK (1 test); see ${output#"$root"/}" >&2
      pull_records
      exit 1
    fi
  done
done
thermal_at_end="$(thermal_now)"

# ---------------------------------------------------------------------------------------------
# 7. The record
# ---------------------------------------------------------------------------------------------
echo "== pulling records into ${evidence#"$root"/}/records"
pull_records
mkdir -p "$evidence/r8"
cp "$outputs/app/build/outputs/r8-benchmark/seeds.txt" \
  "$outputs/app/build/outputs/r8-benchmark/configuration.txt" "$evidence/r8/"
cp "$here/app/proguard-benchmark.pro" "$evidence/r8/"

python3 - "$evidence/run.json" <<PY
import json, sys
json.dump({
    "revision": "$(cd "$root" && git rev-parse HEAD)",
    "workingTree": "$(cd "$root" && { git diff --quiet && git diff --cached --quiet && echo clean || echo dirty; })",
    "device": {"serial": "$serial", "model": "$device_model", "release": "$device_release",
               "sdk": "$device_sdk", "abi": "$device_abi"},
    "build": "benchmark",
    "rehearsal": $([[ "$rehearsal" == true ]] && echo True || echo False),
    "model": {"file": "$model_file", "sha256": "$device_sha", "path": "$model_path",
              "bytes": $model_bytes, "verifiedOnDevice": True, "verifiedByApp": True},
    "gate": {"cooldownSeconds": ${PIZCO_PERF_COOLDOWN_SECONDS:-60},
             "pollSeconds": ${PIZCO_PERF_POLL_SECONDS:-30},
             "timeoutSeconds": ${PIZCO_PERF_TIMEOUT_SECONDS:-1200},
             "probe": "adb shell dumpsys thermalservice", "ok": "$thermal_ok"},
    "thermalAtStart": "$thermal_at_start",
    "thermalAtEnd": "$thermal_at_end",
    "cases": [c.replace("#", ".") for c in "${cases[*]}".split()],
    "measuredRepeats": $measured_repeats,
}, open(sys.argv[1], "w"), indent=2)
PY

echo "== summary"
python3 "$root/examples/perf/perf_summary.py" "$evidence"
echo "== record complete: ${evidence#"$root"/}"
