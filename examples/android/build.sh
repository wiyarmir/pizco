#!/usr/bin/env bash
# Evidence run for the Android consumer (spec §5).
#
# Publishes pizco-core, pizco-model-http and pizco-model-llama (and pizco-testing and
# shared-domain, which the remote consumer :remote uses) into a fresh, build-local Maven
# repository, then builds and tests examples/android against that repository alone — no
# mavenLocal(), no included build — and prints the evidence record. Then checks the provenance of
# the remote consumer's downloaded Pizco files against that repository's manifest, as remote.sh does
# against a release (R-479). Run it from anywhere; it locates the repository itself.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"

# shellcheck source=emulator-guard.sh
source "$here/emulator-guard.sh"
# shellcheck source=death-gate.sh
source "$here/death-gate.sh"
# shellcheck source=class-counts.sh
source "$here/class-counts.sh"

echo "== emulator guard self-test"
"$here/tests/emulator-guard-test.sh"

echo "== death gate self-test"
"$here/tests/death-gate-test.sh"

# device.sh cannot run here — it needs a phone — but the one ordering its steps depend on can be
# checked without one, and is: install and `pm path` before the first `run-as`, checksum before
# every suite. See tests/device-ordering-test.sh for what this does and does not prove.
echo "== device.sh ordering self-test"
"$here/tests/device-ordering-test.sh"
"$here/tests/pull-attempts-test.sh"

# perf.sh, like device.sh, needs a phone; its gate, its summary and its order are checked here
# without one (P-14). See each test for what it does and does not prove.
echo "== perf gate, perf summary and perf.sh ordering self-tests"
"$root/examples/perf/tests/perf-gate-test.sh"
"$root/examples/perf/tests/perf-summary-test.sh"
"$here/tests/perf-ordering-test.sh"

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

# The device-subset diagnostic self-test (R-204): the whole attempt machinery over a scripted
# adapter that answers one scenario wrongly on purpose. It must run, on this emulator, on every
# build: it is what proves a wrong model answer still produces a complete, honestly graded record
# set while the suite passes. Skipping it would leave that claim untested.
require_diagnostic_executed() {
  local dir="$1" total skipped failed
  read -r total skipped failed <<<"$(class_counts DeviceSubsetDiagnosticTest "$dir")"
  if (( total == 0 )); then
    echo "the report under $dir holds no DeviceSubsetDiagnosticTest case; the record-honesty" \
      "regression did not run" >&2
    return 1
  fi
  if (( skipped > 0 || failed > 0 )); then
    echo "DeviceSubsetDiagnosticTest: $total cases, $skipped skipped, $failed failed" >&2
    return 1
  fi
  echo "== device-subset diagnostic self-test: $total case(s) executed, none skipped"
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

echo "== publishing pizco-core, pizco-model-http, pizco-model-llama, pizco-testing and shared-domain"
(cd "$root" && ./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo="$repo" -q)

# ---------------------------------------------------------------------------------------------
# Emulators (R-148).
#
# This script starts no emulator and kills none: the managed-device task owns that lifecycle. It
# only observes what adb can see and refuses to start when an emulator is already running on the
# very AVD Gradle Managed Devices needs, which GMD cannot survive. The classification lives in
# emulator-guard.sh, sourced at the top of this script, and is tested by
# tests/emulator-guard-test.sh, which this script's first step runs.
# ---------------------------------------------------------------------------------------------
adb="$(command -v adb || echo "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}/platform-tools/adb")"
if [[ -x "$adb" ]]; then
  check_emulator_conflict "$adb"
else
  echo "== no adb found at $adb; running emulators are not checked" >&2
fi

# The record below is read out of this run's reports, so this run must actually produce them.
# `--rerun` is a per-task option: it forces the two test tasks to execute even when Gradle would
# call them up to date or serve them from the build cache. verifyPizcoResolution needs no flag —
# its evidence-repository input is a fresh mktemp directory on every run. The grep afterwards is
# what makes the guarantee checkable rather than merely intended.
echo "== building and testing the consumer against the published artifacts"
log="$(mktemp)"
trap 'rm -rf "$repo" "$log"' EXIT
(cd "$here" && ./gradlew -PpizcoRepo="$repo" \
  ${live_properties[@]+"${live_properties[@]}"} \
  :app:verifyPizcoResolution \
  :app:testDebugUnitTest --rerun \
  :app:api34DebugAndroidTest --rerun \
  :deathtest:api34DebugAndroidTest --rerun \
  :remote:testDebugUnitTest --rerun \
  :remote:api34DebugAndroidTest --rerun \
  :app:assembleBenchmark :perf:assembleBenchmark \
  :sizeprobe:assembleBareBenchmark :sizeprobe:assemblePizcoBenchmark) | tee "$log"

