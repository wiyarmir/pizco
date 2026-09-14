#!/usr/bin/env bash
# Evidence run for the Android consumer (spec §5).
#
# Publishes pizco-core and pizco-model-http into a fresh, build-local Maven repository, then builds
# and tests examples/android against that repository alone — no mavenLocal(), no included build —
# and prints the evidence record. Run it from anywhere; it locates the repository itself.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"

# ---------------------------------------------------------------------------------------------
# Live subset (spec §4 item 14, §5 step 3).
#
# PIZCO_LIVE=1 forwards the endpoint and model to the instrumented run as Gradle properties, which
# app/build.gradle.kts turns into instrumentation arguments; without them LiveSubsetTest skips
# itself through Assume. A requested live run whose tests skipped is a run that did not happen, so
# the check below fails the script rather than letting the record claim one.
# ---------------------------------------------------------------------------------------------
live_results_dir="$here/app/build/outputs/androidTest-results/managedDevice"

# Prints "<live cases> <skipped> <failed>" from the managed device's JUnit XML under $1.
#
# It reads the <failure> text, not a <skipped> element, because AGP's managed-device report has
# none: an Assume-skipped test is written as a <testcase> carrying a <failure> holding the
# AssumptionViolatedException, while the UTP result the task's own outcome comes from records it as
# skipped, which is why such a run still passes. Only that text counts as a skip here: AGP writes
# an @Ignore'd case as an *empty* <failure>, and a live test quietly annotated @Ignore must fail
# this check rather than slip through it. This uses the same python3 ElementTree the record below
# already uses; a grep for "<skipped" would find nothing here.
live_counts() {
  python3 - "$1" <<'PY'
import glob, os, sys, xml.etree.ElementTree as ET

total = skipped = failed = 0
for path in glob.glob(os.path.join(sys.argv[1], "**", "TEST-*.xml"), recursive=True):
    for case in ET.parse(path).getroot().iter("testcase"):
        if "LiveSubsetTest" not in (case.get("classname") or ""):
            continue
        total += 1
        failure = case.find("failure")
        if failure is None:
            continue
        if "AssumptionViolatedException" in (failure.text or ""):
            skipped += 1
        else:
            failed += 1
print(total, skipped, failed)
PY
}

# Fails unless the live suite ran and every live case passed. Used only when PIZCO_LIVE is set.
require_live_executed() {
  local dir="$1" total skipped failed
  read -r total skipped failed <<<"$(live_counts "$dir")"
  if (( total == 0 )); then
    echo "PIZCO_LIVE was requested but the report under $dir holds no LiveSubsetTest case" >&2
    return 1
  fi
  if (( skipped > 0 )); then
    echo "PIZCO_LIVE was requested but $skipped of $total LiveSubsetTest cases were skipped;" \
      "the live subset did not run against a server" >&2
    return 1
  fi
  if (( failed > 0 )); then
    echo "PIZCO_LIVE was requested and $failed of $total LiveSubsetTest cases failed" >&2
    return 1
  fi
  echo "== live subset: $total cases executed, none skipped"
}

# Proof that the skipped-check path fails, without needing a server: the check runs against a
# fixture report in which the live suite skipped, and the script exits non-zero exactly as a real
# skipped live run would make it. Nothing is built and nothing is published.
if [[ -n "${PIZCO_LIVE_SKIP_CHECK_DRYRUN:-}" ]]; then
  fixture="$(mktemp -d)"
  trap 'rm -rf "$fixture"' EXIT
  cat >"$fixture/TEST-live.xml" <<'XML'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="live-fixture" tests="3" failures="2" skipped="0">
  <testcase name="theModelStreams" classname="es.wiyarmir.pizco.example.instrumented.LiveSubsetTest">
    <failure>org.junit.AssumptionViolatedException: the live subset needs instrumentation arguments
	at org.junit.Assume.assumeTrue(Assume.java:68)
