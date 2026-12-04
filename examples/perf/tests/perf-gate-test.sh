#!/usr/bin/env bash
# Drives examples/perf/perf_gate.sh against fake thermal probes.
#
# The gate is what stands between two measured invocations on a phone, and a phone is the only
# place it ever meets a real thermal service. These cases hand it scripted probes instead: a probe
# that reports hot twice and then cool, one that never cools, one that is cool at once, and a probe
# that counts its own invocations, so the gate is shown to run the probe afresh on every poll and
# never to reuse an earlier answer. Cooldown and poll interval are zero here; one case uses a
# one-second cooldown to show the recorded cooldown is the one slept.
#
# It runs in a few seconds and examples/android/build.sh runs it before it builds anything.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../perf_gate.sh
source "$here/../perf_gate.sh"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

failures=0
fail() {
  echo "FAIL: $*" >&2
  failures=$((failures + 1))
}

# A probe that prints the n-th line of $1 on its n-th invocation (the last line once exhausted) and
# counts its invocations in $1.count.
scripted_probe() {
  local name="$1"
  shift
  printf '%s\n' "$@" >"$work/$name.lines"
  echo 0 >"$work/$name.count"
  cat >"$work/$name.sh" <<EOF
#!/usr/bin/env bash
n=\$((\$(cat "$work/$name.count") + 1))
echo "\$n" >"$work/$name.count"
total=\$(wc -l <"$work/$name.lines")
line=\$(( n < total ? n : total ))
echo "Thermal service: fake"
sed -n "\${line}p" "$work/$name.lines"
echo "trailing line"
EOF
  chmod +x "$work/$name.sh"
  echo "$work/$name.sh"
}

json_field() {
  python3 -c 'import json, sys; print(json.dumps(json.loads(sys.argv[1])[sys.argv[2]]))' "$1" "$2"
}

ok='Thermal Status: [01]$'
export PIZCO_PERF_COOLDOWN_SECONDS=0 PIZCO_PERF_POLL_SECONDS=0 PIZCO_PERF_TIMEOUT_SECONDS=30

# 1. hot, hot, cool: three fresh probes, then 0 and one JSON line recording all three.
probe="$(scripted_probe cools 'Thermal Status: 3' 'Thermal Status: 2' 'Thermal Status: 1')"
status=0
out="$(perf_gate "$probe" "$ok" 'Thermal Status:')" || status=$?
if (( status != 0 )); then
  fail "hot, hot, cool: expected 0, got $status ($out)"
else
  [[ "$(wc -l <<<"$out" | tr -d ' ')" == 1 ]] || fail "hot, hot, cool: expected one line, got: $out"
  [[ "$(json_field "$out" cooldownSeconds)" == 0 ]] || fail "cooldownSeconds: $out"
  [[ "$(json_field "$out" timeout)" == false ]] || fail "timeout on a passing gate: $out"
  [[ "$(json_field "$out" gateWaitSeconds)" =~ ^[0-9]+$ ]] || fail "gateWaitSeconds: $out"
  probes="$(json_field "$out" probes)"
  count="$(python3 -c 'import json, sys; print(len(json.loads(sys.argv[1])))' "$probes")"
  [[ "$count" == 3 ]] || fail "hot, hot, cool: expected 3 probes recorded, got $count: $probes"
  for status_line in 'Thermal Status: 3' 'Thermal Status: 2' 'Thermal Status: 1'; do
    grep -qF "$status_line" <<<"$probes" || fail "probe '$status_line' not recorded: $probes"
  done
  [[ "$(json_field "$out" thermalAtGate)" == '"Thermal Status: 1"' ]] ||
    fail "thermalAtGate: $out"
fi
[[ "$(cat "$work/cools.count")" == 3 ]] ||
  fail "the probe must run once per poll: ran $(cat "$work/cools.count") times, expected 3"

# 2. always hot: a timeout, 1, the words "thermal gate timeout" on stderr, and on stdout one line of
#    valid JSON with "timeout": true, so a gate file is JSON whatever happened. Two seconds, not
#    one: SECONDS counts whole seconds, so a one-second timeout can expire during the first probe.
export PIZCO_PERF_TIMEOUT_SECONDS=2
probe="$(scripted_probe hot 'Thermal Status: 4')"
status=0
out="$(perf_gate "$probe" "$ok" 'Thermal Status:' 2>"$work/hot.err")" || status=$?
(( status == 1 )) || fail "always hot: expected 1, got $status"
grep -q 'thermal gate timeout' "$work/hot.err" ||
  fail "always hot: no 'thermal gate timeout' on stderr: $(cat "$work/hot.err")"
