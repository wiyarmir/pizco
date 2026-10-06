#!/usr/bin/env bash
# Drives examples/android/death-gate.sh against synthetic JUnit reports.
#
# The defect this covers was invisible to every real run: the previous helper counted a case
# carrying a <skipped/> element as executed, so a report in which a death-test case had skipped
# passed the gate and the record printed "none skipped or failed" over it. A real device produces
# no such report — the suite has no skip path — so the only way to reach that classification is to
# hand the helper the report itself, which is what this does.
#
# It runs in under a second and `build.sh` runs it before it builds anything.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../death-gate.sh
source "$here/../death-gate.sh"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

failures=0

# Writes $2 as the death suite's report in a fresh directory and echoes that directory.
report() {
  local dir="$work/$1"
  mkdir -p "$dir"
  cat >"$dir/TEST-death.xml"
  echo "$dir"
}

# Runs both helpers over the report in $1, checking the counts against $2 and the gate's exit code
# against $3; $4 names the case.
run_case() {
  local dir="$1" expected_counts="$2" expected_status="$3" label="$4"
  local counts out status=0
  counts="$(death_counts "$dir")"
  if [[ "$counts" != "$expected_counts" ]]; then
    echo "FAIL $label: expected counts ($expected_counts), got ($counts)"
    failures=$((failures + 1))
    return 0
  fi
  out="$(require_death_executed "$dir" 2>&1)" || status=$?
  if ((status != expected_status)); then
    echo "FAIL $label: expected the gate to exit $expected_status, got $status"
    echo "$out" | sed 's/^/    /'
    failures=$((failures + 1))
    return 0
  fi
  printf '%s\n' "$out" >"$work/last-output"
  echo "ok   $label"
}

# Asserts the last case's output contained $1.
expect_output() {
  if ! grep -qF -- "$1" "$work/last-output"; then
    echo "FAIL: expected the output to mention '$1'"
    sed 's/^/    /' "$work/last-output"
    failures=$((failures + 1))
  fi
}

# (a) The passing shape: design §5's two cases, both green.
run_case "$(report green <<'XML'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="death" tests="2" failures="0">
  <testcase name="theSessionResumes" classname="es.wiyarmir.pizco.example.deathtest.DeathTest"/>
  <testcase name="theLedgerDeduplicates" classname="es.wiyarmir.pizco.example.deathtest.DeathTest"/>
</testsuite>
XML
)" "2 0 0" 0 "two green cases pass the gate"
expect_output "2 cases executed on the emulator, none skipped or failed"

# (b) The defect: a <skipped/> element used to be counted as executed, so this report passed the
# gate and the record claimed "none skipped or failed" about a case that never ran.
run_case "$(report skipped <<'XML'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="death" tests="2" failures="0" skipped="1">
  <testcase name="theSessionResumes" classname="es.wiyarmir.pizco.example.deathtest.DeathTest"/>
  <testcase name="theLedgerDeduplicates" classname="es.wiyarmir.pizco.example.deathtest.DeathTest">
    <skipped/>
  </testcase>
</testsuite>
XML
)" "1 1 0" 1 "a <skipped/> case is a skip and fails the gate"

# (c) AGP's managed-device shape for an Assume-skipped case: a <failure> holding the
# AssumptionViolatedException (R-125). It is a skip, and the gate refuses it too.
run_case "$(report assumed <<'XML'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="death" tests="2" failures="1">
  <testcase name="theSessionResumes" classname="es.wiyarmir.pizco.example.deathtest.DeathTest"/>
  <testcase name="theLedgerDeduplicates" classname="es.wiyarmir.pizco.example.deathtest.DeathTest">
    <failure>org.junit.AssumptionViolatedException: no embedded model on this device
	at org.junit.Assume.assumeTrue(Assume.java:68)
</failure>
  </testcase>
</testsuite>
XML
)" "1 1 0" 1 "an AssumptionViolatedException failure is a skip and fails the gate"

# (d) A real failure, and an empty <failure> — AGP's shape for @Ignore — are both failures: nothing
# is silently ignored.
run_case "$(report failed <<'XML'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="death" tests="2" failures="2">
  <testcase name="theSessionResumes" classname="es.wiyarmir.pizco.example.deathtest.DeathTest">
    <failure>java.lang.AssertionError: the ledger did not deduplicate</failure>
  </testcase>
  <testcase name="theLedgerDeduplicates" classname="es.wiyarmir.pizco.example.deathtest.DeathTest">
    <failure></failure>
  </testcase>
</testsuite>
XML
)" "0 0 2" 1 "a failure and an @Ignore'd case both fail the gate"

# (e) Three green cases are not two: the gate states a count, not merely an absence of trouble.
run_case "$(report extra <<'XML'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="death" tests="3" failures="0">
  <testcase name="theSessionResumes" classname="es.wiyarmir.pizco.example.deathtest.DeathTest"/>
  <testcase name="theLedgerDeduplicates" classname="es.wiyarmir.pizco.example.deathtest.DeathTest"/>
  <testcase name="aThirdCase" classname="es.wiyarmir.pizco.example.deathtest.DeathTest"/>
</testsuite>
XML
)" "3 0 0" 1 "three executed cases fail the gate"

# (f) No report at all, which is what an emulator that never ran the suite leaves behind.
run_case "$(mkdir -p "$work/empty" && echo "$work/empty")" "0 0 0" 1 "an empty report fails the gate"

if ((failures > 0)); then
  echo "$failures death-gate case(s) failed" >&2
  exit 1
fi
echo "== death gate: all cases passed"