# The death test runs on the *same* api34 managed device as the consumer subset (one AVD for the
# whole build, declared in build.gradle.kts), so Gradle runs the two suites in turn rather than
# starting a second emulator on the same AVD, which GMD cannot do (R-148).
# The remote consumer (:remote) shares that device too.
for task in :app:testDebugUnitTest :app:api34DebugAndroidTest :deathtest:api34DebugAndroidTest \
  :remote:testDebugUnitTest :remote:api34DebugAndroidTest; do
  if grep -qE "^> Task $task (UP-TO-DATE|FROM-CACHE|SKIPPED|NO-SOURCE)" "$log"; then
    echo "$task did not execute (Gradle reported it up to date, cached or skipped); the record" \
      "would describe an earlier run" >&2
    exit 1
  fi
  if ! grep -qE "^> Task $task\$" "$log"; then
    echo "$task does not appear in the Gradle output at all" >&2
    exit 1
  fi
done

# The benchmark build perf.sh installs (P-14, P-20): not debuggable, and its keep rules name each
# kept class rather than a package.
benchmark_apk="$here/app/build/outputs/apk/benchmark/app-benchmark.apk"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
aapt2="$(find "$sdk/build-tools" -name aapt2 -type f 2>/dev/null | sort -V | tail -1)"
if [[ -z "$aapt2" ]]; then
  echo "no aapt2 under $sdk/build-tools: the benchmark APK's debuggable flag cannot be checked" >&2
  exit 1
fi
if [[ "$("$aapt2" dump badging "$benchmark_apk" | grep -c "application-debuggable" || true)" != 0 ]]; then
  echo "$benchmark_apk is debuggable; the benchmark build must not be" >&2
  exit 1
fi
if grep -q 'es.wiyarmir.pizco.\*\*' "$here/app/proguard-benchmark.pro"; then
  echo "app/proguard-benchmark.pro keeps a whole package; P-20 keeps named classes only" >&2
  exit 1
fi
[[ -f "$here/perf/build/outputs/apk/benchmark/perf-benchmark.apk" ]] ||
  { echo "no perf-benchmark.apk after :perf:assembleBenchmark" >&2; exit 1; }
for r8 in seeds.txt configuration.txt; do
  [[ -s "$here/app/build/outputs/r8-benchmark/$r8" ]] ||
    { echo "R8 wrote no $r8 for the benchmark build; perf.sh copies it into the record" >&2; exit 1; }
done
# Every class and member the instrumentation reaches in the app survives R8, and R8 left no class
# extending a package-private one from another package (both fail only on a device).
python3 "$here/perf/boundary.py" check "$here/perf/build/outputs/apk/benchmark/perf-benchmark.apk" \
  "$benchmark_apk"
echo "== benchmark build: not debuggable, named keep rules, R8 seeds and configuration written"

# The size probes examples/size.sh measures (P-15): both flavors build, and their shared keep file
# holds no rule at all.
for flavor in bare pizco; do
  [[ -f "$here/sizeprobe/build/outputs/apk/$flavor/benchmark/sizeprobe-$flavor-benchmark-unsigned.apk" ]] ||
    { echo "no $flavor size-probe APK after the :sizeprobe assemble tasks" >&2; exit 1; }
done
if grep -qvE '^[[:space:]]*(#|$)' "$here/sizeprobe/proguard-sizeprobe.pro"; then
  echo "sizeprobe/proguard-sizeprobe.pro holds a rule; the size probes keep nothing of their own" >&2
  exit 1
fi
echo "== size probes: bare and pizco built, no keep rule of their own"

# The record-honesty regression is not optional and is not gated on anything: it runs on this
# emulator on every build.
require_diagnostic_executed "$live_results_dir"

