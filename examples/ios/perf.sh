#!/usr/bin/env bash
# Release-configuration runtime performance on one physical iPhone (P-14, R-238).
#
#     DEVELOPMENT_TEAM=XXXXXXXXXX examples/ios/perf.sh <udid> <label>
#
# Everything is addressed to one device by UDID with `--device`, as in device.sh. devicectl does
# not reach the iOS Simulator, so there is no simulator rehearsal: these figures are device figures
# or nothing.
#
# What it does, in order:
#   1. prints the Auto-Lock requirement, checks the UDID is a paired device and records what it is
#      (its marketing name names the evidence directory), reads its lock state
#      (`devicectl device info lockState`) and stops on a locked phone, and refuses a non-empty
#      docs/evidence/<date>-<device>-perf-<label>/, before anything is built;
#   2. builds the `PizcoExamplePerf` scheme in the `Perf` configuration (Release plus the `PERF`
#      compilation condition, on `PizcoExampleDevice`, which links PizcoLlama), refuses a bundle
#      whose binary does not carry the Perf launch arguments, installs it and checks devicectl
#      lists it;
#   3. checks the local GGUF against pinned.properties, copies it into the app container's
#      Documents/, then has the app itself open the container's copy and check its size and SHA-256
#      in one ungated launch (`-pizco.perfVerifyModel`), which measures nothing and is the container
#      checksum (R-505); a mismatch at either stops the run before the first gated case. The Perf
#      build is Release, so device.sh's debug-only `-pizco.checksum` launch does not exist in it;
#   4. per case, one warm-up launch and ten measured ones, each its own
#      `devicectl device process launch --console --terminate-existing` and so its own process,
#      each preceded by the shared cooldown and thermal gate (examples/perf/perf_gate.sh) whose
#      probe is a fresh `-pizco.thermalProbe` launch every poll: the app writes
#      Documents/thermal.json from `ProcessInfo.thermalState` and exits, perf.sh copies it out, and
#      the gate passes on `nominal` or `fair`. A probe launch devicectl refuses (a locked phone) or
#      that does not end aborts the gate at once (`PERF_GATE_ABORT`) rather than waiting out its
#      timeout. The gate's line is saved as gate-<case>-<n>.json (valid JSON, `"timeout": true` when
#      it timed out, `"aborted": true` when it was aborted) and the launch's console as
#      launch-<case>-<n>.txt;
#   5. after every measured launch, copies its record, Documents/perf/<case>-<n>.json, into
#      records/ and checks it is this launch's (every launch carries a fresh `-pizco.perfNonce`,
#      which the app writes into what it produces). A launch that leaves no record, or a record
#      another launch wrote, stops the run with exit 1, and so does an app-reported failure (for
#      example an embedded generation that did not complete), whose error file is copied into
#      failed/;
#   6. writes run.json and runs examples/perf/perf_summary.py, which exits 1 unless every case has
#      one warm-up and ten measured records from eleven distinct pids.
#
# The phone must stay unlocked for the whole run (Settings > Display & Brightness > Auto-Lock:
# Never): devicectl cannot launch an app on a locked device. perf.sh prints this at the start, reads
# the lock state before the build, the model check and every gate, and stops on a refused launch.
#
# Every launch is bounded twice (R-507): the app's own watchdog (`PerfWatchdog`: probe 30 s, model
# check 300 s, bridged case 300 s, embedded 900 s) writes an error file and exits 2, and perf.sh
# kills a devicectl launch that outlives that bound by 60 s and stops the run.
#
# Environment:
#   DEVELOPMENT_TEAM              the signing team; required, and never committed
#   PIZCO_MODEL_DIR               where the GGUF lives (default ~/models)
#   PIZCO_PERF_COOLDOWN_SECONDS   fixed cooldown before every measured launch (default 60)
#   PIZCO_PERF_POLL_SECONDS       thermal probe interval (default 30)
#   PIZCO_PERF_TIMEOUT_SECONDS    thermal gate timeout (default 1200)
# For tests/perf-ordering-test.sh only, which replaces devicectl, xcodebuild and xcodegen:
#   PIZCO_PERF_DERIVED, PIZCO_PERF_PINNED, PIZCO_PERF_EVIDENCE_ROOT,
#   PIZCO_PERF_HOST_LIMIT_SECONDS (one host-side launch bound for every launch)
set -euo pipefail

