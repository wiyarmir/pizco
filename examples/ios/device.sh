#!/usr/bin/env bash
# Physical-device run for the iOS consumer (design §4.3, §5, §6.3).
#
#     DEVELOPMENT_TEAM=XXXXXXXXXX examples/ios/device.sh <udid>
#
# Everything here is addressed to one device, by UDID, with `--device`: this script never talks to
# "the" device, because a workstation with a simulator booted would otherwise silently produce
# simulator evidence under a physical-device label.
#
# What it does, in order:
#   1. checks the UDID is a real, paired device, records what it is, and refuses an evidence
#      directory that already holds files — before anything is built or installed;
#   2. builds the **device** scheme for testing — `PizcoExampleDevice`, the app target that links
#      `PizcoLlama` — and installs it; nothing below may run before this, because every file
#      operation on the app's container goes through `devicectl --domain-type appDataContainer`,
#      which needs the app installed;
#   3. copies the pinned GGUF into the container and verifies its SHA-256 **on the device**,
#      through the debug-only `-pizco.checksum <path>` launch, which is the only thing that can
#      read inside the container;
#   4. runs the XCUITest death cases on that device (design §5, label below);
#   5. runs the embedded subset with `TEST_RUNNER_PIZCO_EMBEDDED_MODEL` set, so it actually runs —
#      **without `set -e` killing the script on a failing suite**, because the records are the
#      evidence and they must be copied out whatever the suite's verdict was (R-204);
#   6. copies the DeviceAttempt records out into docs/evidence/<date>-<device>-<label>/;
#   7. only then applies the gate: a requested embedded run whose suite skipped is a run that did
#      not happen (R-136), and a harness failure fails this script — a model-quality miss does not,
#      it is counted in the summary below.
#
# Label for the death-test evidence this produces: "XCUITest termination and relaunch on <device>",
# where <device> is the marketing name `devicectl device info details` reports for the UDID (for
# example "iPhone 13 mini"), never a name written into this script.
#
# Environment:
#   DEVELOPMENT_TEAM      the signing team; required, and never committed to this repository
#   PIZCO_MODEL_DIR       where the GGUF lives (default ~/models)
#   PIZCO_RUN_LABEL       names this run inside the evidence directory (default run1). Every run of
#                         this script on one device on one day would otherwise copy into the same
#                         docs/evidence/<date>-<device>/ and overwrite the records already there,
#                         including a maintainer's own (R-213, R-217): the label keeps each run's
#                         records apart, and a directory that already holds files is refused rather
#                         than merged into.
#   PIZCO_EMBEDDED_MODE   narrows the embedded matrix to one mode
#   PIZCO_SCENARIOS       narrows the embedded matrix to named scenarios
#   PIZCO_DRY_RUN         trace every device and build command instead of running it, and answer
#                         each read-back with a fixture. Nothing touches a device. It exists so the
#                         *order* of the steps above is checkable without one:
#                         tests/device-ordering-test.sh asserts it.
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "usage: ${BASH_SOURCE[0]##*/} <device udid>" >&2
  exit 2
fi
udid="$1"

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
project="$here/PizcoExample"
scheme="PizcoExampleDevice"
derived="$project/.build/xcodebuild-device"
app_id="es.wiyarmir.pizco.example"

dry_run() { [[ -n "${PIZCO_DRY_RUN:-}" ]]; }

# Every device and build command this script issues goes through one of these two, so a dry run
# traces all of them and performs none. The trace goes to stderr, because a read-back's *value* is
# what its caller captures on stdout.
trace() { echo "+ $*" >&2; }

act() {
  if dry_run; then trace "$@"; else "$@"; fi
}

read_back() {
  local fixture="$1"
  shift
  if dry_run; then
    trace "$@"
    echo "$fixture"
  else
    "$@"
  fi
}

if dry_run; then
  team="${DEVELOPMENT_TEAM:-DRYRUNTEAM}"
else
  : "${DEVELOPMENT_TEAM:?set DEVELOPMENT_TEAM to the signing team; it is never committed}"
  team="$DEVELOPMENT_TEAM"
fi

