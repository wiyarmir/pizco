#!/usr/bin/env bash
# Drives common.sh's check_playwright_report over fixture Playwright JSON reports. Nothing is built
# and nothing is published: the point is that a report with a skipped (or missing, or failed)
# scenario fails the check exactly as a real one would make build.sh and live.sh fail.
set -euo pipefail
# shellcheck source=../common.sh
source "$(dirname "${BASH_SOURCE[0]}")/../common.sh"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
failures=0

# Writes a report holding one spec per "title=status" argument after $1 (the file name).
fixture() {
  local out="$work/$1"; shift
  python3 - "$out" "$@" <<'PY'
import json, sys
specs = [{"title": t, "tests": [{"projectName": "deterministic", "status": s}]}
         for t, s in (a.split("=", 1) for a in sys.argv[2:])]
json.dump({"suites": [{"title": "fixture.spec.ts", "specs": specs, "suites": []}]}, open(sys.argv[1], "w"))
PY
  echo "$out"
}

# $1 label, $2 expected exit (0 or nonzero), $3 report; checks for the titles "alpha" and "beta".
expect_check() {
  local status=0
  check_playwright_report "$3" alpha beta >/dev/null 2>&1 || status=$?
  if [[ "$2" == 0 && "$status" == 0 ]] || [[ "$2" != 0 && "$status" != 0 ]]; then
    echo "ok   $1 (exit $status)"
  else
    echo "FAIL $1: expected exit $2, got $status"; failures=$((failures + 1))
  fi
}

expect_check "all expected passes" 0 "$(fixture pass.json "alpha: one=expected" "beta: two=expected")"
expect_check "a skipped scenario is refused" 1 "$(fixture skipped.json "alpha: one=expected" "beta: two=skipped")"
expect_check "a missing scenario is refused" 1 "$(fixture missing.json "alpha: one=expected")"
expect_check "a flaky scenario is refused" 1 "$(fixture flaky.json "alpha: one=flaky" "beta: two=expected")"
expect_check "a failed scenario is refused" 1 "$(fixture failed.json "alpha: one=expected" "beta: two=unexpected")"

(( failures == 0 )) || { echo "$failures case(s) failed" >&2; exit 1; }
echo "== build gate: every case behaved"