if [[ $# -ne 2 ]]; then
  echo "usage: DEVELOPMENT_TEAM=… ${BASH_SOURCE[0]##*/} <device udid> <label>" >&2
  exit 2
fi
udid="$1"
label="$2"
: "${DEVELOPMENT_TEAM:?set DEVELOPMENT_TEAM to the signing team; it is never committed}"
team="$DEVELOPMENT_TEAM"

echo "================================================================================"
echo "  The iPhone must stay UNLOCKED for the whole run, which takes over an hour:"
echo "  Settings > Display & Brightness > Auto-Lock: Never. devicectl cannot launch an"
echo "  app on a locked phone, and perf.sh stops at the first refused launch."
echo "================================================================================"

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
# shellcheck source=../perf/perf_gate.sh
source "$root/examples/perf/perf_gate.sh"

project="$here/PizcoExample"
scheme="PizcoExamplePerf"
configuration="Perf"
app_id="es.wiyarmir.pizco.example"
derived="${PIZCO_PERF_DERIVED:-$project/.build/xcodebuild-perf}"
pinned="${PIZCO_PERF_PINNED:-$root/pizco-model-llama/pinned.properties}"
evidence_root="${PIZCO_PERF_EVIDENCE_ROOT:-$root/docs/evidence}"

cases=(bridgedTurn bridgedToolCall bridgedCheckpoint embedded)
measured_repeats=10
thermal_ok='"state":"(nominal|fair)"'

# The app's own watchdog bounds, in seconds, as PerfWatchdog in App/Perf/PerfRunner.swift sets them
# (R-507). perf.sh's bound on each devicectl launch is the app's plus host_margin.
app_bound_probe=30
app_bound_check=300
app_bound_bridged=300
app_bound_embedded=900
host_margin=60
host_limit() { echo "${PIZCO_PERF_HOST_LIMIT_SECONDS:-$(($1 + host_margin))}"; }

lock_hint="Is the phone locked? It must stay unlocked for the whole run (Settings > Display &"
lock_hint+=" Brightness > Auto-Lock: Never)."

scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT

devicectl() { xcrun devicectl "$@"; }

# Copies <container path> out of the app's data container to <host file>. Whether devicectl reads
# --destination as the file or as a directory to put it in, the file ends up at <host file>.
# Returns 1, printing devicectl's error on stderr, when the container holds no such file.
copy_out() {
  local source="$1" target="$2" name="${1##*/}" tmp
  tmp="$(mktemp -d "$scratch/copy.XXXXXX")"
  devicectl device copy from --device "$udid" --domain-type appDataContainer \
    --domain-identifier "$app_id" --source "$source" --destination "$tmp/$name" \
    >"$tmp.log" 2>&1 || true
  if [[ -f "$tmp/$name" ]]; then
    mv "$tmp/$name" "$target"
  elif [[ -f "$tmp/$name/$name" ]]; then
    mv "$tmp/$name/$name" "$target"
  else
    sed 's/^/   devicectl: /' "$tmp.log" >&2
    rm -rf "$tmp" "$tmp.log"
    return 1
  fi
  rm -rf "$tmp" "$tmp.log"
}

# The first line of a devicectl output file that names an error, else its last non-empty line.
first_error() {
  local line
  line="$(grep -m 1 -iE 'error|unable|fail|locked|denied' "$1" 2>/dev/null || true)"
  [[ -n "$line" ]] || line="$(grep -v '^[[:space:]]*$' "$1" 2>/dev/null | tail -1 || true)"
  echo "${line:-devicectl printed nothing}"
}

# Launches the app with <args…>, waits for it to exit (--console) for at most <limit> seconds, and
# writes devicectl's output to <console file>. Returns devicectl's status, or 124 after killing a
# launch that outlived <limit>. macOS has no timeout(1): devicectl runs in the background and a
# watcher kills it when the limit passes; the watcher is stopped as soon as the launch ends.
launch_app() {
  local console="$1" limit="$2" marker pid watcher status=0
  shift 2
  marker="$(mktemp "$scratch/killed.XXXXXX")"
  rm -f "$marker"
  xcrun devicectl device process launch --device "$udid" --console --terminate-existing \
    "$app_id" "$@" >"$console" 2>&1 &
  pid=$!
  (sleep "$limit" & wait $! && { touch "$marker"; kill -TERM "$pid"; }) >/dev/null 2>&1 &
  watcher=$!
  wait "$pid" || status=$?
  pkill -P "$watcher" 2>/dev/null || true
  wait "$watcher" 2>/dev/null || true
  if [[ -f "$marker" ]]; then
    rm -f "$marker"
    echo "perf.sh: killed after $limit s" >>"$console"
    return 124
  fi
  return "$status"
}

# Stops the run when devicectl reports the phone locked. Its lockState JSON was not observable on
# this machine without a phone, so any `isLocked`, `locked` or `deviceLocked` key set true counts
# as locked; a reading it cannot interpret is printed and the launches decide (R-508).
check_unlocked() {
  local when="$1" out="$scratch/lock-state.json" verdict
  if ! devicectl device info lockState --device "$udid" --quiet --json-output "$out" \
    >/dev/null 2>"$scratch/lock-state.err"; then
    echo "   lock state ($when): devicectl could not read it: $(first_error "$scratch/lock-state.err")"
    return 0
  fi
  verdict="$(python3 - "$out" <<'PY'
import json, sys
found = []
def walk(value):
    if isinstance(value, dict):
        for key, item in value.items():
            if key.lower() in ("islocked", "locked", "devicelocked") and isinstance(item, bool):
                found.append(item)
            walk(item)
    elif isinstance(value, list):
        for item in value:
            walk(item)
try:
    walk(json.load(open(sys.argv[1])))
except ValueError:
    pass
print("locked" if any(found) else "unlocked" if found else "unknown")
PY
)"
  case "$verdict" in
    locked)
      echo "$udid is locked ($when): devicectl cannot launch an app on it. Unlock it and set" \
        "Settings > Display & Brightness > Auto-Lock: Never, then run again." >&2
      exit 1
      ;;
    unknown) echo "   lock state ($when): not recognised: $(tr -d '\n' <"$out")" ;;
  esac
}

