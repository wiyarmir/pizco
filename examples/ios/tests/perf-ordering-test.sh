#!/usr/bin/env bash
# Ordering check for examples/ios/perf.sh, run without a device.
#
# perf.sh drives an iPhone through a long, sequential session that happens once, with the
# maintainer present, and a mistake in its order shows up only there, after the time is spent: a
# launch before the Perf build is installed, an embedded case over a model nobody verified, a
# measured launch on a hot phone, a probe that read yesterday's thermal.json, a case that quietly
# produced nine records. This replaces `xcrun` (devicectl), `xcodebuild` and `xcodegen` with fakes
# that record their argv and play a cool, paired iPhone whose app writes the files the real Perf
# build writes, runs perf.sh end to end against them, and asserts the order and the counts of what
# perf.sh asked the device to do.
#
# What it does not prove: anything about a real device, devicectl's real output, a real thermal
# state or a real record. The fake app writes synthetic records; perf_summary.py's own test covers
# the arithmetic.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
script="$here/../perf.sh"
root="$(cd "$here/../../.." && pwd)"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

failures=0
fail() {
  echo "FAIL: $*" >&2
  failures=$((failures + 1))
}

model_file="$(sed -n 's/^modelFile=//p' "$root/pizco-model-llama/pinned.properties")"
mkdir -p "$work/models" "$work/bin" "$work/evidence"
echo "not a model" >"$work/models/$model_file"
fake_sha="$(shasum -a 256 "$work/models/$model_file" | awk '{print $1}')"
fake_bytes="$(wc -c <"$work/models/$model_file" | tr -d ' ')"
# The fake model's own pins: perf.sh compares the local file, the container's copy and the app's
# reading against these.
printf 'modelFile=%s\nmodelSha256=%s\nmodelBytes=%s\n' "$model_file" "$fake_sha" "$fake_bytes" \
  >"$work/pinned.properties"
first_scenario="$(find "$root/evaluation/device-scenarios" -name '*.json' ! -name '*.schema.json' |
  sort | head -1)"
first_prompt="$(python3 -c 'import json, sys; print(json.load(open(sys.argv[1]))["prompt"])' \
  "$first_scenario")"