# The remote consumer's two scripted cases must both have executed and passed on the device.
remote_results="$here/remote/build/outputs/androidTest-results/managedDevice"
require_remote_dinner_executed "$remote_results"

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
death_results="$here/deathtest/build/outputs/androidTest-results/managedDevice"
remote_unit_results="$here/remote/build/test-results/testDebugUnitTest"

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
python3 - "$unit_results" "$results" "$death_results" "$remote_unit_results" "$remote_results" <<'PY'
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
report("death test", os.path.join(sys.argv[3], "**", "TEST-*.xml"))
report("remote unit", os.path.join(sys.argv[4], "*.xml"))
report("remote instrumented", os.path.join(sys.argv[5], "**", "TEST-*.xml"))
PY
# Both death-test cases must have executed, with nothing skipped and nothing failed. The gate and
# its counter live in death-gate.sh so tests/death-gate-test.sh can drive them over the reports a
# real device never produces.
require_death_executed "$death_results"

read -r live_total live_skipped live_failed <<<"$(live_counts "$live_results_dir")"
if [[ -n "${PIZCO_LIVE:-}" ]]; then
  echo "live subset:         $live_model_label; $live_total cases," \
    "$((live_total - live_skipped - live_failed)) executed, $live_skipped skipped, $live_failed failed"
else
  echo "live subset:         not requested; $live_skipped of $live_total cases skipped," \
    "$live_failed failed (set PIZCO_LIVE=1 with PIZCO_LIVE_MODEL to run them)"
fi
echo "==============================================================================="

# ---------------------------------------------------------------------------------------------
# Provenance of the remote consumer (R-479).
#
# remote.sh checks every Pizco file the :remote consumer downloads from GitHub Packages against the
# release manifest with tools/release/verify-provenance.py. The same check runs here, before any
# tag, against this run's staging repository: its manifest from tools/release/manifest.py, the
# repository served on loopback HTTP (a file: repository is used in place and never reaches the
# Gradle cache the check walks; R-473, pre-flight F-5), and :remote's unit tests plus its
# instrumented test APK built with a fresh, empty Gradle user home, so the cache holds exactly the
# Android files Gradle downloads, under the names Gradle gives them.
# ---------------------------------------------------------------------------------------------
version="$(sed -n 's/^pizcoVersion=//p' "$root/gradle.properties")"
tmp="${RUNNER_TEMP:-${TMPDIR:-/tmp}}"
tmp="${tmp%/}"
prov_home="$(mktemp -d "$tmp/pizco-gradle-home.XXXXXX")"
prov_manifest="$(mktemp "$tmp/pizco-manifest.XXXXXX")"
prov_log="$(mktemp "$tmp/pizco-consumer-log.XXXXXX")"
server_pid=""
# The provenance run uses --no-daemon, so no daemon outlives it and writes into the home after it
# is removed.
cleanup() {
  [[ -z "$server_pid" ]] || kill "$server_pid" 2>/dev/null || true
  rm -rf "$repo" "$log" "$prov_home" "$prov_manifest" "$prov_log"
}
trap cleanup EXIT

echo
echo "== provenance: manifest of the staging repository for $version"
python3 "$root/tools/release/manifest.py" "$repo" "$version" "v$version" \
  "$(git -C "$root" rev-parse HEAD)" >"$prov_manifest"

port="$(python3 -c 'import socket; s = socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1]); s.close()')"
python3 -m http.server --bind 127.0.0.1 --directory "$repo" "$port" >/dev/null 2>&1 &
server_pid=$!
for _ in $(seq 1 50); do
  curl -sf -o /dev/null "http://127.0.0.1:$port/" && break
  sleep 0.1
done
curl -sf -o /dev/null "http://127.0.0.1:$port/" || { echo "staging server did not start" >&2; exit 1; }
echo "== provenance: staging repository served at http://127.0.0.1:$port"
echo "== provenance: fresh Gradle user home $prov_home"

"$here/gradlew" -p "$here" --gradle-user-home "$prov_home" --no-daemon \
  -PpizcoRepo="http://127.0.0.1:$port" \
  :remote:testDebugUnitTest --rerun \
  :remote:assembleDebugAndroidTest | tee "$prov_log"

if grep -qE "^> Task :remote:testDebugUnitTest (UP-TO-DATE|FROM-CACHE|SKIPPED|NO-SOURCE)" "$prov_log" ||
  ! grep -qE "^> Task :remote:testDebugUnitTest\$" "$prov_log"; then
  echo ":remote:testDebugUnitTest did not execute in the provenance run" >&2
  exit 1
fi

echo "== provenance against the staging manifest"
python3 "$root/tools/release/verify-provenance.py" --manifest "$prov_manifest" \
  --gradle-home "$prov_home" --version "$version" --require \
  pizco-core pizco-core-android pizco-model-http pizco-model-http-android \
  shared-domain shared-domain-android pizco-testing pizco-testing-android