new_nonce() { uuidgen | tr '[:upper:]' '[:lower:]'; }

# The gate's probe: a fresh launch that writes Documents/thermal.json and exits, every poll. Prints
# the file only when it carries this launch's nonce; a thermal.json an earlier launch left behind is
# never an answer.
#
# A probe launch that does not end, or that devicectl refuses (non-zero, and no thermal.json of its
# own: a locked phone, most likely), can never answer, so it prints `PERF_GATE_ABORT: <reason>` and
# the gate stops at once instead of polling until its timeout.
thermal_probe() {
  local nonce status=0 console="$scratch/probe-console.txt" limit
  nonce="$(new_nonce)"
  limit="$(host_limit "$app_bound_probe")"
  launch_app "$console" "$limit" -pizco.thermalProbe -pizco.perfNonce "$nonce" || status=$?
  if ((status == 124)); then
    echo "PERF_GATE_ABORT: the probe launch did not end within $limit s and was killed"
    return 0
  fi
  rm -f "$scratch/thermal.json"
  if copy_out Documents/thermal.json "$scratch/thermal.json" 2>"$scratch/probe-copy.err" &&
    grep -qF "\"nonce\":\"$nonce\"" "$scratch/thermal.json"; then
    cat "$scratch/thermal.json"
    echo
    return 0
  fi
  if ((status != 0)); then
    echo "PERF_GATE_ABORT: devicectl refused the probe launch: $(first_error "$console"). $lock_hint"
  elif [[ -f "$scratch/thermal.json" ]]; then
    echo "thermal probe: Documents/thermal.json is not this launch's (stale)"
  else
    echo "thermal probe: the launch left no Documents/thermal.json: $(first_error "$scratch/probe-copy.err")"
  fi
}

# ---------------------------------------------------------------------------------------------
# 1. The device, and where this run's record goes
# ---------------------------------------------------------------------------------------------
devices="$(devicectl list devices)"
if ! grep -q "$udid" <<<"$devices"; then
  echo "devicectl does not list $udid as a paired device" >&2
  exit 1
fi
device_line="$(grep -m1 "$udid" <<<"$devices")"
details="$(devicectl device info details --device "$udid" --quiet --json-output /dev/stdout)"
IFS=$'\t' read -r device_name device_model_id device_os <<<"$(python3 -c '
import json, sys
result = json.load(sys.stdin)["result"]
hardware = result["hardwareProperties"]
os_version = result.get("deviceProperties", {}).get("osVersionNumber", "unknown")
print(hardware["marketingName"] + "\t" + hardware["productType"] + "\t" + os_version)' <<<"$details")"
if [[ -z "$device_name" || -z "$device_model_id" ]]; then
  echo "devicectl reported no marketing name or model identifier for $udid" >&2
  exit 1