</failure>
  </testcase>
  <testcase name="aRecreatedSession" classname="es.wiyarmir.pizco.example.instrumented.LiveSubsetTest">
    <failure>org.junit.AssumptionViolatedException: the live subset needs instrumentation arguments
	at org.junit.Assume.assumeTrue(Assume.java:68)
</failure>
  </testcase>
  <testcase name="item1" classname="es.wiyarmir.pizco.example.instrumented.ConsumerSubsetTest"/>
</testsuite>
XML
  echo "== dry run: the skipped-check against a fixture in which the live suite skipped"
  echo "   counts (total skipped failed): $(live_counts "$fixture")"
  if require_live_executed "$fixture"; then
    echo "the skipped-check passed a report in which every live case was skipped" >&2
    exit 1
  fi
  echo "== dry run: the check refused it, as it must; exiting 1"
  exit 1
fi

live_properties=()
live_model_label=""
if [[ -n "${PIZCO_LIVE:-}" ]]; then
  live_base_url="${PIZCO_LIVE_BASE_URL:-http://10.0.2.2:11434/v1}"
  if [[ -z "${PIZCO_LIVE_MODEL:-}" ]]; then
    echo "PIZCO_LIVE=1 needs PIZCO_LIVE_MODEL (PIZCO_LIVE_BASE_URL defaults to $live_base_url)" >&2
    exit 2
  fi
  live_properties+=("-PpizcoLiveBaseUrl=$live_base_url" "-PpizcoLiveModel=$PIZCO_LIVE_MODEL")
  # Never echoed, never a BuildConfig field: it travels as an instrumentation argument only (R-59).
  if [[ -n "${PIZCO_LIVE_API_KEY:-}" ]]; then
    live_properties+=("-PpizcoLiveApiKey=$PIZCO_LIVE_API_KEY")
  fi
  live_model_label="$PIZCO_LIVE_MODEL at $live_base_url"
  echo "== live subset requested: $live_model_label"
fi

repo="$(mktemp -d)"
trap 'rm -rf "$repo"' EXIT
echo "== evidence repository: $repo"

echo "== publishing pizco-core and pizco-model-http"
(cd "$root" && ./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo="$repo" -q)

# ---------------------------------------------------------------------------------------------
# Emulator ownership.
#
# A managed-device run needs the gradle-managed AVD to itself: a second instance of the same AVD
# makes GMD fail with "Running multiple emulators with the same AVD", which AGP reports as a
# misleading GPU-option error. This script therefore refuses to start when a gradle-managed (dev*)
# emulator is already running, rather than killing it — that emulator may belong to another run on
# a shared machine, and killing it would break that run. Set PIZCO_ALLOW_SHARED_EMULATOR to opt out
# of the refusal and take the risk knowingly.
#
# Cleanup afterwards is scoped by *ownership*, not by name: a serial that appeared during this run
# is this run's, and is killed whether or not it can say which AVD it is. Every serial observed
# before the run is recorded first and is never touched, on success or on failure.
# ---------------------------------------------------------------------------------------------
adb="$(command -v adb || echo "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}/platform-tools/adb")"
have_adb=0
if [[ -x "$adb" ]]; then have_adb=1; fi
pre_existing_serials=""

# The serials adb currently lists, one per line.
emulator_serials() {
  "$adb" devices | awk '/^emulator-[0-9]+[[:space:]]/ { print $1 }'
}

# The AVD name behind a serial, or "" when the emulator will not say.
#
# `emu avd name` is asked second, not first: an emulator that is booting or shutting down accepts
# the console connection and answers nothing, which is how this run's own device was once recorded
# as "unknown AVD; not gradle-managed" — a classification that would have left a leaked emulator
# behind. `ro.boot.qemu.avd_name` is set by the emulator itself at boot and survives both windows.
avd_name() {
  local name
  # `|| true`: a device that is offline or vanished between listing and query "will not name
  # itself"; under `pipefail` a failing adb must not abort the run from inside this function.
  name="$({ "$adb" -s "$1" shell getprop ro.boot.qemu.avd_name 2>/dev/null || true; } | head -n 1 | tr -d '\r')"
  if [[ -z "$name" ]]; then
    name="$({ "$adb" -s "$1" emu avd name 2>/dev/null || true; } | head -n 1 | tr -d '\r')"
  fi
  # `emu avd name` prints the name and then "OK"; a bare "OK" is an empty answer.
  if [[ "$name" == "OK" ]]; then name=""; fi
  echo "$name"
}

