#!/usr/bin/env bash
# Ordering check for examples/ios/device.sh, run without a device.
#
# The script's steps have two hard ordering constraints that a device would otherwise be the only
# way to discover: every operation on the app's data container needs the app installed, so the
# build and the install must precede the first `--domain-type appDataContainer`; and the model's
# checksum must be verified on the device before any suite runs against it.
#
# This drives `device.sh` under PIZCO_DRY_RUN, which traces every device and build command instead
# of issuing it, and asserts the order of that trace. It proves the *ordering*, and nothing else:
# the real device path — the copy, the on-device checksum launch, the two suites and the pull — has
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
if ! PIZCO_DRY_RUN=1 "$script" TESTUDID >"$trace" 2>&1; then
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
  if ((a == 0)); then
    fail "no line matching '$earlier' in the dry run"
  elif ((b == 0)); then
    fail "no line matching '$later' in the dry run"
  elif ((a >= b)); then
    fail "'$earlier' (line $a) must come before '$later' (line $b)"
  fi
}

# The build and the install, and the check that it worked, precede the first container operation.
require_before 'build-for-testing' 'domain-type appDataContainer'
require_before 'devicectl device install app' 'domain-type appDataContainer'
require_before 'build-for-testing' 'devicectl device install app'
require_before 'devicectl device install app' 'devicectl device info apps'

# The model is copied and verified before any suite is asked to use it.
require_before 'devicectl device copy to' 'pizco.checksum'
require_before 'pizco.checksum' 'only-testing:PizcoExampleDeviceUITests'
require_before 'pizco.checksum' 'only-testing:PizcoExampleDeviceTests'

# The suites run in the order the script documents, and the records are pulled last.
require_before 'only-testing:PizcoExampleDeviceUITests' 'only-testing:PizcoExampleDeviceTests'
require_before 'only-testing:PizcoExampleDeviceTests' 'devicectl device copy from'

# The records are copied out **before** the suite's verdict is turned into one: a failing run is
# exactly the run whose records need reading (R-204).
require_before 'devicectl device copy from' 'embedded gate'

# The engine gate reaches the runner only with the TEST_RUNNER_ prefix (R-188), and only for the
# embedded suite.
if ! grep -q 'TEST_RUNNER_PIZCO_EMBEDDED_MODEL' "$trace"; then
  fail "the embedded suite must be switched on with TEST_RUNNER_PIZCO_EMBEDDED_MODEL"
fi
if grep -E '^\+ .*(xcodebuild|devicectl)' "$trace" | grep -q ' PIZCO_EMBEDDED_MODEL='; then
  fail "an unprefixed PIZCO_EMBEDDED_MODEL never reaches the test process"
fi

# Every device command names this UDID; nothing addresses "the" device.
while IFS= read -r line; do
  case "$line" in
    *" devicectl list devices"*) ;;
    *"--device TESTUDID"*) ;;
    *) fail "a device command does not name the udid: $line" ;;
  esac
done < <(grep -E '^\+ .*devicectl' "$trace" || true)

# Every xcodebuild that talks to the device names it too.
while IFS= read -r line; do
  case "$line" in
    *"-destination id=TESTUDID"*) ;;
    *) fail "an xcodebuild invocation does not name the udid: $line" ;;
  esac
done < <(grep -E '^\+ xcodebuild ' "$trace" || true)

# A team identifier is the maintainer's, never the repository's: the script passes it to
# xcodebuild and the generated project must carry none.
if ! grep -q 'DEVELOPMENT_TEAM=' "$trace"; then
  fail "device.sh must pass DEVELOPMENT_TEAM to xcodebuild"
fi
if grep -qE '^\s*DEVELOPMENT_TEAM\s*:' "$here/../PizcoExample/project.yml"; then
  fail "project.yml must not name a signing team"
fi
if grep -q 'DEVELOPMENT_TEAM =' "$here/../PizcoExample/PizcoExample.xcodeproj/project.pbxproj"; then
  fail "the committed project must not carry a signing team"
fi

if ! grep -q 'DRY RUN: nothing above was executed' "$trace"; then
  fail "the dry run's record must say that nothing was executed"
fi

if ((failures > 0)); then
  echo "device.sh ordering: $failures check(s) failed" >&2
  exit 1
fi
echo "== device.sh ordering: build and install precede the container; the on-device checksum" \
  "precedes every suite; no team identifier is committed"