# ---------------------------------------------------------------------------------------------
# 1. The device
# ---------------------------------------------------------------------------------------------
devices="$(read_back "$udid  iPhone 13 mini  iOS 18.2" xcrun devicectl list devices)"
if ! grep -q "$udid" <<<"$devices"; then
  echo "devicectl does not list $udid as a paired device" >&2
  exit 1
fi
device_line="$(grep -m1 "$udid" <<<"$devices")"
# The device's own answer names it: the marketing name for the label and the evidence directory, the
# model identifier beside it in the record.
details="$(read_back '{"result":{"hardwareProperties":{"marketingName":"iPhone 13 mini","productType":"iPhone14,4"}}}' \
  xcrun devicectl device info details --device "$udid" --quiet --json-output /dev/stdout)"
IFS=$'\t' read -r device_name device_model_id <<<"$(python3 -c '
import json, sys
hardware = json.load(sys.stdin)["result"]["hardwareProperties"]
print(hardware["marketingName"] + "\t" + hardware["productType"])' <<<"$details")"
if [[ -z "$device_name" || -z "$device_model_id" ]]; then
  echo "devicectl reported no marketing name or model identifier for $udid" >&2
  exit 1
fi
echo "== device: $udid — $device_name ($device_model_id) — $device_line"

# One run's records never land on another's. A directory that already holds files belongs to a run
# that already happened — possibly the maintainer's own, which no agent run may touch (R-213) — so
# this refuses rather than merges, and the operator names the run with PIZCO_RUN_LABEL. It is
# checked here, before the build, the install and the suites, so a mislabelled run costs seconds
# rather than the whole matrix (R-217, R-239).
slug="$(echo "$device_name" | tr '[:upper:] ' '[:lower:]-')"
label="${PIZCO_RUN_LABEL:-run1}"
evidence="$root/docs/evidence/$(date +%Y-%m-%d)-$slug-$label"
# The same predicate examples/android/device.sh and pull-attempts.sh apply (R-232).
if [[ -d "$evidence" ]] && [[ -n "$(find "$evidence" -mindepth 1 -print -quit)" ]]; then
  echo "${evidence#"$root"/} already holds files: it is another run's evidence, and copying into" \
    "it would overwrite records by name. Set PIZCO_RUN_LABEL to name this run." >&2
  exit 1
fi
echo "== this run's records will go to ${evidence#"$root"/}"

# ---------------------------------------------------------------------------------------------
# 2. The app, before anything that needs the container
# ---------------------------------------------------------------------------------------------
echo "== xcodegen"
act env -u DEVELOPMENT_TEAM sh -c "cd '$project' && xcodegen generate --quiet"

echo "== building $scheme for testing on $udid"
# SWIFT_TREAT_WARNINGS_AS_ERRORS=YES, as build.sh's simulator scheme has always had it: the device
# target is held to the same bar, so a warning cannot reach a device run that only this script
# performs and that nothing else compiles (R-221).
act xcodebuild build-for-testing \
  -project "$project/PizcoExample.xcodeproj" \
  -scheme "$scheme" \
  -destination "id=$udid" \
  -derivedDataPath "$derived" \
  SWIFT_TREAT_WARNINGS_AS_ERRORS=YES \
  DEVELOPMENT_TEAM="$team"

app_bundle="$derived/Build/Products/Debug-iphoneos/PizcoExampleDevice.app"
if ! dry_run; then python3 "$here/tests/kotlin-linkage-check.py" "$app_bundle"; fi
echo "== installing $app_bundle"
act xcrun devicectl device install app --device "$udid" "$app_bundle"

installed="$(read_back "$app_id" xcrun devicectl device info apps --device "$udid" \
  --bundle-id "$app_id")"
if ! grep -q "$app_id" <<<"$installed"; then
  echo "devicectl found no installed $app_id on $udid after the install" >&2
  exit 1
fi
echo "   installed: $app_id"