# Kills every emulator that was not running before this script started — this run started it, so
# this run ends it, named or not. Called on the way out, success or failure, and safe to call twice.
kill_owned_emulators() {
  (( have_adb )) || return 0
  echo "== emulators started by this run"
  local serial name killed=0
  for serial in $(emulator_serials); do
    case $'\n'"$pre_existing_serials"$'\n' in
      *$'\n'"$serial"$'\n'*)
        echo "   leaving $serial (it was running before this run)"
        continue
        ;;
    esac
    name="$(avd_name "$serial")"
    echo "   killing $serial (${name:-unnamed}, started by this run)"
    "$adb" -s "$serial" emu kill >/dev/null 2>&1 || true
    killed=1
  done
  (( killed )) || echo "   none left running"
}

if (( have_adb )); then
  echo "== emulators already running before this run"
  pre_existing_serials="$(emulator_serials)"
  shared=""
  if [[ -n "$pre_existing_serials" ]]; then
    while read -r serial; do
      name="$(avd_name "$serial")"
      echo "   $serial (${name:-unnamed})"
      # An emulator that will not name itself is treated as a conflict: it may be a gradle-managed
      # one mid-boot, and GMD would then fail on the AVD this run needs.
      case "$name" in dev* | "") shared="$shared $serial" ;; esac
    done <<<"$pre_existing_serials"
  else
    echo "   none"
  fi
  if [[ -n "$shared" && -z "${PIZCO_ALLOW_SHARED_EMULATOR:-}" ]]; then
    echo "a gradle-managed or unnameable emulator is already running ($shared): GMD refuses to" \
      "start a second instance of the same AVD, and it is not this run's to kill. Stop it, or set" \
      "PIZCO_ALLOW_SHARED_EMULATOR=1 to run anyway" >&2
    exit 1
  fi
else
  echo "== no adb found at $adb; emulator ownership is not checked" >&2
fi

# The record below is read out of this run's reports, so this run must actually produce them.
# `--rerun` is a per-task option: it forces the two test tasks to execute even when Gradle would
# call them up to date or serve them from the build cache. verifyPizcoResolution needs no flag —
# its evidence-repository input is a fresh mktemp directory on every run. The grep afterwards is
# what makes the guarantee checkable rather than merely intended.
echo "== building and testing the consumer against the published artifacts"
log="$(mktemp)"
trap 'kill_owned_emulators; rm -rf "$repo" "$log"' EXIT
(cd "$here" && ./gradlew -PpizcoRepo="$repo" \
  ${live_properties[@]+"${live_properties[@]}"} \
  :app:verifyPizcoResolution \
  :app:testDebugUnitTest --rerun \
  :app:api34DebugAndroidTest --rerun) | tee "$log"

for task in testDebugUnitTest api34DebugAndroidTest; do
  if grep -qE "^> Task :app:$task (UP-TO-DATE|FROM-CACHE|SKIPPED|NO-SOURCE)" "$log"; then
    echo "$task did not execute (Gradle reported it up to date, cached or skipped); the record" \
      "would describe an earlier run" >&2
    exit 1
  fi
  if ! grep -qE "^> Task :app:$task\$" "$log"; then
    echo "$task does not appear in the Gradle output at all" >&2
    exit 1
  fi
done

# A requested live run must actually have run: the report is the only evidence of that.
if [[ -n "${PIZCO_LIVE:-}" ]]; then
  require_live_executed "$live_results_dir"
fi

# ---------------------------------------------------------------------------------------------
# The record.
# ---------------------------------------------------------------------------------------------
resolution="$here/app/build/pizco-resolution.txt"
results="$here/app/build/outputs/androidTest-results/managedDevice"
unit_results="$here/app/build/test-results/testDebugUnitTest"

