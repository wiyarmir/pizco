#!/usr/bin/env bash
# Ordering check for examples/android/perf.sh, run without a device.
#
# perf.sh drives a phone through a long, sequential session, and a mistake in its order shows up
# only on the phone, after the time is spent: an instrumentation run before the APKs are installed, an
# embedded case over a model nobody verified, a measured invocation started on a hot device, a case
# that quietly produced nine records instead of ten. This replaces adb with a fake that records its
# argv and answers like a cool, authorised, non-debuggable device, replaces Gradle with a fake that
# writes placeholder APKs and R8 outputs, runs perf.sh end to end against them, and asserts the order
# and the counts of what perf.sh asked the device to do.
#
# What it does not prove: anything about a real device, a real thermal service or a real record.
# The fake instrument writes a synthetic record; perf_summary.py's own test covers the arithmetic.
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
model_sha="$(sed -n 's/^modelSha256=//p' "$root/pizco-model-llama/pinned.properties")"
mkdir -p "$work/models" "$work/bin"
echo "not a model" >"$work/models/$model_file"

# The fake device's /sdcard lives under $work/sdcard; every adb call is appended to $work/adb.log
# as one line.
cat >"$work/bin/adb" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
echo "adb $*" >>"$FAKE_WORK/adb.log"
on_device() { echo "$FAKE_WORK/sdcard${1#/sdcard}"; }
if [[ "$1" == devices ]]; then
  printf 'List of devices attached\nTESTSERIAL\tdevice\n'
  exit 0
fi
[[ "$1" == -s ]] || { echo "fake adb: no -s in: $*" >&2; exit 2; }
shift 2
case "$1" in
  install) echo Success ;;
  push) mkdir -p "$(dirname "$(on_device "$3")")"; cp "$2" "$(on_device "$3")" ;;
  pull) mkdir -p "$3"; cp -R "$(on_device "${2%/.}")/." "$3/" ;;
  shell)
    shift
    case "$1" in
      getprop)
        case "$2" in
          ro.product.model) echo "Pixel 11 Pro" ;;
          ro.build.version.release) echo 17 ;;
          ro.build.version.sdk) echo 37 ;;
          ro.product.cpu.abi) echo arm64-v8a ;;
          ro.kernel.qemu | ro.boot.qemu) echo "${FAKE_QEMU:-}" ;;
          *) echo "" ;;
        esac
        ;;
      pm) echo "package:/data/app/$3/base.apk" ;;
      dumpsys)
        case "$2" in
          thermalservice) printf 'IsStatusOverride: false\r\nThermal Status: 0\r\n' ;;
          package) echo "    pkgFlags=[ HAS_CODE ALLOW_CLEAR_USER_DATA ]" ;;
        esac
        ;;
      mkdir) mkdir -p "$(on_device "${@: -1}")" ;;
      rm) rm -rf "$(on_device "${@: -1}")" ;;
      ls) ls "$(on_device "$2")" 2>/dev/null || true ;;
      sha256sum) echo "$FAKE_MODEL_SHA  $2" ;;
      chmod) chmod "$2" "$(on_device "$3")" ;;
      am)
        n=$(($(cat "$FAKE_WORK/instruments" 2>/dev/null || echo 0) + 1))
        echo "$n" >"$FAKE_WORK/instruments"
        class="" repeat="" warm=""
        args=("$@")
        for ((i = 0; i < ${#args[@]}; i++)); do
          if [[ "${args[$i]}" == -e ]]; then
            case "${args[$((i + 1))]}" in
              class) class="${args[$((i + 2))]}" ;;
              pizcoPerfRepeat) repeat="${args[$((i + 2))]}" ;;
              pizcoPerfWarmUp) warm="${args[$((i + 2))]}" ;;
            esac
          fi
        done
        case_name="${class##*.}"
        case_name="${case_name/\#/.}"
        if [[ -n "$repeat" && "$n" != "${FAKE_NO_RECORD_AT:-}" ]]; then
          dir="$FAKE_WORK/sdcard/Android/media/es.wiyarmir.pizco.example/perf"
          mkdir -p "$dir"
          warm_json=false
          [[ "$warm" == 1 ]] && warm_json=true
          cat >"$dir/$case_name-$repeat.json" <<JSON
{"case":"$case_name","platform":"android","device":"Pixel 11 Pro","os":"Android 17 (API 37)","build":"benchmark","repeat":$repeat,"warmUp":$warm_json,"pid":$((4000 + n)),"thermalAtStart":"0","thermalAtEnd":"0","metrics":{"endToEndMs":$n},"labels":{}}
JSON
        fi
        if [[ "$case_name" == EmbeddedPerf.verifyModel && -n "${FAKE_VERIFY_FAILS:-}" ]]; then
          printf 'There was 1 failure:\n1) verifyModel\njava.lang.IllegalStateException: unreadable\n\nFAILURES!!!\n'
          exit 0
        fi
        printf 'es.wiyarmir.pizco.example.perf.%s:\n\nTime: 0.1\n\nOK (1 test)\n' "$case_name"
        ;;
      *) ;;
    esac
    ;;