# ---------------------------------------------------------------------------------------------
# 3. The model, and its checksum on the device
# ---------------------------------------------------------------------------------------------
pinned="$root/pizco-model-llama/pinned.properties"
model_file="$(sed -n 's/^modelFile=//p' "$pinned")"
model_sha="$(sed -n 's/^modelSha256=//p' "$pinned")"
local_model="${PIZCO_MODEL_DIR:-$HOME/models}/$model_file"
if [[ ! -f "$local_model" ]] && ! dry_run; then
  echo "no model at $local_model (set PIZCO_MODEL_DIR to where $model_file lives)" >&2
  exit 1
fi

echo "== copying $model_file into the app container on $udid"
act xcrun devicectl device copy to --device "$udid" \
  --domain-type appDataContainer --domain-identifier "$app_id" \
  --source "$local_model" --destination "Documents/$model_file"

# The container is unreadable from the host, so the app is asked instead: a debug-only launch that
# hashes the file it was handed, prints the digest and exits (R-192).
echo "== verifying the model's SHA-256 on the device"
checksum_output="$(read_back "pizco.checksum $model_sha /var/mobile/Containers/.../$model_file" \
  xcrun devicectl device process launch --device "$udid" --console --terminate-existing \
  "$app_id" -pizco.checksum "$model_file")"
device_sha="$(grep -m1 '^pizco.checksum ' <<<"$checksum_output" | awk '{print $2}')"
if [[ "$device_sha" != "$model_sha" ]]; then
  echo "the model on $udid has sha256 ${device_sha:-nothing}; $pinned pins $model_sha" >&2
  exit 1
fi
echo "   $device_sha matches pinned.properties"

# ---------------------------------------------------------------------------------------------
# 4-5. The suites, all on this device
# ---------------------------------------------------------------------------------------------
results="$derived/results"
rm -rf "$results" 2>/dev/null || true

echo "== process-death test on $device_name ($udid)"
act xcodebuild test-without-building \
  -project "$project/PizcoExample.xcodeproj" \
  -scheme "$scheme" \
  -destination "id=$udid" \
  -derivedDataPath "$derived" \
  -resultBundlePath "$results-death.xcresult" \
  -only-testing:PizcoExampleDeviceUITests \
  DEVELOPMENT_TEAM="$team"

# `xcodebuild` does not hand the test process its own environment: a variable reaches the runner
# only when it is prefixed `TEST_RUNNER_`, which Xcode strips before launching (R-188). That is how
# the env-gated embedded suite is switched on from a shell.
# `set +e` around the invocation, deliberately: the DeviceAttempt records are what this run exists
# to produce, and a suite that failed is exactly the run whose records need reading. They are copied
# out below, and only then is this status turned into a verdict (R-204).
echo "== embedded device subset on $udid"
set +e
act env \
  TEST_RUNNER_PIZCO_EMBEDDED_MODEL="$model_file" \
  ${PIZCO_EMBEDDED_MODE:+TEST_RUNNER_PIZCO_EMBEDDED_MODE="$PIZCO_EMBEDDED_MODE"} \
  ${PIZCO_SCENARIOS:+TEST_RUNNER_PIZCO_SCENARIOS="$PIZCO_SCENARIOS"} \
  xcodebuild test-without-building \
  -project "$project/PizcoExample.xcodeproj" \
  -scheme "$scheme" \
  -destination "id=$udid" \
  -derivedDataPath "$derived" \
  -resultBundlePath "$results-embedded.xcresult" \
  -only-testing:PizcoExampleDeviceTests \
  DEVELOPMENT_TEAM="$team"
embedded_status=$?
set -e

# ---------------------------------------------------------------------------------------------
# 6. The records
# ---------------------------------------------------------------------------------------------
echo "== copying DeviceAttempt records into ${evidence#"$root"/}"
if ! dry_run; then
  mkdir -p "$evidence"
  xcrun devicectl device copy from --device "$udid" \
    --domain-type appDataContainer --domain-identifier "$app_id" \
    --source "Documents/attempts" --destination "$evidence"
  pulled="$(find "$evidence" -name '*.json' | wc -l | tr -d ' ')"
else
  trace xcrun devicectl device copy from --device "$udid" \
    --domain-type appDataContainer --domain-identifier "$app_id" \
    --source "Documents/attempts" --destination "$evidence"
  pulled=0
fi