if python3 -c 'import json, sys; json.loads(sys.argv[1])' "$out" 2>/dev/null; then
  [[ "$(json_field "$out" timeout)" == true ]] || fail "always hot: timeout is not true: $out"
  [[ "$(json_field "$out" thermalAtGate)" == null ]] || fail "always hot: thermalAtGate: $out"
else
  fail "always hot: stdout is not one JSON value: $out"
fi
(( $(cat "$work/hot.count") >= 2 )) ||
  fail "always hot: the probe must be re-run until the timeout; ran $(cat "$work/hot.count")"
export PIZCO_PERF_TIMEOUT_SECONDS=30

# 2b. a probe that answers `PERF_GATE_ABORT: <reason>` stops the gate at once, without waiting
#     for the timeout: 2, the reason on stderr, and one line of valid JSON with "aborted": true.
probe="$(scripted_probe aborts 'Thermal Status: 4' 'PERF_GATE_ABORT: the device refused the launch')"
status=0
out="$(perf_gate "$probe" "$ok" 'Thermal Status:' 2>"$work/aborts.err")" || status=$?
(( status == 2 )) || fail "abort: expected 2, got $status"
grep -q 'the device refused the launch' "$work/aborts.err" ||
  fail "abort: the reason is not on stderr: $(cat "$work/aborts.err")"
if python3 -c 'import json, sys; json.loads(sys.argv[1])' "$out" 2>/dev/null; then
  [[ "$(json_field "$out" aborted)" == true ]] || fail "abort: aborted is not true: $out"
  [[ "$(json_field "$out" timeout)" == false ]] || fail "abort: timeout is not false: $out"
  [[ "$(json_field "$out" thermalAtGate)" == null ]] || fail "abort: thermalAtGate: $out"
  [[ "$(json_field "$out" abortReason)" == '"the device refused the launch"' ]] ||
    fail "abort: abortReason: $out"
else
  fail "abort: stdout is not one JSON value: $out"
fi
[[ "$(cat "$work/aborts.count")" == 2 ]] ||
  fail "abort: the gate went on probing after the abort: $(cat "$work/aborts.count") probes"

# 3. cool at once: exactly one probe.
probe="$(scripted_probe cool 'Thermal Status: 0')"
out="$(perf_gate "$probe" "$ok" 'Thermal Status:')" || fail "cool at once: non-zero exit ($out)"
[[ "$(cat "$work/cool.count")" == 1 ]] || fail "cool at once: ran $(cat "$work/cool.count") probes"
count="$(python3 -c 'import json, sys; print(len(json.loads(sys.argv[1])["probes"]))' "$out")"
[[ "$count" == 1 ]] || fail "cool at once: expected 1 probe recorded, got $count"

# 4. a status that merely contains an ok digit is not ok: "Thermal Status: 10" does not match.
probe="$(scripted_probe ten 'Thermal Status: 10' 'Thermal Status: 0')"
out="$(perf_gate "$probe" "$ok" 'Thermal Status:')" || fail "anchored regex: non-zero exit ($out)"
[[ "$(cat "$work/ten.count")" == 2 ]] || fail "'Thermal Status: 10' passed the gate as cool"

# 5. the cooldown is slept and recorded.
export PIZCO_PERF_COOLDOWN_SECONDS=1
probe="$(scripted_probe cooled 'Thermal Status: 0')"
before=$SECONDS
out="$(perf_gate "$probe" "$ok" 'Thermal Status:')" || fail "cooldown: non-zero exit ($out)"
(( SECONDS - before >= 1 )) || fail "cooldown: the gate returned before the 1 s cooldown"
[[ "$(json_field "$out" cooldownSeconds)" == 1 ]] || fail "cooldown not recorded: $out"
export PIZCO_PERF_COOLDOWN_SECONDS=0

# 6. a probe whose output carries carriage returns (adb shell) still matches the anchored regex.
cat >"$work/crlf.sh" <<'EOF'
#!/usr/bin/env bash
printf 'Thermal Status: 1\r\n'
EOF
chmod +x "$work/crlf.sh"
out="$(perf_gate "$work/crlf.sh" "$ok" 'Thermal Status:')" || fail "CRLF probe did not pass ($out)"

if (( failures > 0 )); then
  echo "perf_gate: $failures check(s) failed" >&2
  exit 1
fi
echo "== perf_gate: fresh probe per poll, timeout, cooldown and anchored status all hold"
