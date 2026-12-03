#!/usr/bin/env bash
# Registry mode for the Android remote consumer: usage remote.sh <version> <manifest>
#
# Resolves Pizco <version> from GitHub Packages alone (settings.gradle.kts, -PpizcoRemote=true),
# with credentials from PIZCO_PACKAGES_USER/PIZCO_PACKAGES_TOKEN, falling back to
# GITHUB_ACTOR/GITHUB_TOKEN, and runs :remote's unit tests and its instrumented tests on the api34
# managed device with a fresh, empty Gradle user home, so every Pizco file the build uses is
# downloaded during this run. Then checks every downloaded Pizco file against <manifest>, the
# release's manifest, with tools/release/verify-provenance.py.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"

if (($# != 2)); then
  echo "usage: remote.sh <version> <manifest>" >&2
  exit 2
fi
version="$1"
manifest="$(cd "$(dirname "$2")" 2>/dev/null && pwd)/$(basename "$2")" || true
if [[ ! -f "$manifest" ]]; then
  echo "remote.sh: no manifest at $2" >&2
  exit 2
fi
if [[ -z "${PIZCO_PACKAGES_USER:-}" || -z "${PIZCO_PACKAGES_TOKEN:-}" ]] &&
  [[ -z "${GITHUB_ACTOR:-}" || -z "${GITHUB_TOKEN:-}" ]]; then
  echo "remote.sh: set PIZCO_PACKAGES_USER and PIZCO_PACKAGES_TOKEN (or GITHUB_ACTOR and" \
    "GITHUB_TOKEN) to read GitHub Packages" >&2
  exit 2
fi

# The same refusal build.sh makes: an emulator already running on the managed device's AVD is a
# conflict Gradle Managed Devices cannot survive (R-148). Nothing is started or killed here.
# shellcheck source=emulator-guard.sh
source "$here/emulator-guard.sh"
# shellcheck source=class-counts.sh
source "$here/class-counts.sh"
adb="$(command -v adb || echo "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}/platform-tools/adb")"
if [[ -x "$adb" ]]; then
  check_emulator_conflict "$adb"
else
  echo "== no adb found at $adb; running emulators are not checked" >&2
fi

tmp="${RUNNER_TEMP:-${TMPDIR:-/tmp}}"
tmp="${tmp%/}"
home="$(mktemp -d "$tmp/pizco-gradle-home.XXXXXX")"
log="$(mktemp "$tmp/pizco-consumer-log.XXXXXX")"
# Stops the daemon this run started in the throwaway home, waits (up to 30 s) for it to exit, since
# a stopping daemon still writes into the home, then removes the home and the log.
cleanup() {
  "$here/gradlew" -p "$here" --gradle-user-home "$home" --stop -q >/dev/null 2>&1 || true
  for _ in $(seq 1 60); do
    pgrep -f "$home" >/dev/null || break
    sleep 0.5
  done
  rm -rf "$home" "$log"
}
trap cleanup EXIT
echo "== consumer: fresh Gradle user home $home"

# --no-configuration-cache: the settings read the package credentials in this mode, and a cache
# entry would store them in this directory on the persistent runner (R-476).
"$here/gradlew" -p "$here" --gradle-user-home "$home" --no-configuration-cache \
  -PpizcoRemote=true -PpizcoVersion="$version" \
  :remote:testDebugUnitTest --rerun \
  :remote:api34DebugAndroidTest --rerun | tee "$log"

for task in :remote:testDebugUnitTest :remote:api34DebugAndroidTest; do
  if grep -qE "^> Task $task (UP-TO-DATE|FROM-CACHE|SKIPPED|NO-SOURCE)" "$log"; then
    echo "$task did not execute (Gradle reported it up to date, cached or skipped)" >&2
    exit 1
  fi
  if ! grep -qE "^> Task $task\$" "$log"; then
    echo "$task does not appear in the Gradle output at all" >&2
    exit 1
  fi
done

# Both scripted cases must have executed and passed on the device, as build.sh requires.
require_remote_dinner_executed "$here/remote/build/outputs/androidTest-results/managedDevice"

echo "== provenance against $manifest"
python3 "$root/tools/release/verify-provenance.py" --manifest "$manifest" \
  --gradle-home "$home" --version "$version" --require \
  pizco-core pizco-core-android pizco-model-http pizco-model-http-android \
  shared-domain shared-domain-android pizco-testing pizco-testing-android