esac
EOF
chmod +x "$work/bin/adb"

# The fake Gradle writes the two APKs and the R8 outputs where perf.sh looks for them.
cat >"$work/bin/gradlew" <<'EOF'
#!/usr/bin/env bash
echo "gradlew $*" >>"$FAKE_WORK/adb.log"
out="$FAKE_WORK/outputs"
mkdir -p "$out/app/build/outputs/apk/benchmark" "$out/perf/build/outputs/apk/benchmark" \
  "$out/app/build/outputs/r8-benchmark"
echo apk >"$out/app/build/outputs/apk/benchmark/app-benchmark.apk"
echo apk >"$out/perf/build/outputs/apk/benchmark/perf-benchmark.apk"
echo seeds >"$out/app/build/outputs/r8-benchmark/seeds.txt"
echo configuration >"$out/app/build/outputs/r8-benchmark/configuration.txt"
EOF
chmod +x "$work/bin/gradlew"

# Runs perf.sh against the fakes with a fresh fake device; $1 names the run, the rest are extra
# environment assignments.
run_perf() {
  local name="$1"
  shift
  rm -rf "$work/sdcard" "$work/instruments" "$work/adb.log" "$work/outputs"
  local status=0
  env PATH="$work/bin:$PATH" FAKE_WORK="$work" FAKE_MODEL_SHA="$model_sha" \
    PIZCO_MODEL_DIR="$work/models" PIZCO_PERF_GRADLEW="$work/bin/gradlew" \
    PIZCO_PERF_OUTPUTS="$work/outputs" PIZCO_PERF_EVIDENCE_ROOT="$work/evidence" \
    PIZCO_PERF_COOLDOWN_SECONDS=0 PIZCO_PERF_POLL_SECONDS=0 PIZCO_PERF_TIMEOUT_SECONDS=5 \
    "$@" "$script" TESTSERIAL "$name" >"$work/$name.out" 2>&1 || status=$?
  echo "$status"
}

log="$work/adb.log"

first_line() {
  local line
  line="$(grep -n -m 1 -E -- "$1" "$log" | cut -d: -f1 || true)"
  echo "${line:-0}"
}

require_before() {
  local a b
  a="$(first_line "$1")"
  b="$(first_line "$2")"
  if (( a == 0 )); then
    fail "no call matching '$1'"
  elif (( b == 0 )); then
    fail "no call matching '$2'"
  elif (( a >= b )); then
    fail "'$1' (line $a) must come before '$2' (line $b)"
  fi
}

# ---------------------------------------------------------------------------------------------
# 1. A complete run.
# ---------------------------------------------------------------------------------------------
status="$(run_perf ordering)"
if [[ "$status" != 0 ]]; then
  fail "perf.sh exited $status on a cool fake device; output was:"
  cat "$work/ordering.out" >&2
fi

evidence="$(find "$work/evidence" -maxdepth 1 -type d -name '*-pixel-11-pro-perf-ordering' | head -1)"
[[ -n "$evidence" ]] || fail "no evidence directory named <date>-pixel-11-pro-perf-ordering"

require_before 'install .*app-benchmark\.apk' 'am instrument'
require_before 'install .*perf-benchmark\.apk' 'am instrument'
require_before 'gradlew .*:app:assembleBenchmark' 'install '
require_before 'pm path es\.wiyarmir\.pizco\.example$' 'am instrument'

# The model goes to the benchmark app's external files directory (pre-flight F-12) and its checksum
# is read there, before the first embedded invocation.
model_path="/sdcard/Android/data/es.wiyarmir.pizco.example/files/models/$model_file"
# The app creates that directory itself (a directory the shell creates there is the shell's, and the
# app cannot read the model through it; R-497), so the shell never makes it.
require_before 'am instrument .*EmbeddedPerf#prepareModelDirectory' "push .* $model_path"
if grep -qE "shell mkdir .*/files/models" "$log"; then
  fail "perf.sh created the model directory from the shell: $(grep -m1 -E 'shell mkdir .*/files/models' "$log")"