fi
echo "== device: $udid — $device_name ($device_model_id), iOS $device_os"
check_unlocked "before the build"

slug="$(echo "$device_name" | tr '[:upper:] ' '[:lower:]-')"
evidence="$evidence_root/$(date +%Y-%m-%d)-$slug-perf-$label"
if [[ -d "$evidence" ]] && [[ -n "$(find "$evidence" -mindepth 1 -print -quit)" ]]; then
  echo "${evidence#"$root"/} already holds files: it is another run's evidence. Choose another" \
    "label." >&2
  exit 1
fi
mkdir -p "$evidence"
echo "== this run's record goes to ${evidence#"$root"/}"

# ---------------------------------------------------------------------------------------------
# 2. The Perf build, installed
# ---------------------------------------------------------------------------------------------
echo "== xcodegen"
(cd "$project" && env -u DEVELOPMENT_TEAM xcodegen generate --quiet)

echo "== building $scheme ($configuration) for $udid"
xcodebuild build \
  -project "$project/PizcoExample.xcodeproj" \
  -scheme "$scheme" \
  -configuration "$configuration" \
  -destination "id=$udid" \
  -derivedDataPath "$derived" \
  SWIFT_TREAT_WARNINGS_AS_ERRORS=YES \
  DEVELOPMENT_TEAM="$team"

app_bundle="$derived/Build/Products/$configuration-iphoneos/PizcoExampleDevice.app"
if [[ ! -f "$app_bundle/PizcoExampleDevice" ]]; then
  echo "no app binary at $app_bundle after the build" >&2
  exit 1
fi
# The Perf build is the only one whose binary answers -pizco.thermalProbe (`#if PERF`); a Release
# or Debug bundle at this path would install fine and then never write a record.
if ! grep -aqF -- '-pizco.thermalProbe' "$app_bundle/PizcoExampleDevice"; then
  echo "$app_bundle is not the Perf build: its binary carries no -pizco.thermalProbe" >&2
  exit 1
fi

echo "== installing $app_bundle"
devicectl device install app --device "$udid" "$app_bundle"
installed="$(devicectl device info apps --device "$udid" --bundle-id "$app_id")"
if ! grep -q "$app_id" <<<"$installed"; then
  echo "devicectl found no installed $app_id on $udid after the install" >&2
  exit 1
fi
echo "   installed: $app_id ($scheme, $configuration)"

# ---------------------------------------------------------------------------------------------
# 3. The model: the local file, the container's copy, and the app's own reading of it
# ---------------------------------------------------------------------------------------------
model_file="$(sed -n 's/^modelFile=//p' "$pinned")"
model_sha="$(sed -n 's/^modelSha256=//p' "$pinned")"
model_bytes="$(sed -n 's/^modelBytes=//p' "$pinned")"
local_model="${PIZCO_MODEL_DIR:-$HOME/models}/$model_file"
if [[ ! -f "$local_model" ]]; then
  echo "no model at $local_model (set PIZCO_MODEL_DIR to where $model_file lives)" >&2
  exit 1
fi
sha_and_bytes() { echo "$(shasum -a 256 "$1" | awk '{print $1}') $(wc -c <"$1" | tr -d ' ')"; }
read -r local_sha local_bytes <<<"$(sha_and_bytes "$local_model")"
if [[ "$local_sha" != "$model_sha" || "$local_bytes" != "$model_bytes" ]]; then
  echo "$local_model is $local_bytes bytes, sha256 $local_sha; $pinned pins $model_bytes bytes," \
    "sha256 $model_sha" >&2
  exit 1
fi

echo "== copying $model_file into the app container on $udid"
devicectl device copy to --device "$udid" --domain-type appDataContainer \
  --domain-identifier "$app_id" --source "$local_model" --destination "Documents/$model_file"

