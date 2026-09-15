#!/usr/bin/env bash
# The death-test gate for examples/android/build.sh (design §5: two cases, both green).
#
# This file defines functions only; sourcing it runs nothing. `tests/death-gate-test.sh` drives
# them against synthetic JUnit reports, which is the only way to reach the skipped and failed
# classifications: the death suite has no skip path on a real device, so a report that shows one is
# a report that must fail the gate, and a run cannot produce one on purpose.

# Prints "<executed> <skipped> <failed>" for the death test's JUnit XML under $1.
#
# Classified per <testcase>, the same way the record's own counter classifies the other suites: an
# <error> or a <failure> is a failure, an explicit <skipped> element is a skip, and a <failure>
# whose text names an AssumptionViolatedException is the shape AGP's managed-device report writes
# an Assume-skipped case as (R-125), so it is a skip too. Only a case with none of those executed.
death_counts() {
  python3 - "$1" <<'PY'
import glob, os, sys, xml.etree.ElementTree as ET

executed = skipped = failed = 0
for path in glob.glob(os.path.join(sys.argv[1], "**", "TEST-*.xml"), recursive=True):
    for case in ET.parse(path).getroot().iter("testcase"):
        error = case.find("error")
        failure = case.find("failure")
        if error is not None:
            failed += 1
        elif case.find("skipped") is not None:
            skipped += 1
        elif failure is None:
            executed += 1
        elif "AssumptionViolatedException" in (failure.text or ""):
            skipped += 1
        else:
            failed += 1
print(executed, skipped, failed)
PY
}

# Fails unless exactly two death-test cases executed under $1 with nothing skipped and nothing
# failed. The suite needs nothing but the emulator it already runs on, so it has no skip path at
# all: anything but two executed cases is a failure, and the record must not be printed over it.
require_death_executed() {
  local dir="$1" executed skipped failed
  read -r executed skipped failed <<<"$(death_counts "$dir")"
  if ((executed != 2 || skipped != 0 || failed != 0)); then
    echo "the death test reported $executed executed, $skipped skipped and $failed failed cases" \
      "under $dir; design §5 is two cases, both green" >&2
    return 1
  fi
  echo "== death test: $executed cases executed on the emulator, none skipped or failed"
}