echo
echo "=============================== evidence record ==============================="
echo "revision:            $(cd "$root" && git rev-parse HEAD)"
echo "working tree:        $(cd "$root" && { git diff --quiet && git diff --cached --quiet && echo clean || echo dirty; })"
echo
echo "resolved coordinates (from ${resolution#"$root"/}):"
sed 's/^/  /' "$resolution"
echo

# The emulator the instrumented run actually used: its name and serial come from the managed
# device's own report, and the image it booted from that AVD's configuration.
device_info="$(find "$results" -name device-info.pb -print -quit)"
if [[ -z "$device_info" || ! -s "$device_info" ]]; then
  echo "no device-info.pb under $results: the emulator identity cannot be recorded" >&2
  exit 1
fi
avd="$(strings "$device_info" | head -n 1)"
serial="$(strings "$device_info" | grep -m 1 -oE 'emulator-[0-9]+' || echo unknown)"
if [[ -z "$avd" ]]; then
  echo "device-info.pb at $device_info names no AVD" >&2
  exit 1
fi
avd_config="${ANDROID_AVD_HOME:-$HOME/.android/avd}/gradle-managed/$avd.avd/config.ini"
echo "emulator:            $avd ($serial)"
if [[ -f "$avd_config" ]]; then
  echo "  api level:         $(sed -n 's/^target *= *android-//p' "$avd_config")"
  echo "  abi:               $(sed -n 's/^abi.type *= *//p' "$avd_config")"
  echo "  system image:      $(sed -n 's/^image.sysdir.1 *= *//p' "$avd_config")"
else
  echo "  (no AVD configuration at $avd_config)"
fi
echo

echo "test counts per suite:"
python3 - "$unit_results" "$results" <<'PY'
import sys, glob, os, xml.etree.ElementTree as ET

# Counted per <testcase>, not from the <testsuite> attributes, because AGP's managed-device report
# has no <skipped> element at all: it writes an Assume-skipped case as a <failure> carrying the
# AssumptionViolatedException, while the UTP result the task's outcome comes from records it as
# skipped. Reading the attributes would report the live subset as four failures in a run that
# passed. Only that text is a skip; an empty <failure> (AGP's shape for @Ignore) is counted as a
# failure, so nothing is silently ignored.
def counts(suite):
    executed = skipped = failed = errored = 0
    for case in suite.iter("testcase"):
        error = case.find("error")
        failure = case.find("failure")
        if error is not None:
            errored += 1
        elif failure is None and case.find("skipped") is None:
            executed += 1
        elif case.find("skipped") is not None:
            skipped += 1
        elif "AssumptionViolatedException" in (failure.text or ""):
            skipped += 1
        else:
            failed += 1
    return executed, skipped, failed, errored

def report(label, pattern):
    files = sorted(glob.glob(pattern, recursive=True))
    if not files:
        print(f"  {label}: no JUnit XML found at {pattern}")
        return
    for path in files:
        root = ET.parse(path).getroot()
        suites = [root] if root.tag == "testsuite" else list(root.iter("testsuite"))
        for suite in suites:
            executed, skipped, failed, errored = counts(suite)
            print(
                f"  {label}: {suite.get('name') or os.path.basename(path)}: "
                f"executed {executed}, skipped {skipped}, "
                f"failures {failed}, errors {errored}"
            )

report("unit", os.path.join(sys.argv[1], "*.xml"))
report("instrumented", os.path.join(sys.argv[2], "**", "TEST-*.xml"))
PY
read -r live_total live_skipped live_failed <<<"$(live_counts "$live_results_dir")"
if [[ -n "${PIZCO_LIVE:-}" ]]; then
  echo "live subset:         $live_model_label; $live_total cases," \
    "$((live_total - live_skipped - live_failed)) executed, $live_skipped skipped, $live_failed failed"
else
  echo "live subset:         not requested; $live_skipped of $live_total cases skipped," \
    "$live_failed failed (set PIZCO_LIVE=1 with PIZCO_LIVE_MODEL to run them)"
fi
echo "==============================================================================="
