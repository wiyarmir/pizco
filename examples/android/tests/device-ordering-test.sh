#!/usr/bin/env bash
# Ordering check for examples/android/device.sh, run without a device.
#
# The script's steps have one hard ordering constraint that a device would otherwise be the only
# way to discover: every file operation on the app's own directory goes through `run-as`, which
# answers "unknown package" until a debug-signed build is installed. So `:app:installDebug` and the
# `pm path` that confirms it must both come before the first `run-as`, and the model's checksum
# must be verified before any suite runs against it.
#
# This drives `device.sh` under PIZCO_DRY_RUN, which traces every device and Gradle command instead
# of issuing it, and asserts the order of that trace. It proves the *ordering*, and nothing else:
# the real device path — the push, the on-device checksum, the connected suites and the pull — has
# no coverage here and is exercised only by a run against a phone.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
script="$here/../device.sh"

failures=0
fail() {
  echo "FAIL: $*" >&2
  failures=$((failures + 1))
}

trace="$(mktemp)"
trap 'rm -f "$trace"' EXIT

# stderr carries the trace, stdout the script's own narration; both are kept, in order.
if ! PIZCO_DRY_RUN=1 "$script" TESTSERIAL >"$trace" 2>&1; then
  echo "FAIL: device.sh exited non-zero under PIZCO_DRY_RUN; output was:" >&2
  cat "$trace" >&2
  exit 1
fi

# The 1-based line number of the first line matching $1, or 0.
first_line() {
  local pattern="$1" line
  line="$(grep -n -m 1 -- "$pattern" "$trace" | cut -d: -f1 || true)"
  echo "${line:-0}"
}

require_before() {
  local earlier="$1" later="$2" a b
  a="$(first_line "$earlier")"
  b="$(first_line "$later")"
  if (( a == 0 )); then
    fail "no line matching '$earlier' in the dry run"
  elif (( b == 0 )); then
    fail "no line matching '$later' in the dry run"
  elif (( a >= b )); then
    fail "'$earlier' (line $a) must come before '$later' (line $b)"
  fi
}

# The install, and the check that it worked, precede the first run-as of the whole script.
require_before ':app:installDebug' 'run-as'
require_before 'pm path es.wiyarmir.pizco.example' 'run-as'
require_before ':app:installDebug' 'pm path es.wiyarmir.pizco.example'

# The model is pushed and verified before any suite is asked to use it.
require_before 'adb.* push ' 'sha256sum'
require_before 'sha256sum' ':app:testDebugUnitTest'
require_before 'sha256sum' ':deathtest:connectedDebugAndroidTest'
require_before 'sha256sum' 'pizcoEmbeddedModel'

# The suites run in the order the script documents, and every device command names this serial.
require_before ':app:testDebugUnitTest' ':deathtest:connectedDebugAndroidTest'
require_before ':deathtest:connectedDebugAndroidTest' 'pizcoEmbeddedModel'
require_before 'pizcoEmbeddedModel' 'files/attempts'

# The records are pulled **before** the suite's verdict is turned into one: a failing run is
# exactly the run whose records need reading (R-204).
require_before 'files/attempts' 'embedded gate'

while IFS= read -r line; do
  case "$line" in
    *" devices"*) ;;
    *) fail "a device command does not name the serial: $line" ;;
  esac
done < <(grep -E '^\+ .*adb' "$trace" | grep -v -- '-s TESTSERIAL' || true)

if ! grep -q 'DRY RUN: nothing above was executed' "$trace"; then
  fail "the dry run's record must say that nothing was executed"
fi

if (( failures > 0 )); then
  echo "device.sh ordering: $failures check(s) failed" >&2
  exit 1
fi
echo "== device.sh ordering: install and pm path precede every run-as; checksum precedes every suite"