fi
# The shell owns the pushed file, so the shell makes it readable to the app (adb push keeps the host
# file's mode), then the checksum is read, then the app itself opens the model and checks its size
# and SHA-256 against pinned.properties (verifyModel), all before the first measuring invocation:
# a model the app cannot read fails at setup, not half an hour in.
require_before "push .* $model_path" "shell chmod 0644 $model_path"
require_before "shell chmod 0644 $model_path" "sha256sum $model_path"
require_before "sha256sum $model_path" 'am instrument .*EmbeddedPerf#verifyModel'
require_before 'am instrument .*EmbeddedPerf#verifyModel' 'am instrument .*pizcoPerfRepeat'
if ! grep -E 'am instrument .*EmbeddedPerf#verifyModel' "$log" |
  grep -F -- "-e pizcoPerfModel $model_path" | grep -F -- "-e pizcoPerfModelSha256 $model_sha" |
  grep -qE -- '-e pizcoPerfModelBytes [0-9]+'; then
  fail "verifyModel was not given the model path, the pinned SHA-256 and the size: $(grep -m1 'verifyModel' "$log")"
fi
require_before "sha256sum $model_path" 'am instrument .*EmbeddedPerf#subset'
if [[ -n "$evidence" ]] && ! grep -rqF "$model_path" "$evidence"/*.json "$evidence"/*.txt 2>/dev/null; then
  fail "the record does not name the model path $model_path"
fi

# Not debuggable, so never run-as.
if grep -q 'run-as' "$log"; then
  fail "perf.sh used run-as, which a non-debuggable build refuses: $(grep -m1 'run-as' "$log")"
fi

# A fresh thermal probe precedes every am instrument, the two setup steps included: between any two
# (and before the first) there is at least one dumpsys thermalservice.
last_probe=0
while IFS=: read -r line text; do
  if [[ "$text" == *"dumpsys thermalservice"* ]]; then
    last_probe="$line"
  elif [[ "$text" == *"am instrument"* ]]; then
    (( last_probe > 0 )) || fail "am instrument at line $line has no thermal probe before it"
    last_probe=0
  fi
done < <(grep -n -E 'dumpsys thermalservice|am instrument' "$log")

# Each case: exactly one warm-up and ten measured invocations, each its own am instrument.
for case in 'RuntimeOverheadPerf#turn' 'RuntimeOverheadPerf#toolCall' \
  'RuntimeOverheadPerf#checkpoint' 'EmbeddedPerf#subset'; do
  warm="$(grep 'am instrument' "$log" | grep -F -- "$case " | grep -c -- '-e pizcoPerfWarmUp 1' || true)"
  measured="$(grep 'am instrument' "$log" | grep -F -- "$case " | grep -c -- '-e pizcoPerfWarmUp 0' || true)"
  [[ "$warm" == 1 ]] || fail "$case: $warm warm-up invocations, expected 1"
  [[ "$measured" == 10 ]] || fail "$case: $measured measured invocations, expected 10"
  repeats="$(grep 'am instrument' "$log" | grep -F -- "$case " | grep -oE -- '-e pizcoPerfRepeat [0-9]+' |
    awk '{print $3}' | sort -n | tr '\n' ' ')"
  [[ "$repeats" == "0 1 2 3 4 5 6 7 8 9 10 " ]] || fail "$case: repeats were '$repeats'"
  case_dot="${case/\#/.}"
  if [[ -n "$evidence" ]]; then
    gates="$(find "$evidence" -name "gate-$case_dot-*.json" | wc -l | tr -d ' ')"
    [[ "$gates" == 11 ]] || fail "$case: $gates gate records saved, expected 11"
  fi
done
total="$(grep 'am instrument' "$log" | grep -c -- '-e pizcoPerfRepeat' || true)"
[[ "$total" == 44 ]] || fail "expected 44 measuring am instrument invocations, got $total"
for setup in prepareModelDirectory verifyModel; do
  n="$(grep -c "am instrument .*EmbeddedPerf#$setup" "$log" || true)"
  [[ "$n" == 1 ]] || fail "expected 1 $setup invocation, got $n"
  if [[ -n "$evidence" ]]; then
    gate="$evidence/gate-setup-$setup.json"
    python3 -c 'import json, sys; json.load(open(sys.argv[1]))' "$gate" 2>/dev/null ||
      fail "no valid JSON gate record $gate for the $setup step"
  fi
done
if [[ -n "$evidence" ]] && [[ -e "$evidence/NOT-EVIDENCE.txt" || "$evidence" == *rehearsal* ]]; then
  fail "a physical-device run was marked as a rehearsal: $evidence"
fi

# Every device call names this serial.
while IFS= read -r line; do
  fail "a device call does not name the serial: $line"
done < <(grep '^adb ' "$log" | grep -v '^adb devices' | grep -v -- '^adb -s TESTSERIAL ' || true)

if [[ -n "$evidence" ]]; then
  [[ -f "$evidence/summary.json" ]] || fail "no summary.json in the evidence directory"
  records="$(find "$evidence/records" -name '*.json' 2>/dev/null | wc -l | tr -d ' ')"
  [[ "$records" == 44 ]] || fail "expected 44 pulled records, got $records"
  [[ -f "$evidence/r8/seeds.txt" && -f "$evidence/r8/configuration.txt" ]] ||
    fail "the R8 seeds and configuration were not copied into the record"
fi

# ---------------------------------------------------------------------------------------------
# 2. An invocation that leaves no record fails the script: never a silent nine.
# ---------------------------------------------------------------------------------------------
status="$(run_perf norecord FAKE_NO_RECORD_AT=5)"
[[ "$status" != 0 ]] || fail "perf.sh exited 0 although invocation 5 wrote no record"
grep -q 'no record' "$work/norecord.out" || fail "the failure does not say a record is missing:
$(tail -3 "$work/norecord.out")"
after="$(grep -c 'am instrument' "$log" || true)"
(( after == 5 )) || fail "perf.sh went on to $after invocations after the missing record"

# ---------------------------------------------------------------------------------------------
# 2b. A model the app cannot open stops the run at setup, before any measuring invocation.
# ---------------------------------------------------------------------------------------------
status="$(run_perf unreadable FAKE_VERIFY_FAILS=1)"
[[ "$status" != 0 ]] || fail "perf.sh exited 0 although the app could not verify the model"
grep -q 'the app could not verify' "$work/unreadable.out" ||
  fail "the failure does not say the app could not verify the model: $(tail -3 "$work/unreadable.out")"
if grep -q 'am instrument .*pizcoPerfRepeat' "$log"; then
  fail "a measuring invocation ran after the app failed to verify the model"
fi

# ---------------------------------------------------------------------------------------------
# 2c. An emulator: refused without the opt-in; with PIZCO_PERF_ALLOW_EMULATOR=1 refused under
#     docs/evidence, otherwise a rehearsal labelled as not evidence.
# ---------------------------------------------------------------------------------------------
status="$(run_perf emu FAKE_QEMU=1)"
[[ "$status" != 0 ]] || fail "perf.sh accepted an emulator without PIZCO_PERF_ALLOW_EMULATOR=1"
grep -q 'is an emulator' "$work/emu.out" || fail "the emulator refusal does not say why"
grep -q 'install ' "$log" && fail "the emulator refusal came after the install"

status="$(run_perf emudocs FAKE_QEMU=1 PIZCO_PERF_ALLOW_EMULATOR=1 \
  PIZCO_PERF_EVIDENCE_ROOT="$root/docs/evidence")"
[[ "$status" != 0 ]] || fail "a rehearsal was allowed to write under docs/evidence"
grep -q 'never under docs/evidence' "$work/emudocs.out" ||
  fail "the docs/evidence refusal does not say why: $(tail -2 "$work/emudocs.out")"
if find "$root/docs/evidence" -maxdepth 1 -name '*-perf-emudocs*' | grep -q .; then
  fail "the refused rehearsal left a directory under docs/evidence"
  find "$root/docs/evidence" -maxdepth 1 -name '*-perf-emudocs*' -exec rm -rf {} +
fi

status="$(run_perf rehearse FAKE_QEMU=1 PIZCO_PERF_ALLOW_EMULATOR=1)"
[[ "$status" == 0 ]] || fail "the opted-in rehearsal failed: $(tail -3 "$work/rehearse.out")"
rehearsal="$(find "$work/evidence" -maxdepth 1 -type d -name '*-perf-rehearse-rehearsal-not-evidence' | head -1)"
if [[ -z "$rehearsal" ]]; then
  fail "no <date>-<device>-perf-rehearse-rehearsal-not-evidence directory"
else
  grep -q 'not evidence' "$rehearsal/NOT-EVIDENCE.txt" 2>/dev/null ||
    fail "the rehearsal directory has no NOT-EVIDENCE.txt marker"
  python3 -c 'import json, sys; assert json.load(open(sys.argv[1]))["rehearsal"] is True' \
    "$rehearsal/run.json" 2>/dev/null || fail "run.json does not say rehearsal: true"
  [[ -f "$rehearsal/summary.json" ]] || fail "the rehearsal wrote no summary.json"
fi

# ---------------------------------------------------------------------------------------------
# 3. An occupied evidence directory is refused before anything is installed.
# ---------------------------------------------------------------------------------------------
occupied="$work/evidence/$(date +%Y-%m-%d)-pixel-11-pro-perf-occupied"
mkdir -p "$occupied"
echo '{}' >"$occupied/already-here.json"
status="$(run_perf occupied)"
[[ "$status" != 0 ]] || fail "perf.sh wrote into an evidence directory that already holds files"
grep -q 'already holds files' "$work/occupied.out" || fail "the refusal does not say why"
if grep -q 'install ' "$log" 2>/dev/null; then
  fail "the refusal came after the install"
fi

if (( failures > 0 )); then
  echo "perf.sh ordering: $failures check(s) failed" >&2
  exit 1
fi
echo "== perf.sh ordering: install, checksum and a thermal probe precede every instrumentation;" \
  "11 invocations per case; no run-as; a missing record fails"