# The fake iPhone. Its app container is $FAKE_WORK/container; every call is appended to
# $FAKE_WORK/device.log as one line. The fake app answers the launch arguments the Perf build
# answers: -pizco.thermalProbe, -pizco.perfVerifyModel and -pizco.perf <case>.
cat >"$work/bin/xcrun" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
echo "xcrun $*" >>"$FAKE_WORK/device.log"
[[ "${1:-}" == devicectl ]] || { echo "fake xcrun: only devicectl is faked: $*" >&2; exit 2; }
shift
container="$FAKE_WORK/container"
app_id=es.wiyarmir.pizco.example
opt() {
  local flag="$1"
  shift
  while (($#)); do
    if [[ "$1" == "$flag" ]]; then echo "$2"; return 0; fi
    shift
  done
}
count() { # increments and prints the counter named $1
  local file="$FAKE_WORK/count-$1" n
  n=$(($(cat "$file" 2>/dev/null || echo 0) + 1))
  echo "$n" >"$file"
  echo "$n"
}
nth() { # the $1-th item of the comma list $2, or $3 past its end
  local list="$2" fallback="$3"
  IFS=, read -r -a items <<<"$list"
  if (($1 <= ${#items[@]})); then echo "${items[$(($1 - 1))]}"; else echo "$fallback"; fi
}
case "$1 ${2:-}" in
  "list devices")
    printf 'Name   Hostname         Identifier   State       Model\n'
    printf 'Phone  phone.local      TESTUDID     connected   iPhone 13 mini (iPhone14,4)\n'
    ;;
  "device info")
    case "$3" in
      details)
        echo '{"result":{"hardwareProperties":{"marketingName":"iPhone 13 mini","productType":"iPhone14,4"},"deviceProperties":{"osVersionNumber":"26.7"}}}'
        ;;
      apps) [[ -f "$FAKE_WORK/installed" ]] && echo "Pizco Example   $app_id   1.0" ;;
      lockState)
        locked=false
        [[ -n "${FAKE_LOCKED:-}" ]] && locked=true
        printf '{"result":{"isLocked":%s,"passcodeRequired":true}}\n' "$locked" \
          >"$(opt --json-output "$@")"
        ;;
    esac
    ;;
  "device install")
    touch "$FAKE_WORK/installed"
    echo "App installed"
    ;;
  "device copy")
    source="$(opt --source "$@")"
    destination="$(opt --destination "$@")"
    if [[ "$3" == to ]]; then
      mkdir -p "$(dirname "$container/$destination")"
      cp "$source" "$container/$destination"
      if [[ -n "${FAKE_CORRUPT_COPY:-}" ]]; then echo corrupted >>"$container/$destination"; fi
    else
      [[ -f "$container/$source" ]] || { echo "ERROR: no item at $source" >&2; exit 1; }
      if [[ -n "${FAKE_COPY_DEST_IS_DIR:-}" ]]; then
        # devicectl reading --destination as a directory to put the item in
        mkdir -p "$destination"
        cp "$container/$source" "$destination/${source##*/}"
      else
        cp "$container/$source" "$destination"
      fi
    fi
    ;;
  "device process")
    [[ -f "$FAKE_WORK/installed" ]] || { echo "ERROR: $app_id is not installed" >&2; exit 1; }
    args=("$@")
    app_args=()
    for ((i = 0; i < ${#args[@]}; i++)); do
      if [[ "${args[$i]}" == "$app_id" ]]; then app_args=("${args[@]:$((i + 1))}"); break; fi
    done
    launch="$(count launch)"
    refuse() {
      echo "ERROR: Unable to launch $app_id because the device was not, or could not be, unlocked." >&2
      exit 1
    }
    pid=$((5000 + launch))
    nonce="$(opt -pizco.perfNonce "${app_args[@]}")"
    mkdir -p "$container/Documents/perf"
    if [[ " ${app_args[*]} " == *" -pizco.thermalProbe "* ]]; then
      probe="$(count probe)"
      if [[ -n "${FAKE_REFUSE_PROBE_FROM:-}" ]] && ((probe >= FAKE_REFUSE_PROBE_FROM)); then refuse; fi
      if [[ "$probe" == "${FAKE_HANG_PROBE_AT:-}" ]]; then exec sleep 30; fi
      if [[ -n "${FAKE_PROBE_SILENT_FROM:-}" ]] && ((probe >= FAKE_PROBE_SILENT_FROM)); then
        exit 0 # the app died before writing: whatever thermal.json holds is an older launch's
      fi
      state="$(nth "$probe" "${FAKE_THERMAL:-}" "${FAKE_THERMAL_REST:-nominal}")"
      printf '{"at":%s000,"nonce":"%s","state":"%s"}' "$(date +%s)" "$nonce" "$state" \
        >"$container/Documents/thermal.json"
    elif [[ " ${app_args[*]} " == *" -pizco.perfVerifyModel "* ]]; then
      if [[ -n "${FAKE_REFUSE_VERIFY:-}" ]]; then refuse; fi
      file="$(opt -pizco.perfVerifyModel "${app_args[@]}")"
      bytes="$(opt -pizco.perfModelBytes "${app_args[@]}")"
      sha="$(opt -pizco.perfModelSha256 "${app_args[@]}")"
      actual_sha="$(shasum -a 256 "$container/Documents/$file" | awk '{print $1}')"
      actual_bytes="$(wc -c <"$container/Documents/$file" | tr -d ' ')"
      ok=false
      if [[ -z "${FAKE_VERIFY_FAILS:-}" && "$actual_sha" == "$sha" && "$actual_bytes" == "$bytes" ]]; then
        ok=true
      fi
      printf '{"bytes":%s,"nonce":"%s","ok":%s,"path":"/private/var/mobile/Containers/Data/Application/X/Documents/%s","sha256":"%s"}' \
        "$actual_bytes" "$nonce" "$ok" "$file" "$actual_sha" >"$container/Documents/perf/verify-model.json"
    elif [[ " ${app_args[*]} " == *" -pizco.perf "* ]]; then
      case_name="$(opt -pizco.perf "${app_args[@]}")"
      repeat="$(opt -pizco.perfRepeat "${app_args[@]}")"
      warm="$(opt -pizco.perfWarmUp "${app_args[@]}")"
      measured="$(count measured)"
      if [[ "$measured" == "${FAKE_HANG_AT_MEASURED:-}" ]]; then exec sleep 30; fi
      warm_json=false
      [[ "$warm" == 1 ]] && warm_json=true
      if [[ "$case_name" == embedded && -n "${FAKE_EMBEDDED_FAILS:-}" ]]; then
        printf '{"case":"embedded","error":"the generation did not complete: failed: llama_native_error","nonce":"%s","repeat":%s}' \
          "$nonce" "$repeat" >"$container/Documents/perf/$case_name-$repeat.error.json"
        exit 0
      fi
      if [[ "$measured" == "${FAKE_NO_RECORD_AT_MEASURED:-}" ]]; then exit 0; fi
      if [[ "$measured" == "${FAKE_STALE_RECORD_AT_MEASURED:-}" ]]; then nonce="an-earlier-launch"; fi
      cat >"$container/Documents/perf/$case_name-$repeat.json" <<JSON
{"build":"Perf (Release)","case":"$case_name","device":"iPhone14,4","labels":{"nonce":"$nonce"},"metrics":{"endToEndMs":$measured},"os":"iOS 26.7","pid":$pid,"platform":"ios","repeat":$repeat,"thermalAtEnd":"nominal","thermalAtStart":"nominal","warmUp":$warm_json}
JSON
    fi
    ;;
  *) echo "fake devicectl: unexpected $*" >&2; exit 2 ;;
esac
EOF
chmod +x "$work/bin/xcrun"

# The fake build writes the Perf app bundle where perf.sh looks for it; its binary carries the
# Perf build's launch-argument string unless FAKE_NOT_PERF is set.
cat >"$work/bin/xcodebuild" <<'EOF'
#!/usr/bin/env bash
echo "xcodebuild $*" >>"$FAKE_WORK/device.log"
if [[ "${1:-}" == -version ]]; then printf 'Xcode 26.0\nBuild version 26A000\n'; exit 0; fi
derived=""
args=("$@")
for ((i = 0; i < ${#args[@]}; i++)); do
  [[ "${args[$i]}" == -derivedDataPath ]] && derived="${args[$((i + 1))]}"
done
bundle="$derived/Build/Products/Perf-iphoneos/PizcoExampleDevice.app"
mkdir -p "$bundle"
if [[ -n "${FAKE_NOT_PERF:-}" ]]; then
  echo "a release binary" >"$bundle/PizcoExampleDevice"
else
  echo "binary -pizco.thermalProbe binary" >"$bundle/PizcoExampleDevice"
fi
EOF
chmod +x "$work/bin/xcodebuild"
printf '#!/usr/bin/env bash\necho "xcodegen $*" >>"$FAKE_WORK/device.log"\n' >"$work/bin/xcodegen"
chmod +x "$work/bin/xcodegen"

# Runs perf.sh against the fakes with a fresh fake iPhone; $1 names the run, the rest are extra
# environment assignments. Prints perf.sh's exit status.
run_perf() {
  local name="$1"
  shift
  rm -rf "$work/container" "$work"/count-* "$work/installed" "$work/derived"
  : >"$work/device.log"
  local status=0
  env PATH="$work/bin:$PATH" FAKE_WORK="$work" DEVELOPMENT_TEAM=TESTTEAM \
    PIZCO_MODEL_DIR="$work/models" PIZCO_PERF_PINNED="$work/pinned.properties" \
    PIZCO_PERF_DERIVED="$work/derived" PIZCO_PERF_EVIDENCE_ROOT="$work/evidence" \
    PIZCO_PERF_COOLDOWN_SECONDS=0 PIZCO_PERF_POLL_SECONDS=0 PIZCO_PERF_TIMEOUT_SECONDS=5 \
    "$@" "$script" TESTUDID "$name" >"$work/$name.out" 2>&1 || status=$?
  echo "$status"
}

log="$work/device.log"

first_line() {
  local line
  line="$(grep -n -m 1 -E -- "$1" "$log" | cut -d: -f1 || true)"
  echo "${line:-0}"
}

require_before() {
  local a b
  a="$(first_line "$1")"
  b="$(first_line "$2")"
  if ((a == 0)); then
    fail "no call matching '$1'"
  elif ((b == 0)); then
    fail "no call matching '$2'"
  elif ((a >= b)); then
    fail "'$1' (line $a) must come before '$2' (line $b)"
  fi
}

measured_launches() { grep -c -- 'process launch .* -pizco\.perf [A-Za-z]' "$log" || true; }
probe_launches() { grep -c -- 'process launch .* -pizco\.thermalProbe' "$log" || true; }
measured='process launch .* -pizco\.perf [A-Za-z]'
probe='process launch .* -pizco\.thermalProbe'

# ---------------------------------------------------------------------------------------------
# 1. A complete run. The first gate's probes answer serious, serious, nominal; every later probe
#    answers nominal.
# ---------------------------------------------------------------------------------------------
status="$(run_perf ordering FAKE_THERMAL=serious,serious,nominal)"
if [[ "$status" != 0 ]]; then
  fail "perf.sh exited $status on a cool fake iPhone; output was:"
  cat "$work/ordering.out" >&2
fi
evidence="$(find "$work/evidence" -maxdepth 1 -type d -name '*-iphone-13-mini-perf-ordering' | head -1)"
[[ -n "$evidence" ]] || fail "no evidence directory named <date>-iphone-13-mini-perf-ordering"

# The Perf build, built and installed before the app is launched at all.
grep -E -- 'xcodebuild .*-scheme PizcoExamplePerf' "$log" | grep -q -- '-configuration Perf' ||
  fail "perf.sh did not build the PizcoExamplePerf scheme in the Perf configuration"
grep -E -- 'xcodebuild .*-scheme PizcoExamplePerf' "$log" | grep -q -- 'DEVELOPMENT_TEAM=TESTTEAM' ||
  fail "perf.sh did not pass DEVELOPMENT_TEAM to xcodebuild"
require_before 'xcodebuild .*-scheme PizcoExamplePerf' 'device install app'
require_before 'device install app .*PizcoExampleDevice\.app' 'process launch'
require_before 'device info apps' 'process launch'

# Auto-Lock: Never is printed at the start, and the lock state is read before anything is built.
grep -q 'Auto-Lock: Never' "$work/ordering.out" || fail "perf.sh did not print the Auto-Lock requirement"
require_before 'device info lockState --device TESTUDID' 'xcodebuild .*-scheme PizcoExamplePerf'

# The model: copied into the container, then opened and checked by the app itself in one ungated
# launch (the container checksum, R-505), then the first gated case. It is never copied back out.
require_before 'device install app' "device copy to .*Documents/$model_file"
require_before "device copy to .*Documents/$model_file" 'process launch .* -pizco\.perfVerifyModel'
require_before 'process launch .* -pizco\.perfVerifyModel' "$probe"
require_before 'process launch .* -pizco\.perfVerifyModel' "$measured"
require_before 'process launch .* -pizco\.perfVerifyModel' 'process launch .* -pizco\.perf embedded'
if grep -q -- "device copy from .*--source Documents/$model_file" "$log"; then
  fail "perf.sh copied the model back out of the container"
fi
if ! grep -E 'process launch .* -pizco\.perfVerifyModel' "$log" |
  grep -F -- "-pizco.perfVerifyModel $model_file" | grep -F -- "-pizco.perfModelSha256 $fake_sha" |
  grep -qF -- "-pizco.perfModelBytes $fake_bytes"; then
  fail "the app check was not given the model, its pinned SHA-256 and its size: $(grep -m1 'perfVerifyModel' "$log")"
fi
n="$(grep -c -- '-pizco\.perfVerifyModel' "$log" || true)"
[[ "$n" == 1 ]] || fail "expected one app-side model check, got $n"

# A fresh probe launch precedes every measured launch: between any two (and before the first)
# there is at least one -pizco.thermalProbe launch, and the first measured launch comes only after
# the third probe, the first that answered nominal.
last_probe=0
while IFS=: read -r line text; do
  if [[ "$text" == *"-pizco.thermalProbe"* ]]; then
    last_probe="$line"
  else
    ((last_probe > 0)) || fail "the measured launch at line $line has no thermal probe launch before it"
    last_probe=0
  fi
done < <(grep -n -E -- "$probe|$measured" "$log")
first_measured="$(first_line "$measured")"
before_first=0
if ((first_measured > 0)); then
  before_first="$(head -n "$first_measured" "$log" | grep -c -- '-pizco\.thermalProbe' || true)"
fi
[[ "$before_first" == 3 ]] ||
  fail "the first measured launch came after $before_first probes; the first two answered serious"
# Each probe is read back from the container right after its own launch.
probes="$(probe_launches)"
reads="$(grep -c -- 'device copy from .*--source Documents/thermal\.json' "$log" || true)"
[[ "$probes" == "$reads" ]] || fail "$probes probe launches but $reads thermal.json reads"

# Each case: one warm-up and ten measured launches, repeats 0 to 10, every one with
# --terminate-existing and its own gate record.
for case in bridgedTurn bridgedToolCall bridgedCheckpoint embedded; do
  lines="$(grep -E -- "process launch .* -pizco\.perf $case " "$log" || true)"
  warm="$(grep -c -- '-pizco.perfWarmUp 1' <<<"$lines" || true)"
  cold="$(grep -c -- '-pizco.perfWarmUp 0' <<<"$lines" || true)"
  [[ "$warm" == 1 ]] || fail "$case: $warm warm-up launches, expected 1"
  [[ "$cold" == 10 ]] || fail "$case: $cold measured launches, expected 10"
  terminating="$(grep -c -- '--terminate-existing' <<<"$lines" || true)"
  [[ "$terminating" == 11 ]] || fail "$case: $terminating of 11 launches carry --terminate-existing"
  repeats="$({ grep -oE -- '-pizco\.perfRepeat [0-9]+' <<<"$lines" || true; } | awk '{print $2}' |
    sort -n | tr '\n' ' ')"
  [[ "$repeats" == "0 1 2 3 4 5 6 7 8 9 10 " ]] || fail "$case: repeats were '$repeats'"
  if [[ -n "$evidence" ]]; then
    gates="$(find "$evidence" -name "gate-$case-*.json" | wc -l | tr -d ' ')"
    [[ "$gates" == 11 ]] || fail "$case: $gates gate records saved, expected 11"
  fi
done
if ! grep -E -- 'process launch .* -pizco\.perf embedded ' "$log" | grep -F -- "-pizco.perfModel $model_file" |
  grep -qF -- "-pizco.perfPrompt $first_prompt"; then
  fail "the embedded launches do not name the model and the first scenario's prompt"
fi
total="$(measured_launches)"
[[ "$total" == 44 ]] || fail "expected 44 measured launches, got $total"

if [[ -n "$evidence" ]]; then
  for gate in "$evidence"/gate-*.json; do
    python3 -c 'import json, sys; json.load(open(sys.argv[1]))' "$gate" 2>/dev/null ||
      fail "$(basename "$gate") is not valid JSON"
  done
  python3 - "$evidence/gate-bridgedTurn-0.json" <<'PY' || fail "gate-bridgedTurn-0.json does not record serious, serious, nominal"
import json, sys
gate = json.load(open(sys.argv[1]))
assert gate["timeout"] is False
assert [p["ok"] for p in gate["probes"]] == [False, False, True], gate
assert '"state":"nominal"' in gate["thermalAtGate"], gate
PY
  records="$(find "$evidence/records" -name '*.json' 2>/dev/null | wc -l | tr -d ' ')"
  [[ "$records" == 44 ]] || fail "expected 44 copied records, got $records"
  [[ -f "$evidence/summary.json" ]] || fail "no summary.json in the evidence directory"
  python3 - "$evidence/run.json" "$model_file" "$fake_sha" <<'PY' || fail "run.json does not record the model check and the gate"
import json, sys
run = json.load(open(sys.argv[1]))
assert run["platform"] == "ios" and run["build"] == "Perf (Release)", run
assert run["device"]["udid"] == "TESTUDID" and run["device"]["name"] == "iPhone 13 mini", run
model = run["model"]
assert model["file"] == sys.argv[2] and model["sha256"] == sys.argv[3], model
assert model["verifiedByApp"] is True, model
assert run["gate"]["ok"] == '"state":"(nominal|fair)"', run["gate"]
PY
  [[ -f "$evidence/verify-model.json" ]] || fail "the app's model check was not kept in the record"
fi

# Every device call names this UDID.
while IFS= read -r line; do
  fail "a device call does not name the UDID: $line"
done < <(grep '^xcrun devicectl device ' "$log" | grep -v -- '--device TESTUDID' || true)

# ---------------------------------------------------------------------------------------------
# 2. A probe that stays serious past the timeout stops the run: exit 1, no further measured launch,
#    and the gate record says timeout in valid JSON.
# ---------------------------------------------------------------------------------------------
status="$(run_perf hot FAKE_THERMAL=nominal,nominal,nominal FAKE_THERMAL_REST=serious \
  PIZCO_PERF_TIMEOUT_SECONDS=1)"
[[ "$status" == 1 ]] || fail "perf.sh exited $status although the probe stayed serious past the timeout"
n="$(measured_launches)"
[[ "$n" == 3 ]] || fail "perf.sh made $n measured launches; only the first three gates passed"
grep -q 'thermal gate timeout' "$work/hot.out" || fail "the timeout is not reported: $(tail -3 "$work/hot.out")"
hot="$(find "$work/evidence" -maxdepth 1 -type d -name '*-perf-hot' | head -1)"
if [[ -n "$hot" ]]; then
  python3 -c 'import json, sys; g = json.load(open(sys.argv[1])); assert g["timeout"] is True and g["thermalAtGate"] is None' \
    "$hot/gate-bridgedTurn-3.json" 2>/dev/null || fail "gate-bridgedTurn-3.json does not record the timeout as valid JSON"
  [[ ! -f "$hot/summary.json" ]] || fail "a run stopped by the gate wrote summary.json"
else
  fail "the timed-out run left no evidence directory"
fi

# ---------------------------------------------------------------------------------------------
# 3. A probe launch that writes nothing must not pass on the thermal.json an earlier launch left.
# ---------------------------------------------------------------------------------------------
status="$(run_perf silent FAKE_PROBE_SILENT_FROM=2 PIZCO_PERF_TIMEOUT_SECONDS=1)"
[[ "$status" == 1 ]] || fail "perf.sh exited $status although every probe after the first wrote nothing"
n="$(measured_launches)"
[[ "$n" == 1 ]] || fail "perf.sh made $n measured launches on a stale thermal.json; expected 1"

# ---------------------------------------------------------------------------------------------
# 4. A launch that leaves no record, or a record another launch wrote, fails the script.
# ---------------------------------------------------------------------------------------------
status="$(run_perf norecord FAKE_NO_RECORD_AT_MEASURED=5)"
[[ "$status" == 1 ]] || fail "perf.sh exited $status although measured launch 5 wrote no record"
grep -q 'left no record' "$work/norecord.out" || fail "the failure does not say a record is missing:
$(tail -3 "$work/norecord.out")"
n="$(measured_launches)"
[[ "$n" == 5 ]] || fail "perf.sh went on to $n measured launches after the missing record"

status="$(run_perf stale FAKE_STALE_RECORD_AT_MEASURED=2)"
[[ "$status" == 1 ]] || fail "perf.sh exited $status on a record that is not this launch's"
grep -q 'not this launch' "$work/stale.out" || fail "the stale record is not named: $(tail -3 "$work/stale.out")"
n="$(measured_launches)"
[[ "$n" == 2 ]] || fail "perf.sh went on to $n measured launches after the stale record"

# ---------------------------------------------------------------------------------------------
# 5. An embedded launch whose generation did not complete fails the run; its error is kept.
# ---------------------------------------------------------------------------------------------
status="$(run_perf failedgen FAKE_EMBEDDED_FAILS=1)"
[[ "$status" == 1 ]] || fail "perf.sh exited $status although the embedded generation failed"
grep -q 'did not complete' "$work/failedgen.out" ||
  fail "the app's error is not reported: $(tail -3 "$work/failedgen.out")"
n="$(measured_launches)"
[[ "$n" == 34 ]] || fail "expected 33 bridged launches and the failing embedded one, got $n"
failedgen="$(find "$work/evidence" -maxdepth 1 -type d -name '*-perf-failedgen' | head -1)"
[[ -n "$failedgen" && -f "$failedgen/failed/embedded-0.error.json" ]] ||
  fail "the failing launch's error file was not copied into failed/"
[[ -z "$failedgen" || ! -f "$failedgen/records/embedded-0.json" ]] ||
  fail "a failed generation produced a record"

# ---------------------------------------------------------------------------------------------
# 6. A model the app cannot verify, or a container copy that does not match, stops the run at
#    setup, before any probe or measured launch.
# ---------------------------------------------------------------------------------------------
status="$(run_perf unreadable FAKE_VERIFY_FAILS=1)"
[[ "$status" == 1 ]] || fail "perf.sh exited $status although the app could not verify the model"
grep -q 'the app could not verify' "$work/unreadable.out" ||
  fail "the failure does not say the app could not verify the model: $(tail -3 "$work/unreadable.out")"
[[ "$(probe_launches)" == 0 && "$(measured_launches)" == 0 ]] ||
  fail "a probe or measured launch ran after the app failed to verify the model"

status="$(run_perf corrupt FAKE_CORRUPT_COPY=1)"
[[ "$status" == 1 ]] || fail "perf.sh exited $status although the container copy does not match"
grep -q 'the app could not verify' "$work/corrupt.out" ||
  fail "the failure does not name the app's check: $(tail -3 "$work/corrupt.out")"
[[ "$(probe_launches)" == 0 && "$(measured_launches)" == 0 ]] ||
  fail "a probe or measured launch ran although the container copy does not match"

status="$(run_perf verifyrefused FAKE_REFUSE_VERIFY=1)"
[[ "$status" == 1 ]] || fail "perf.sh exited $status although devicectl refused the model check launch"
grep -q 'locked' "$work/verifyrefused.out" ||
  fail "the model-check failure does not mention the lock state: $(tail -3 "$work/verifyrefused.out")"
grep -q 'could not be, unlocked' "$work/verifyrefused.out" ||
  fail "devicectl's own error is not shown: $(tail -3 "$work/verifyrefused.out")"

# ---------------------------------------------------------------------------------------------
# 6b. A locked phone, a refused or hung probe launch, and a hung measured launch each stop the run
#     at once, naming the cause, rather than waiting out the thermal timeout or for ever.
# ---------------------------------------------------------------------------------------------
status="$(run_perf locked FAKE_LOCKED=1)"
[[ "$status" == 1 ]] || fail "perf.sh exited $status on a locked phone"
grep -q 'locked' "$work/locked.out" || fail "the refusal does not say the phone is locked"
grep -q '^xcodebuild .*-scheme' "$log" && fail "perf.sh built although the phone is locked"

started=$SECONDS
status="$(run_perf proberefused FAKE_REFUSE_PROBE_FROM=2 PIZCO_PERF_TIMEOUT_SECONDS=600)"
[[ "$status" == 1 ]] || fail "perf.sh exited $status although devicectl refused a probe launch"
((SECONDS - started < 60)) || fail "a refused probe waited $((SECONDS - started)) s, as if for the gate timeout"
n="$(measured_launches)"
[[ "$n" == 1 ]] || fail "perf.sh made $n measured launches; the second gate's probe was refused"
grep -q 'locked' "$work/proberefused.out" ||
  fail "the refused probe is not attributed to a locked phone: $(tail -3 "$work/proberefused.out")"
refused="$(find "$work/evidence" -maxdepth 1 -type d -name '*-perf-proberefused' | head -1)"
if [[ -n "$refused" ]]; then
  python3 - "$refused/gate-bridgedTurn-1.json" <<'PY' || fail "gate-bridgedTurn-1.json does not record the abort with devicectl's error"
import json, sys
gate = json.load(open(sys.argv[1]))
assert gate["aborted"] is True and gate["timeout"] is False, gate
assert "could not be, unlocked" in gate["abortReason"], gate
PY
else
  fail "the refused-probe run left no evidence directory"
fi

started=$SECONDS
status="$(run_perf probehang FAKE_HANG_PROBE_AT=2 PIZCO_PERF_HOST_LIMIT_SECONDS=2 \
  PIZCO_PERF_TIMEOUT_SECONDS=600)"
[[ "$status" == 1 ]] || fail "perf.sh exited $status although a probe launch hung"
((SECONDS - started < 30)) || fail "a hung probe held perf.sh for $((SECONDS - started)) s"
n="$(measured_launches)"
[[ "$n" == 1 ]] || fail "perf.sh made $n measured launches after the second probe hung"
grep -q 'did not end within' "$work/probehang.out" ||
  fail "the hung probe is not reported: $(tail -3 "$work/probehang.out")"

started=$SECONDS
status="$(run_perf hang FAKE_HANG_AT_MEASURED=3 PIZCO_PERF_HOST_LIMIT_SECONDS=2)"
[[ "$status" == 1 ]] || fail "perf.sh exited $status although measured launch 3 hung"
((SECONDS - started < 30)) || fail "a hung launch held perf.sh for $((SECONDS - started)) s"
n="$(measured_launches)"
[[ "$n" == 3 ]] || fail "perf.sh went on to $n measured launches after launch 3 hung"
grep -q 'did not end within' "$work/hang.out" ||
  fail "the hung launch is not reported: $(tail -3 "$work/hang.out")"

# ---------------------------------------------------------------------------------------------
# 6c. devicectl reading --destination as a directory: every copy still lands where perf.sh reads.
# ---------------------------------------------------------------------------------------------
status="$(run_perf destdir FAKE_COPY_DEST_IS_DIR=1)"
[[ "$status" == 0 ]] || fail "perf.sh exited $status when devicectl copies into a directory:
$(tail -5 "$work/destdir.out")"
destdir="$(find "$work/evidence" -maxdepth 1 -type d -name '*-perf-destdir' | head -1)"
records="$(find "${destdir:-/nonexistent}/records" -name '*.json' 2>/dev/null | wc -l | tr -d ' ')"
[[ "$records" == 44 ]] || fail "with a directory destination: $records records, expected 44"

# ---------------------------------------------------------------------------------------------
# 7. Refusals before anything is built or installed: an occupied evidence directory; and before
#    the install, a bundle that is not the Perf build.
# ---------------------------------------------------------------------------------------------
occupied="$work/evidence/$(date +%Y-%m-%d)-iphone-13-mini-perf-occupied"
mkdir -p "$occupied"
echo '{}' >"$occupied/already-here.json"
status="$(run_perf occupied)"
[[ "$status" == 1 ]] || fail "perf.sh wrote into an evidence directory that already holds files"
grep -q 'already holds files' "$work/occupied.out" || fail "the refusal does not say why"
grep -q '^xcodebuild ' "$log" && fail "the refusal came after the build"

status="$(run_perf notperf FAKE_NOT_PERF=1)"
[[ "$status" == 1 ]] || fail "perf.sh installed a bundle that is not the Perf build"
grep -q 'not the Perf build' "$work/notperf.out" || fail "the refusal does not say why: $(tail -2 "$work/notperf.out")"
grep -q 'device install app' "$log" && fail "the non-Perf bundle was installed"

if ((failures > 0)); then
  echo "perf.sh ordering: $failures check(s) failed" >&2
  exit 1
fi
echo "== perf.sh ordering: lock check, build and install, app-side model check, then a fresh probe" \
  "launch before every measured launch; 11 launches per case; a timeout, a stale, refused or hung" \
  "probe, a hung launch, a missing or stale record and a failed generation each stop the run"