echo "== the app opens the container's copy and checks it (one launch, ungated: it measures nothing)"
check_unlocked "before the model check"
nonce="$(new_nonce)"
status=0
limit="$(host_limit "$app_bound_check")"
launch_app "$evidence/launch-verify-model.txt" "$limit" -pizco.perfVerifyModel "$model_file" \
  -pizco.perfModelBytes "$model_bytes" -pizco.perfModelSha256 "$model_sha" \
  -pizco.perfNonce "$nonce" || status=$?
if ((status == 124)); then
  echo "the app's model check did not end within $limit s and was killed; see" \
    "launch-verify-model.txt. Nothing was measured." >&2
  exit 1
fi
if ! copy_out Documents/perf/verify-model.json "$evidence/verify-model.json" ||
  ! python3 - "$evidence/verify-model.json" "$nonce" "$model_sha" "$model_bytes" <<'PY'; then
import json, sys
check = json.load(open(sys.argv[1]))
ok = (check.get("nonce") == sys.argv[2] and check.get("ok") is True
      and check.get("sha256") == sys.argv[3] and check.get("bytes") == int(sys.argv[4]))
sys.exit(0 if ok else 1)
PY
  echo "the app could not verify Documents/$model_file ($model_bytes bytes, sha256 $model_sha)" \
    "from its own process; see verify-model.json and launch-verify-model.txt. Nothing was" \
    "measured." >&2
  if ((status != 0)); then
    echo "devicectl's launch ended $status: $(first_error "$evidence/launch-verify-model.txt")." \
      "$lock_hint" >&2
  fi
  exit 1
fi
echo "   the app reads the same $model_bytes bytes and SHA-256"

# The embedded case's prompt: the first evaluation/device-scenarios case by file name, as on Android.
scenario_file="$(find "$root/evaluation/device-scenarios" -name '*.json' ! -name '*.schema.json' |
  sort | head -1)"
IFS=$'\t' read -r scenario_id scenario_prompt <<<"$(python3 -c '
import json, sys
scenario = json.load(open(sys.argv[1]))
print(scenario["id"] + "\t" + scenario["prompt"])' "$scenario_file")"

# ---------------------------------------------------------------------------------------------
# 4-5. The cases, one fresh process per record, each behind the gate
# ---------------------------------------------------------------------------------------------
mkdir -p "$evidence/records"
for case in "${cases[@]}"; do
  for ((repeat = 0; repeat <= measured_repeats; repeat++)); do
    warm=0
    ((repeat == 0)) && warm=1
    check_unlocked "before $case repeat $repeat" >/dev/null
    gate_status=0
    perf_gate thermal_probe "$thermal_ok" '"state"|thermal probe:' \
      >"$evidence/gate-$case-$repeat.json" || gate_status=$?
    if ((gate_status == 2)); then
      echo "the thermal gate before $case repeat $repeat was aborted (above): the run stops" \
        "here, with the records so far in ${evidence#"$root"/}/records" >&2
      exit 1
    elif ((gate_status != 0)); then
      echo "thermal gate timeout before $case repeat $repeat: the run stops here, with the" \
        "records so far in ${evidence#"$root"/}/records; the case is incomplete" >&2
      exit 1
    fi
    extra=()
    bound="$app_bound_bridged"
    if [[ "$case" == embedded ]]; then
      bound="$app_bound_embedded"
      extra=(-pizco.perfModel "$model_file" -pizco.perfScenario "$scenario_id"
        -pizco.perfPrompt "$scenario_prompt")
    fi
    nonce="$(new_nonce)"
    echo "== $case repeat $repeat (warm-up: $warm)"
    console="$evidence/launch-$case-$repeat.txt"
    status=0
    limit="$(host_limit "$bound")"
    launch_app "$console" "$limit" -pizco.perf "$case" -pizco.perfRepeat "$repeat" \
      -pizco.perfWarmUp "$warm" -pizco.perfNonce "$nonce" ${extra[@]+"${extra[@]}"} || status=$?
    if ((status == 124)); then
      echo "$case repeat $repeat did not end within $limit s (the app's own watchdog is" \
        "$bound s) and was killed; the run stops here. See ${console#"$root"/}" >&2
      exit 1
    fi
    record="$evidence/records/$case-$repeat.json"
    if ! copy_out "Documents/perf/$case-$repeat.json" "$record"; then
      mkdir -p "$evidence/failed"
      error="$evidence/failed/$case-$repeat.error.json"
      if copy_out "Documents/perf/$case-$repeat.error.json" "$error" 2>/dev/null &&
        grep -qF "\"nonce\":\"$nonce\"" "$error"; then
        echo "$case repeat $repeat failed in the app and left no record:" \
          "$(python3 -c 'import json, sys; print(json.load(open(sys.argv[1])).get("error"))' "$error")" >&2
      else
        rm -f "$error"
        echo "$case repeat $repeat left no record (Documents/perf/$case-$repeat.json); the run" \
          "stops here rather than summarise fewer than ten measured records. devicectl:" \
          "$(first_error "$console"). $lock_hint" >&2
      fi
      exit 1
    fi
    if ! python3 - "$record" "$nonce" "$case" "$repeat" "$warm" <<'PY'; then
