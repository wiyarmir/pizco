#!/usr/bin/env bash
# Drives examples/android/emulator-guard.sh against a fake adb (R-148).
#
# The guard's whole job is a classification — which visible emulator, if any, blocks this run — and
# the defect it was written for was invisible to every real run: a personal AVD that came up while
# the build was in flight was killed by the previous ownership-by-enumeration logic. That needs a
# scripted adb to reproduce, so this test supplies one: a script on PATH that answers `devices`,
# `shell getprop ro.boot.qemu.avd_name` and `emu avd name` from a small table, and records every
# invocation so the test can assert that no `emu kill` was ever issued.
#
# It runs in under a second and `build.sh` runs it first, so CI exercises it on every evidence run.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../emulator-guard.sh
source "$here/../emulator-guard.sh"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
calls="$work/adb-calls"
: >"$calls"

# The fake adb. `FAKE_ADB_TABLE` holds one "serial|getprop answer|emu avd name answer" row per line;
# an empty field means the emulator answers nothing to that query, which is what a booting or
# shutting-down device does.
cat >"$work/adb" <<'FAKE'
#!/usr/bin/env bash
set -euo pipefail
echo "$*" >>"$FAKE_ADB_CALLS"
row_for() {
  while IFS='|' read -r serial getprop emuname; do
    [[ "$serial" == "$1" ]] || continue
    printf '%s|%s\n' "$getprop" "$emuname"
    return 0
  done <<<"$FAKE_ADB_TABLE"
  return 1
}
case "$1" in
  devices)
    echo "List of devices attached"
    while IFS='|' read -r serial _ _; do
      if [[ -n "$serial" ]]; then printf '%s\tdevice\n' "$serial"; fi
    done <<<"$FAKE_ADB_TABLE"
    ;;
  -s)
    serial="$2"
    shift 2
    IFS='|' read -r getprop emuname <<<"$(row_for "$serial")"
    case "$*" in
      "shell getprop ro.boot.qemu.avd_name")
        # A real adb prints an empty line for an unset property, and CRLF from the device shell.
        printf '%s\r\n' "$getprop"
        ;;
      "emu avd name")
        if [[ -n "$emuname" ]]; then printf '%s\r\n' "$emuname"; fi
        printf 'OK\r\n'
        ;;
      "emu kill") echo "killed $serial" ;;
      *)
        echo "fake adb: unexpected command: $*" >&2
        exit 2
        ;;
    esac
    ;;
  *)
    echo "fake adb: unexpected command: $*" >&2
    exit 2
    ;;
esac
FAKE
chmod +x "$work/adb"
PATH="$work:$PATH"
export FAKE_ADB_CALLS="$calls"

failures=0

# Runs the guard over $1 (the device table) and checks its exit code against $2; $3 names the case.
# The guard's output is captured so a passing run stays quiet and a failing one can be read.
run_case() {
  local table="$1" expected="$2" label="$3"
  : >"$calls"
  local out status=0
  out="$(FAKE_ADB_TABLE="$table" check_emulator_conflict "$work/adb" 2>&1)" || status=$?
  if ((status != expected)); then
    echo "FAIL $label: expected exit $expected, got $status"
    echo "$out" | sed 's/^/    /'
    failures=$((failures + 1))
    return 0
  fi
  # No case in this suite may kill anything: the guard kills nothing, ever.
  if grep -q 'emu kill' "$calls"; then
    echo "FAIL $label: the guard issued an emu kill"
    sed 's/^/    /' "$calls"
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

# (a) The reviewer's reproduction, as far as a pre-Gradle guard can represent it: a pre-existing
# emulator plus a personal Android Studio AVD, both present at check time (the guard runs only
# before Gradle, so "appeared mid-run" is no longer a reachable case — nothing runs later that
# could kill anything). Both are observed; neither is a conflict; nothing is killed.
run_case 'emulator-5554|Pixel_7_API_35|Pixel_7_API_35
emulator-5556|Personal_Android_Studio_AVD|Personal_Android_Studio_AVD' 0 \
  "an unrelated pre-existing emulator and a personal AVD are observed and left alone"
expect_output "emulator-5554 (Pixel_7_API_35)"
expect_output "emulator-5556 (Personal_Android_Studio_AVD)"

# (b) The one conflict GMD cannot survive: this configuration's own AVD is already running.
run_case 'emulator-5554|dev34_default_arm64-v8a_Pixel_6|dev34_default_arm64-v8a_Pixel_6' 1 \
  "an emulator on this run's own AVD is refused"
expect_output "an emulator is already running on dev34_default_arm64-v8a_Pixel_6"
expect_output "This script does not kill emulators"

# (c) The same conflict, waved past knowingly.
PIZCO_ALLOW_SHARED_EMULATOR=1 \
  run_case 'emulator-5554|dev34_default_arm64-v8a_Pixel_6|dev34_default_arm64-v8a_Pixel_6' 0 \
  "PIZCO_ALLOW_SHARED_EMULATOR proceeds and leaves the conflict to GMD"
expect_output "PIZCO_ALLOW_SHARED_EMULATOR is set"

# (d) An emulator that answers neither query — booting, shutting down, or offline. It cannot be
# shown to be on this AVD, so it is observed as unnamed and refuses nothing.
run_case 'emulator-5554||' 0 "an unnameable emulator is observed, not refused"
expect_output "emulator-5554 (unnamed)"

# No emulator at all: the ordinary CI case.
run_case '' 0 "no emulator visible"
expect_output "none"

if ((failures > 0)); then
  echo "$failures emulator-guard case(s) failed" >&2
  exit 1
fi
echo "== emulator guard: all cases passed"
