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
#   1. checks the UDID is a paired device and records what it is (its marketing name names the
#      evidence directory), and refuses a non-empty docs/evidence/<date>-<device>-perf-<label>/,
#      before anything is built;
#   2. builds the `PizcoExamplePerf` scheme in the `Perf` configuration (Release plus the `PERF`
#      compilation condition, on `PizcoExampleDevice`, which links PizcoLlama), refuses a bundle
#      whose binary does not carry the Perf launch arguments, installs it and checks devicectl
#      lists it;
#   3. checks the local GGUF against pinned.properties, copies it into the app container's
#      Documents/, copies it back out and checks size and SHA-256 again (the container checksum),
#      then has the app itself open it and check its size and SHA-256 in one ungated launch
#      (`-pizco.perfVerifyModel`), which measures nothing; a mismatch at any of the three stops the
#      run before the first gated case. The Perf build is Release, so device.sh's debug-only
#      `-pizco.checksum` launch does not exist in it;
#   4. per case, one warm-up launch and ten measured ones, each its own
#      `devicectl device process launch --console --terminate-existing` and so its own process,
#      each preceded by the shared cooldown and thermal gate (examples/perf/perf_gate.sh) whose
#      probe is a fresh `-pizco.thermalProbe` launch every poll: the app writes
#      Documents/thermal.json from `ProcessInfo.thermalState` and exits, perf.sh copies it out, and
#      the gate passes on `nominal` or `fair`. The gate's line is saved as gate-<case>-<n>.json
#      (valid JSON, `"timeout": true` when it timed out) and the launch's console as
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
# Never): devicectl cannot launch an app on a locked device, and such a launch leaves no record.
#
# Environment:
#   DEVELOPMENT_TEAM              the signing team; required, and never committed
#   PIZCO_MODEL_DIR               where the GGUF lives (default ~/models)
#   PIZCO_PERF_COOLDOWN_SECONDS   fixed cooldown before every measured launch (default 60)
#   PIZCO_PERF_POLL_SECONDS       thermal probe interval (default 30)
#   PIZCO_PERF_TIMEOUT_SECONDS    thermal gate timeout (default 1200)
# For tests/perf-ordering-test.sh only, which replaces devicectl, xcodebuild and xcodegen:
#   PIZCO_PERF_DERIVED, PIZCO_PERF_PINNED, PIZCO_PERF_EVIDENCE_ROOT
set -euo pipefail

if [[ $# -ne 2 ]]; then
  echo "usage: DEVELOPMENT_TEAM=… ${BASH_SOURCE[0]##*/} <device udid> <label>" >&2
  exit 2
fi
udid="$1"
label="$2"
: "${DEVELOPMENT_TEAM:?set DEVELOPMENT_TEAM to the signing team; it is never committed}"
team="$DEVELOPMENT_TEAM"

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

# Launches the app with <args…>, waits for it to exit (--console), and writes its console to
# <console file>. A launch devicectl refuses is not an error here: the file the launch should have
# written is what decides.
launch_app() {
  local console="$1"
  shift
  devicectl device process launch --device "$udid" --console --terminate-existing "$app_id" "$@" \
    >"$console" 2>&1 || true
}

new_nonce() { uuidgen | tr '[:upper:]' '[:lower:]'; }

# The gate's probe: a fresh launch that writes Documents/thermal.json and exits, every poll. Prints
# the file only when it carries this launch's nonce; a thermal.json an earlier launch left behind is
# never an answer.
thermal_probe() {
  local nonce
  nonce="$(new_nonce)"
  launch_app "$scratch/probe-console.txt" -pizco.thermalProbe -pizco.perfNonce "$nonce"
  rm -f "$scratch/thermal.json"
  if ! copy_out Documents/thermal.json "$scratch/thermal.json" 2>/dev/null; then
    echo "thermal probe: the launch left no Documents/thermal.json"
    return 0
  fi
  if ! grep -qF "\"nonce\":\"$nonce\"" "$scratch/thermal.json"; then
    echo "thermal probe: Documents/thermal.json is not this launch's (stale)"
    return 0
  fi
  cat "$scratch/thermal.json"
  echo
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

echo "== reading it back out of the container"
if ! copy_out "Documents/$model_file" "$scratch/model-readback"; then
  echo "the model is not in the container at Documents/$model_file after the copy" >&2
  exit 1
fi
read -r container_sha container_bytes <<<"$(sha_and_bytes "$scratch/model-readback")"
rm -f "$scratch/model-readback"
if [[ "$container_sha" != "$model_sha" || "$container_bytes" != "$model_bytes" ]]; then
  echo "the model in the container is $container_bytes bytes, sha256 $container_sha; $pinned" \
    "pins $model_bytes bytes, sha256 $model_sha" >&2
  exit 1
fi
echo "   $container_sha, $container_bytes bytes: matches pinned.properties"

echo "== the app opens the model and checks it (one launch, ungated: it measures nothing)"
nonce="$(new_nonce)"
launch_app "$evidence/launch-verify-model.txt" -pizco.perfVerifyModel "$model_file" \
  -pizco.perfModelBytes "$model_bytes" -pizco.perfModelSha256 "$model_sha" -pizco.perfNonce "$nonce"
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
    if ! perf_gate thermal_probe "$thermal_ok" '"state"|thermal probe:' \
      >"$evidence/gate-$case-$repeat.json"; then
      echo "thermal gate timeout before $case repeat $repeat: the run stops here, with the" \
        "records so far in ${evidence#"$root"/}/records; the case is incomplete" >&2
      exit 1
    fi
    extra=()
    if [[ "$case" == embedded ]]; then
      extra=(-pizco.perfModel "$model_file" -pizco.perfScenario "$scenario_id"
        -pizco.perfPrompt "$scenario_prompt")
    fi
    nonce="$(new_nonce)"
    echo "== $case repeat $repeat (warm-up: $warm)"
    launch_app "$evidence/launch-$case-$repeat.txt" -pizco.perf "$case" -pizco.perfRepeat "$repeat" \
      -pizco.perfWarmUp "$warm" -pizco.perfNonce "$nonce" ${extra[@]+"${extra[@]}"}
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
          "stops here rather than summarise fewer than ten measured records. Is the phone" \
          "unlocked? See launch-$case-$repeat.txt" >&2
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
RUN_MODEL_FILE="$model_file" RUN_MODEL_SHA="$container_sha" RUN_MODEL_BYTES="$model_bytes" \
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
              "verifiedInContainer": True, "verifiedByApp": True},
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
