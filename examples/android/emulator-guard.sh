#!/usr/bin/env bash
# The emulator conflict guard for examples/android/build.sh (R-146).
#
# This file defines functions only; sourcing it starts nothing and kills nothing. Every function
# takes the `adb` executable as its first parameter, so `tests/emulator-guard-test.sh` can drive
# them against a fake adb.
#
# ## The script kills no emulator
#
# Emulator lifecycle belongs to Gradle Managed Devices: GMD starts the AVD it needs and stops it
# when the task ends. A build script cannot tell whose emulator a serial belongs to — enumerating
# serials before and after the run only says *when* a device appeared, not *who* started it, and a
# developer's Android Studio AVD or another job's device that comes up mid-run is indistinguishable
# from this run's own. Killing on that evidence destroys other people's work, so nothing here kills.
#
# What is left is a *refusal*: GMD cannot start a second instance of the same AVD (it fails with
# "Running multiple emulators with the same AVD", which AGP reports as a misleading GPU-option
# error, ADR 0009), so a running emulator on exactly this configuration's AVD is a conflict worth
# naming before Gradle spends minutes discovering it. Any other emulator, named or not, is only
# observed: an emulator that will not name itself cannot be shown to be ours.

# The AVD Gradle Managed Devices uses for the `api34` device declared in `app/build.gradle.kts`
# (`device = "Pixel 6"`, `apiLevel = 34`, `systemImageSource = "aosp"`, `require64Bit = true`).
#
# AGP's convention is `dev<apiLevel>_<system image source>_<abi>_<device, spaces underscored>`, with
# the source written as its image directory name — `aosp` is `default`. The convention is not part
# of AGP's documented API, so the name is spelled out here rather than derived from the DSL: a value
# this guard gets wrong must fail loudly against a real run's `~/.android/avd/gradle-managed`
# directory, not silently classify every emulator as harmless.
PIZCO_GMD_AVD="${PIZCO_GMD_AVD:-dev34_default_arm64-v8a_Pixel_6}"

# The serials adb currently lists, one per line.
emulator_serials() {
  local adb="$1"
  "$adb" devices | awk '/^emulator-[0-9]+[[:space:]]/ { print $1 }'
}

# The AVD name behind a serial, or "" when the emulator will not say.
#
# `emu avd name` is asked second, not first: an emulator that is booting or shutting down accepts
# the console connection and answers nothing, while `ro.boot.qemu.avd_name` is set by the emulator
# itself at boot and survives both windows.
avd_name() {
  local adb="$1" serial="$2" name
  # `|| true`: a device that is offline or vanished between listing and query "will not name
  # itself"; under `pipefail` a failing adb must not abort the run from inside this function.
  name="$({ "$adb" -s "$serial" shell getprop ro.boot.qemu.avd_name 2>/dev/null || true; } |
    head -n 1 | tr -d '\r')"
  if [[ -z "$name" ]]; then
    name="$({ "$adb" -s "$serial" emu avd name 2>/dev/null || true; } | head -n 1 | tr -d '\r')"
  fi
  # `emu avd name` prints the name and then "OK"; a bare "OK" is an empty answer.
  if [[ "$name" == "OK" ]]; then name=""; fi
  echo "$name"
}

# Prints every emulator adb lists with its resolved name, and returns 1 when one of them is running
# on this configuration's own AVD — the single case GMD cannot survive. `PIZCO_ALLOW_SHARED_EMULATOR`
# turns the refusal into a warning and lets GMD report the conflict itself.
check_emulator_conflict() {
  local adb="$1" serial name conflict=""
  echo "== emulators visible to adb (this script starts and stops none of them)"
  local serials
  serials="$(emulator_serials "$adb")"
  if [[ -z "$serials" ]]; then
    echo "   none"
    return 0
  fi
  while read -r serial; do
    [[ -n "$serial" ]] || continue
    name="$(avd_name "$adb" "$serial")"
    echo "   $serial (${name:-unnamed})"
    # Only an exact match is a conflict. An unnameable emulator is *not* one: it cannot be shown to
    # be on this AVD, and refusing on it would fail runs for a device that is merely mid-boot.
    if [[ "$name" == "$PIZCO_GMD_AVD" ]]; then conflict="$conflict $serial"; fi
  done <<<"$serials"
  if [[ -z "$conflict" ]]; then
    return 0
  fi
  if [[ -n "${PIZCO_ALLOW_SHARED_EMULATOR:-}" ]]; then
    echo "   $PIZCO_GMD_AVD is already running ($conflict) and PIZCO_ALLOW_SHARED_EMULATOR is set:" \
      "continuing, and Gradle Managed Devices will report the conflict if it cannot proceed" >&2
    return 0
  fi
  echo "an emulator is already running on $PIZCO_GMD_AVD ($conflict), the AVD this run's Gradle" \
    "Managed Device needs. GMD cannot start a second instance of the same AVD and fails with a" \
    "misleading GPU-option error. This script does not kill emulators: stop it yourself (adb -s" \
    "<serial> emu kill, or close it in Android Studio), or set PIZCO_ALLOW_SHARED_EMULATOR=1 to" \
    "run anyway and let GMD decide" >&2
  return 1
}
