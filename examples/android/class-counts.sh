#!/usr/bin/env bash
# Shared by build.sh and remote.sh: functions only; sourcing it runs nothing.

# Prints "<cases> <skipped> <failed>" for a named instrumented class in the managed device's
# JUnit XML under $2. AGP's managed-device report
# writes an Assume-skipped case as a <failure> carrying the AssumptionViolatedException; only that
# text counts as a skip (build.sh's live_counts explains why).
class_counts() {
  python3 - "$1" "$2" <<'PYCLASS'
import glob, os, sys, xml.etree.ElementTree as ET

wanted, directory = sys.argv[1], sys.argv[2]
total = skipped = failed = 0
for path in glob.glob(os.path.join(directory, "**", "TEST-*.xml"), recursive=True):
    for case in ET.parse(path).getroot().iter("testcase"):
        if wanted not in (case.get("classname") or ""):
            continue
        total += 1
        failure = case.find("failure")
        if case.find("skipped") is not None:
            skipped += 1
        elif failure is None:
            continue
        elif "AssumptionViolatedException" in (failure.text or ""):
            skipped += 1
        else:
            failed += 1
print(total, skipped, failed)
PYCLASS
}

# Fails unless the remote consumer's two scripted cases (RemoteDinnerTest) both executed and passed
# in the managed device's report under $1.
require_remote_dinner_executed() {
  local dir="$1" total skipped failed
  read -r total skipped failed <<<"$(class_counts RemoteDinnerTest "$dir")"
  if (( total != 2 || skipped > 0 || failed > 0 )); then
    echo "RemoteDinnerTest: $total cases (2 expected), $skipped skipped, $failed failed" >&2
    return 1
  fi
  echo "== remote consumer: $total RemoteDinnerTest cases executed, none skipped"
}
