#!/usr/bin/env bash
# The cooldown and thermal gate shared by examples/android/perf.sh and examples/ios/perf.sh (P-14).
#
# This file defines functions only; sourcing it runs nothing. tests/perf-gate-test.sh drives it
# against fake probes.
#
#     perf_gate <probe-command> <ok-regex> [<status-regex>]
#
# 1. Sleeps a fixed cooldown, PIZCO_PERF_COOLDOWN_SECONDS (default 60), after the previous run. The
#    cooldown is the same for every invocation and is recorded, so it is a stated condition of the
#    figures rather than a tuning knob.
# 2. Runs <probe-command> afresh, through `eval`, every PIZCO_PERF_POLL_SECONDS (default 30) until a
#    line of its output matches the extended regex <ok-regex>, or PIZCO_PERF_TIMEOUT_SECONDS
#    (default 1200) have passed since the first probe. The probe is a separate command, never a
#    figure a measured run produced, and its answer is never reused: each poll asks again.
#    Carriage returns are removed before matching, because `adb shell` output carries them and an
#    anchored regex would otherwise never match.
# 3. On success prints one JSON line and returns 0:
#        {"timeout":false,"cooldownSeconds":…,"gateWaitSeconds":…,"probes":[…],"thermalAtGate":…}
#    `gateWaitSeconds` runs from the first probe to the passing one. Each entry of `probes` is
#    {"atSeconds":…,"ok":…,"status":…}, where `status` is the first output line matching
#    <status-regex> (default: the first non-empty line), and `thermalAtGate` is the passing probe's
#    status.
#    On timeout prints the same JSON line with "timeout":true and "thermalAtGate":null on stdout,
#    `thermal gate timeout after <n> s` on stderr, and returns 1; stdout is valid JSON either way.
#    The caller stops the whole run there: the records so far are kept, and the case is incomplete.
# 4. If a line of the probe's output starts `PERF_GATE_ABORT: <reason>`, the probe is saying no
#    answer can come (for example the device refused the probe launch), so the gate stops at once
#    rather than polling until the timeout: it prints the same JSON line with "timeout":false,
#    "aborted":true, "abortReason":<reason> and "thermalAtGate":null on stdout,
#    `thermal gate aborted: <reason>` on stderr, and returns 2. Only an aborted line carries
#    `aborted`; a probe that never prints the marker (Android's) never sees this path.

# A JSON string literal for $1: backslash, quote and control characters escaped.
perf_gate_json_string() {
  local value="$1"
  value="${value//\\/\\\\}"
  value="${value//\"/\\\"}"
  value="${value//$'\t'/\\t}"
  value="${value//$'\n'/\\n}"
  value="${value//$'\r'/}"
  printf '"%s"' "$value"
}

perf_gate() {
  local probe="$1" ok_regex="$2" status_regex="${3:-.}"
  local cooldown="${PIZCO_PERF_COOLDOWN_SECONDS:-60}"
  local poll="${PIZCO_PERF_POLL_SECONDS:-30}"
  local timeout="${PIZCO_PERF_TIMEOUT_SECONDS:-1200}"
  local probes="" output status passed elapsed started abort

  sleep "$cooldown"
  started=$SECONDS
  while true; do
    elapsed=$((SECONDS - started))
    output="$(eval "$probe" 2>&1 | tr -d '\r' || true)"
    status="$(grep -E -m 1 -- "$status_regex" <<<"$output" || true)"
    abort="$(grep -m 1 '^PERF_GATE_ABORT: ' <<<"$output" || true)"
    if [[ -n "$abort" ]]; then
      abort="${abort#PERF_GATE_ABORT: }"
      [[ -z "$probes" ]] || probes+=","
      probes+="{\"atSeconds\":$elapsed,\"ok\":false,\"status\":$(perf_gate_json_string "PERF_GATE_ABORT: $abort")}"
      echo "thermal gate aborted: $abort" >&2
      printf '{"timeout":false,"aborted":true,"abortReason":%s,"cooldownSeconds":%s,"gateWaitSeconds":%s,"probes":[%s],"thermalAtGate":null}\n' \
        "$(perf_gate_json_string "$abort")" "$cooldown" "$elapsed" "$probes"
      return 2
    fi
    passed=false
    if grep -Eq -- "$ok_regex" <<<"$output"; then
      passed=true
    fi
    [[ -z "$probes" ]] || probes+=","
    probes+="{\"atSeconds\":$elapsed,\"ok\":$passed,\"status\":$(perf_gate_json_string "$status")}"
    if [[ "$passed" == true ]]; then
      printf '{"timeout":false,"cooldownSeconds":%s,"gateWaitSeconds":%s,"probes":[%s],"thermalAtGate":%s}\n' \
        "$cooldown" "$elapsed" "$probes" "$(perf_gate_json_string "$status")"
      return 0
    fi
    if ((SECONDS - started >= timeout)); then
      elapsed=$((SECONDS - started))
      echo "thermal gate timeout after $elapsed s" >&2
      printf '{"timeout":true,"cooldownSeconds":%s,"gateWaitSeconds":%s,"probes":[%s],"thermalAtGate":null}\n' \
        "$cooldown" "$elapsed" "$probes"
      return 1
    fi
    sleep "$poll"
  done
}
