#!/usr/bin/env bash
# Drives examples/perf/perf_summary.py over synthetic record directories.
#
# The summary is the only place a run's records become figures, so the ways a run can be short are
# checked here rather than discovered in a device record: nine measured invocations instead of ten,
# a pid seen twice (two records from one process are not two fresh processes), and a cancelled
# generation, which must stay out of the decode aggregate. One complete case is checked for the
# warm-up being reported apart from the measured figures.
#
# It runs in under a second and examples/android/build.sh runs it before it builds anything.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
summary="$here/../perf_summary.py"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

failures=0
fail() {
  echo "FAIL: $*" >&2
  failures=$((failures + 1))
}

# Writes one case's records into $1/records. $2 is the case, $3 the number of measured records, $4
# a pid to repeat for the last measured record (or "none"), $5 the 1-based measured repeat to mark
# cancelled (or 0). Measured record i carries decodeTokensPerSecond = 10 * i and endToEndMs = i;
# the warm-up carries 999 for both.
records() {
  python3 - "$@" <<'PY'
import json, os, sys

directory, case, measured, repeated_pid, cancelled = sys.argv[1:6]
measured, cancelled = int(measured), int(cancelled)
out = os.path.join(directory, "records")
os.makedirs(out, exist_ok=True)

def record(repeat, warm_up, pid, decode, end_to_end, labels):
    return {
        "case": case,
        "platform": "android",
        "device": "Fake Phone",
        "os": "Android 17 (API 37)",
        "build": "benchmark",
        "repeat": repeat,
        "warmUp": warm_up,
        "pid": pid,
        "thermalAtStart": "0",
        "thermalAtEnd": "0",
        "metrics": {"decodeTokensPerSecond": decode, "endToEndMs": end_to_end},
        "labels": labels,
    }

base = 1000 + 100 * (abs(hash(case)) % 50)
items = [record(0, True, base, 999.0, 999.0, {})]
for i in range(1, measured + 1):
    pid = base + i
    if repeated_pid != "none" and i == measured:
        pid = int(repeated_pid)
    labels = {"cancelled": "true"} if i == cancelled else {}
    items.append(record(i, False, pid, 10.0 * i, float(i), labels))
for item in items:
    name = f"{case}-{item['repeat']}-{'warmup' if item['warmUp'] else 'measured'}.json"
    with open(os.path.join(out, name), "w") as handle:
        json.dump(item, handle)
PY
}

run() {
  local dir="$1" status=0
  python3 "$summary" "$dir" >"$dir.out" 2>&1 || status=$?
  echo "$status"
}

field() {
  python3 -c '
import json, sys
value = json.load(open(sys.argv[1]))
for key in sys.argv[2:]:
    value = value[key]
print(json.dumps(value))' "$@"
}

# 1. One warm-up, ten measured, eleven distinct pids: ok, warm-up apart.
dir="$work/complete"
records "$dir" RuntimeOverheadPerf.turn 10 none 0
records "$dir" EmbeddedPerf.subset 10 none 0
status="$(run "$dir")"
if [[ "$status" != 0 ]]; then
  fail "complete: expected 0, got $status: $(cat "$dir.out")"
else
  s="$dir/summary.json"
  [[ "$(field "$s" cases RuntimeOverheadPerf.turn measured)" == 10 ]] || fail "complete: measured"
  [[ "$(field "$s" cases RuntimeOverheadPerf.turn metrics endToEndMs n)" == 10 ]] ||
    fail "complete: n is not 10"
  [[ "$(field "$s" cases RuntimeOverheadPerf.turn metrics endToEndMs median)" == 5.5 ]] ||
    fail "complete: median of 1..10 is not 5.5: $(field "$s" cases RuntimeOverheadPerf.turn metrics endToEndMs)"
  [[ "$(field "$s" cases RuntimeOverheadPerf.turn metrics endToEndMs p90)" == 9.0 ]] ||
    fail "complete: nearest-rank p90 of 1..10 is not 9"
  [[ "$(field "$s" cases RuntimeOverheadPerf.turn metrics endToEndMs min)" == 1.0 ]] || fail "min"
  [[ "$(field "$s" cases RuntimeOverheadPerf.turn metrics endToEndMs max)" == 10.0 ]] ||
    fail "complete: the warm-up's 999 leaked into the measured max"
  [[ "$(field "$s" cases RuntimeOverheadPerf.turn warmUp metrics endToEndMs)" == 999.0 ]] ||
    fail "complete: the warm-up is not reported apart"
  [[ "$(field "$s" platform)" == '"android"' ]] || fail "complete: platform not recorded"