import json, sys
record = json.load(open(sys.argv[1]))
ok = (record.get("labels", {}).get("nonce") == sys.argv[2] and record.get("case") == sys.argv[3]
      and record.get("repeat") == int(sys.argv[4]) and record.get("warmUp") is (sys.argv[5] == "1")
      and record.get("platform") == "ios")
sys.exit(0 if ok else 1)
PY
      mkdir -p "$evidence/failed"
      mv "$record" "$evidence/failed/$case-$repeat.not-this-launch.json"
      echo "Documents/perf/$case-$repeat.json is not this launch's record (nonce, case, repeat or" \
        "warm-up differ): an earlier launch wrote it and this one wrote none; the run stops here" >&2
      exit 1
    fi
  done
done

# ---------------------------------------------------------------------------------------------
# 6. The record
# ---------------------------------------------------------------------------------------------
RUN_REVISION="$(cd "$root" && git rev-parse HEAD)" \
RUN_TREE="$(cd "$root" && { git diff --quiet && git diff --cached --quiet && echo clean || echo dirty; })" \
RUN_UDID="$udid" RUN_NAME="$device_name" RUN_MODEL_ID="$device_model_id" RUN_OS="$device_os" \
RUN_LINE="$device_line" RUN_XCODE="$(xcodebuild -version | head -1)" RUN_SCHEME="$scheme" \
RUN_MODEL_FILE="$model_file" RUN_MODEL_SHA="$model_sha" RUN_MODEL_BYTES="$model_bytes" \
RUN_SCENARIO_ID="$scenario_id" RUN_SCENARIO_FILE="${scenario_file#"$root"/}" \
RUN_COOLDOWN="${PIZCO_PERF_COOLDOWN_SECONDS:-60}" RUN_POLL="${PIZCO_PERF_POLL_SECONDS:-30}" \
RUN_TIMEOUT="${PIZCO_PERF_TIMEOUT_SECONDS:-1200}" RUN_OK="$thermal_ok" \
RUN_CASES="${cases[*]}" \
RUN_REPEATS="$measured_repeats" python3 - "$evidence/run.json" <<'PY'
import json, os, sys
env = os.environ

json.dump({
    "revision": env["RUN_REVISION"],
    "workingTree": env["RUN_TREE"],
    "platform": "ios",
    "device": {"udid": env["RUN_UDID"], "name": env["RUN_NAME"], "model": env["RUN_MODEL_ID"],
               "os": env["RUN_OS"], "line": env["RUN_LINE"]},
    "xcode": env["RUN_XCODE"],
    "scheme": env["RUN_SCHEME"],
    "build": "Perf (Release)",
    "model": {"file": env["RUN_MODEL_FILE"], "sha256": env["RUN_MODEL_SHA"],
              "bytes": int(env["RUN_MODEL_BYTES"]), "path": "Documents/" + env["RUN_MODEL_FILE"],
              "verifiedByApp": True},
    "scenario": {"id": env["RUN_SCENARIO_ID"], "file": env["RUN_SCENARIO_FILE"]},
    "gate": {"cooldownSeconds": int(env["RUN_COOLDOWN"]), "pollSeconds": int(env["RUN_POLL"]),
             "timeoutSeconds": int(env["RUN_TIMEOUT"]),
             "probe": "a fresh -pizco.thermalProbe launch: ProcessInfo.thermalState",
             "ok": env["RUN_OK"]},
    "cases": env["RUN_CASES"].split(),
    "measuredRepeats": int(env["RUN_REPEATS"]),
}, open(sys.argv[1], "w"), indent=2)
PY

echo "== summary"
python3 "$root/examples/perf/perf_summary.py" "$evidence"
echo "== record complete: ${evidence#"$root"/}"