# ---------------------------------------------------------------------------------------------
# 7. The gate, after the records are safely on disk
# ---------------------------------------------------------------------------------------------
# R-136 semantics: an embedded run was *requested* with a verified model, so a skipped suite is a
# failure of this script rather than a quiet pass. R-204 semantics: the suite itself fails only for
# harness, recovery and cancellation-contract failures; a model-quality miss is recorded as
# `outcome: failed` and counted below, never here.

# The outcome counts of the records this run actually produced, and every model-quality miss they
# name. This is the summary design §6.3 asks for, and it is printed whatever the gate decides.
outcome_counts() {
  python3 - "$1" <<'PYOUTCOMES'
import glob, json, os, sys
from collections import Counter

tally = Counter()
misses = []
for path in sorted(glob.glob(os.path.join(sys.argv[1], "**", "*.json"), recursive=True)):
    try:
        record = json.load(open(path))
    except Exception as error:  # a record that will not parse is itself worth saying out loud
        tally["unreadable"] += 1
        misses.append(f"{os.path.basename(path)}: {error}")
        continue
    tally[record.get("outcome", "unknown")] += 1
    harness = record.get("harnessFailures", [])
    for failure in record.get("failures", []):
        if failure not in harness:
            name = f"{record.get('scenario')}/{record.get('mode')}/{record.get('repeat')}"
            misses.append(f"{name}: {failure}")
print(" ".join(f"{name} {count}" for name, count in sorted(tally.items())) or "no records")
for line in misses:
    print("model-quality miss:", line)
PYOUTCOMES
}

echo "== embedded gate: applied after the records were copied out, never before (R-204)"
if ! dry_run; then
  summary="$(xcrun xcresulttool get test-results summary --path "$results-embedded.xcresult" \
    --format json)"
  read -r embedded_total embedded_skipped embedded_failed <<<"$(
    python3 -c 'import json,sys; s=json.load(sys.stdin); print(s.get("totalTestCount",0), s.get("skippedTests",0), s.get("failedTests",0))' <<<"$summary"
  )"
  if ((embedded_total == 0 || embedded_skipped > 0)); then
    echo "the embedded subset was requested with a verified model on $udid, but the report holds" \
      "$embedded_total cases and $embedded_skipped skipped" >&2
    exit 1
  fi
  if ((embedded_failed > 0 || embedded_status != 0)); then
    echo "the embedded subset reported a harness failure ($embedded_failed failed cases," \
      "xcodebuild exit $embedded_status); the records copied into ${evidence#"$root"/} say what" \
      "happened" >&2
    exit 1
  fi
  echo "== embedded subset: $embedded_total cases executed, none skipped, no harness failure"
fi

echo
echo "=========================== device evidence record ============================"
echo "revision:            $(cd "$root" && git rev-parse HEAD)"
echo "working tree:        $(cd "$root" && { git diff --quiet && git diff --cached --quiet && echo clean || echo dirty; })"
echo "device:              $udid — $device_name ($device_model_id) — $device_line"
echo "installed bundle:    $app_id (PizcoExampleDevice, links PizcoLlama)"
echo "model:               $model_file, sha256 $device_sha (verified on device), at Documents/$model_file"
echo "xcode:               $(xcodebuild -version | head -1)"
echo "death test:          'XCUITest termination and relaunch on $device_name'"
if dry_run; then
  echo "DRY RUN: nothing above was executed and no evidence was produced"
else
  for bundle in "$results-death.xcresult" "$results-embedded.xcresult"; do
    [ -d "$bundle" ] || continue
    echo "  $(basename "$bundle"): $(xcrun xcresulttool get test-results summary --path "$bundle" \
      --format json | python3 -c 'import json,sys; s=json.load(sys.stdin); print("executed", s.get("totalTestCount",0), "passed", s.get("passedTests",0), "skipped", s.get("skippedTests",0), "failed", s.get("failedTests",0))')"
  done
  echo "attempt records:     $pulled copied into ${evidence#"$root"/}"
  echo "attempt outcomes:"
  outcome_counts "$evidence" | sed 's/^/  /'
fi
echo "==============================================================================="