fi

# 2. Nine measured: exit 1.
dir="$work/nine"
records "$dir" RuntimeOverheadPerf.turn 9 none 0
status="$(run "$dir")"
[[ "$status" == 1 ]] || fail "nine measured: expected 1, got $status"
grep -q 'RuntimeOverheadPerf.turn' "$dir.out" || fail "nine measured: the case is not named"

# 3. Ten measured with a repeated pid: exit 1.
dir="$work/pid"
records "$dir" RuntimeOverheadPerf.turn 10 1 0
# The warm-up's pid is base; reuse it on the last measured record instead.
python3 - "$dir/records" <<'PY'
import glob, json, os, sys
files = sorted(glob.glob(os.path.join(sys.argv[1], "*.json")))
items = {path: json.load(open(path)) for path in files}
warm = next(item for item in items.values() if item["warmUp"])
last = max((p for p, item in items.items() if not item["warmUp"]), key=lambda p: items[p]["repeat"])
items[last]["pid"] = warm["pid"]
json.dump(items[last], open(last, "w"))
PY
status="$(run "$dir")"
[[ "$status" == 1 ]] || fail "repeated pid: expected 1, got $status"
grep -qi 'pid' "$dir.out" || fail "repeated pid: the failure does not name pids: $(cat "$dir.out")"

# 4. A cancelled record: the decode aggregate covers the non-cancelled nine only.
dir="$work/cancelled"
records "$dir" EmbeddedPerf.subset 10 none 10
status="$(run "$dir")"
if [[ "$status" != 0 ]]; then
  fail "cancelled: expected 0, got $status: $(cat "$dir.out")"
else
  s="$dir/summary.json"
  [[ "$(field "$s" cases EmbeddedPerf.subset metrics decodeTokensPerSecond n)" == 9 ]] ||
    fail "cancelled: decode n is not 9"
  [[ "$(field "$s" cases EmbeddedPerf.subset metrics decodeTokensPerSecond max)" == 90.0 ]] ||
    fail "cancelled: the cancelled record's 100 tok/s reached the decode aggregate"
  [[ "$(field "$s" cases EmbeddedPerf.subset metrics endToEndMs n)" == 10 ]] ||
    fail "cancelled: a non-decode metric lost the cancelled record"
  [[ "$(field "$s" cases EmbeddedPerf.subset cancelled)" == 1 ]] ||
    fail "cancelled: the count of cancelled records is not reported"
fi

# 5. Two platforms in one directory are never combined: exit 1.
dir="$work/mixed"
records "$dir" RuntimeOverheadPerf.turn 10 none 0
python3 - "$dir/records" <<'PY'
import glob, json, os, sys
path = sorted(glob.glob(os.path.join(sys.argv[1], "*.json")))[0]
item = json.load(open(path))
item["platform"] = "ios"
json.dump(item, open(path, "w"))
PY
status="$(run "$dir")"
[[ "$status" == 1 ]] || fail "mixed platforms: expected 1, got $status"

# 6. Two warm-ups: exit 1.
dir="$work/twowarm"
records "$dir" RuntimeOverheadPerf.turn 10 none 0
python3 - "$dir/records" <<'PY'
import glob, json, os, sys
path = [p for p in glob.glob(os.path.join(sys.argv[1], "*.json")) if "warmup" in p][0]
item = json.load(open(path))
item["pid"] = 1
json.dump(item, open(path.replace(".json", "-again.json"), "w"))
PY
status="$(run "$dir")"
[[ "$status" == 1 ]] || fail "two warm-ups: expected 1, got $status"

if (( failures > 0 )); then
  echo "perf_summary: $failures check(s) failed" >&2
  exit 1
fi
echo "== perf_summary: counts, pids, cancelled decode exclusion and platform separation all hold"
