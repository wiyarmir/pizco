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
refusal="$(mktemp)"

# A label of this run's own, so the check never depends on which evidence directories exist.
label="ordering-dry-run"

# The negative case below has to create a real directory under docs/evidence/, because refusing an
# occupied one is exactly what is being checked. It is registered for cleanup here, with the
# temporary files, so an interrupted run leaves nothing behind to commit.
occupied="$(cd "$here/../../.." && pwd)/docs/evidence/$(date +%Y-%m-%d)-pixel-11-pro-$label-occupied"
trap 'rm -f "$trace" "$refusal"; rm -rf "$occupied"' EXIT

# stderr carries the trace, stdout the script's own narration; both are kept, in order.
if ! PIZCO_DRY_RUN=1 PIZCO_RUN_LABEL="$label" "$script" TESTSERIAL >"$trace" 2>&1; then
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
require_before 'pizcoEmbeddedModel' 'pull-attempts.sh'

# The records are pulled **before** the suite's verdict is turned into one: a failing run is
# exactly the run whose records need reading (R-204).
require_before 'pull-attempts.sh' 'embedded gate'

# The model survives both connected suites (R-210). AGP uninstalls every APK a connected invocation
# installed once it ends, and uninstalling the app deletes the pushed GGUF with its private
# directory, so both invocations must carry the flag that switches that off.
keep_apks="$(grep -c -- '-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true' "$trace" || true)"
if (( keep_apks != 2 )); then
  fail "both connected invocations must pass leaveApksInstalledAfterRun=true; $keep_apks line(s) do"
fi
for suite in ':deathtest:connectedDebugAndroidTest' 'pizcoEmbeddedModel'; do
  if ! grep -- "$suite" "$trace" | grep -q -- '-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true'; then
    fail "the invocation carrying '$suite' does not pass leaveApksInstalledAfterRun=true"
  fi
done

# Nothing uninstalls anything before the records are on disk: an uninstall is what made the earlier
# script's pull answer `run-as: unknown package`.
pull_line="$(first_line 'pull-attempts.sh')"
while IFS=: read -r line _; do
  if (( line < pull_line )); then
    fail "an uninstall precedes the pull, at line $line"
  fi
done < <(grep -n 'uninstall' "$trace" | grep -v 'leaveApksInstalledAfterRun' || true)

# The checksum is read again after the death suite and before the embedded suite, so a model that
# did not survive is named where it went missing rather than where it is first needed.
last_checksum="$(grep -n 'sha256sum' "$trace" | tail -1 | cut -d: -f1 || true)"
death_suite="$(first_line ':deathtest:connectedDebugAndroidTest')"
embedded="$(first_line 'pizcoEmbeddedModel')"
if (( ${last_checksum:-0} <= death_suite || ${last_checksum:-0} >= embedded )); then
  fail "the model's checksum (line ${last_checksum:-none}) must be re-read between the death suite" \
    "(line $death_suite) and the embedded suite (line $embedded)"
fi

while IFS= read -r line; do
  case "$line" in
    *" devices"*) ;;
    # The pull helper takes the serial positionally and passes `-s` to every adb call itself.
    *"/pull-attempts.sh "*" TESTSERIAL "*) ;;
    *) fail "a device command does not name the serial: $line" ;;
  esac
done < <(grep -E '^\+ .*adb' "$trace" | grep -v -- '-s TESTSERIAL' || true)

if ! grep -q 'DRY RUN: nothing above was executed' "$trace"; then
  fail "the dry run's record must say that nothing was executed"
fi

# The run's label is part of the directory the records are pulled into, so two runs on one device on
# one day cannot land on each other — and no run of this script can land on the maintainer's own
# records, which carry no label at all (R-213, R-217).
if ! grep -q "docs/evidence/[0-9-]*-pixel-11-pro-$label" "$trace"; then
  fail "the pull path must carry the run label; the trace says: $(grep -m1 'pulling DeviceAttempt' "$trace")"
fi

# And a directory that already holds a run's records is refused, not merged into — before anything
# is installed, pushed or run, so a mislabelled run costs seconds rather than the whole matrix.
mkdir -p "$occupied"
echo '{}' >"$occupied/already-here.json"
if PIZCO_DRY_RUN=1 PIZCO_RUN_LABEL="$label-occupied" "$script" TESTSERIAL >"$refusal" 2>&1; then
  fail "device.sh pulled into a directory that already holds records instead of refusing"
else
  if ! grep -q 'already holds files' "$refusal"; then
    fail "the refusal must name what it refused; it said: $(tail -2 "$refusal")"
  fi
  if grep -q 'installDebug' "$refusal"; then
    fail "the refusal must come before the install, not after the suites have run"
  fi
fi
rm -rf "$occupied"

if (( failures > 0 )); then
  echo "device.sh ordering: $failures check(s) failed" >&2
  exit 1
fi
echo "== device.sh ordering: install and pm path precede every run-as; checksum precedes every suite"
