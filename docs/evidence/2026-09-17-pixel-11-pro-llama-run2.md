# Pixel 11 Pro rerun — BLOCKED: the device was locked and dozing

**Run by the agent session on 2026-09-17**, on the maintainer's Pixel 11 Pro attached to the maintainer's Mac; the maintainer may accept or rerun (R-213). This record is not milestone evidence until the maintainer accepts it. It supersedes nothing: the maintainer's own record, [2026-09-17-pixel-11-pro-llama.md](2026-09-17-pixel-11-pro-llama.md), and its raw files stand unchanged.

Intended revision: `m3-3-embedded-inference` at the commit carrying the device-script and UI-test fixes of this wave, on top of `c38cb5d` (the native handle/status separation, R-209).

## Verdict

**`examples/android/device.sh 67171FDKX004HJ` was not run.** The phone is locked with a secure keyguard and asleep. The two process-death cases drive the installed app through UI Automator and would fail before reaching their kill/recovery assertions on a locked screen — the maintainer's first invocation on 2026-09-17 failed exactly that way — and USB stay-awake is disabled (`mStayOnWhilePluggedInSetting=0`), so the screen would doze again during a run that takes tens of minutes. Unlocking needs the maintainer's credential, which this session does not have, and changing the stay-awake setting the maintainer deliberately restored is not this session's call.

Nothing below is a device measurement. **No** attempt records, **no** per-scenario outcomes or grades, **no** cancellation-contract verdicts, **no** 2-of-3 gate result and **no** §6.4 measurements are claimed from a physical device by this record.

## Device state, exactly as read

Read from the repository root on 2026-09-17 at 11:37 UTC, immediately before the run would have started:

```sh
adb devices -l
adb -s 67171FDKX004HJ shell dumpsys window
adb -s 67171FDKX004HJ shell dumpsys power
adb -s 67171FDKX004HJ shell dumpsys trust
```

```text
67171FDKX004HJ         device usb:84934656X product:grizzly model:Pixel_11_Pro device:grizzly transport_id:66

mSleeping=true mAllSleepTokens=[{"keyguard", acquire at 520353481 (632894 ms ago)}]
mAwake=false mScreenOnEarly=true mScreenOnFully=true
mShowingDream=false mDreamingLockscreen=true
isKeyguardShowing=true

mWakefulness=Dozing
mWakefulnessChanging=false
mStayOnWhilePluggedInSetting=0

User "Guillermo" (id=0, ...) (current): trustState=UNTRUSTED, trustManaged=1, deviceLocked=1, isActiveUnlockRunning=0, strongAuthRequired=0x0
User "Work profile" (id=10, ...) (profile with unified challenge): deviceLocked=1
```

`adb` sees and is authorised by the device; the device is simply locked (`deviceLocked=1`, `trustState=UNTRUSTED`, `isKeyguardShowing=true`) and dozing (`mWakefulness=Dozing`, `mAwake=false`).

## What was established instead

The two defects the maintainer's run exposed in the harness are fixed and verified as far as a host and an emulator can verify them.

- **The script's lifecycle (R-210).** Both connected invocations now pass `-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true`, and the model's SHA-256 is re-read between the death suite and the embedded suite. `examples/android/tests/device-ordering-test.sh` was extended to assert both, plus that nothing uninstalls before the records are pulled, and was checked to fail when the flag is removed from either invocation. The AGP option was read out of `gradle-9.4.0-sources.jar` rather than assumed: `BooleanOption.ANDROID_TEST_LEAVE_APKS_INSTALLED_AFTER_RUN`, `ApiStage.Stable`, default false, consumed by `DeviceProviderInstrumentTestTask` as `uninstallApksAfterTest = !keepInstalledApks`. **This fix has not been exercised against a phone.** It is unverified code on the real path until a device run happens.
- **A requested embedded run that did not happen (R-211).** `EmbeddedLiveTest` now fails, rather than skipping, when `pizcoEmbeddedModel` is set and no file is at that path. A missing argument still skips, which is what the emulator does.
- **Android 17 UI tests (R-212).** `androidx.test.espresso:espresso-core` was pinned at **3.7.0** (it was resolving to 3.5.0 through `compose-ui-test-junit4` → `androidx.test.ext:junit:1.1.5`). Espresso 3.7.0's release notes record the fix for the exact failure — "Use getSystemService instead of reflective InputManager.getInstance" — and 3.7.0 is the newest release on Google's Maven. **Whether the five Compose cases now pass on API 37 is untested**; they pass on API 34, and the reflective call they died on is gone from the version now on the classpath.

Commands run on the host, all exit 0:

```sh
examples/android/gradlew -p examples/android ktfmtCheck :app:testDebugUnitTest
./gradlew ktfmtCheck
examples/android/tests/death-gate-test.sh
examples/android/tests/device-ordering-test.sh
examples/android/tests/emulator-guard-test.sh
ANDROID_HOME=/Users/wiyarmir/Library/Android/sdk examples/android/build.sh
```

`examples/android/build.sh` on the headless Pixel 6 / API 34 AOSP arm64-v8a managed device `dev34_default_arm64-v8a_Pixel_6`: **89 JVM unit tests** (0 skipped, 0 failures) and, on the emulator, `ConsumerSubsetTest` 18, **`ActivityConsumerTest` 5**, `DeviceSubsetDiagnosticTest` 1 and the **two `ProcessDeathTest` death cases**, 0 failures; `EmbeddedLiveTest` 1 and `LiveSubsetTest` 4 reported skipped, never passed. This is emulator evidence, not device evidence.

## What the next device run is expected to find

Stated here so that a rerun's verdict is read against a known baseline rather than as a surprise, and offered as an expectation, not as evidence: the observation below comes from an uncommitted direct `am instrument` diagnostic taken at this head while the phone was still unlocked, whose records are not in this repository.

At this head the embedded suite reaches inference on the Pixel: it produced 24 `DeviceAttempt` records (23 `outcome: failed`, 1 passed) instead of dying before generation. It **failed the cancellation gate**. Cancellation itself behaves — all six `cancel-during-generation` attempts record `nativeExitedWithinBound: true` and `noEventsAfterExit: true` — but every one of them also records `engineReusable: false`: the engine never answers the generation that follows the cancelled one, so the contract held on 0 of 3 repeats in each mode against a gate of 2. Model-quality misses were widespread across the other three scenarios.

None of that is touched by this wave's changes; it belongs to the engine and the scenarios. **Superseded by R-214/R-216:** it belonged to neither — the engine was reusable all along, and the gate failure was the harness's own wall deadline and its reading of the reusability probe. A rerun of `device.sh` is therefore expected to pull its records and then **fail** the embedded gate on them, which is the harness behaving correctly (R-204: pull first, judge after). Those failures are for the next wave to diagnose, not this one.

## What is and is not established

Established by this session: the AGP option exists and is stable in the toolchain in use; the script's ordering and no-uninstall-before-pull constraints hold under the dry run; the Espresso version that removed the failing reflective call is on the `androidTest` classpath; the API 34 managed-device run is green with it.

Not established by this session: anything **retained or committed as evidence** from the Pixel 11 Pro. Nothing below this record's own device-state reads is offered as a measurement: no installation, no push, no on-device checksum, no death case, no instrumented case, no attempt record, no cancellation-contract verdict, no memory or performance figure enters the repository from this session. The one device interaction this session did perform is the uncommitted direct `am instrument` diagnostic described above, taken while the phone was still unlocked and at this head: it produced the 24 `DeviceAttempt` records quoted as an expectation, and those records are not in this repository and are not evidence. `device.sh` itself was never run, so its own path — push, on-device checksum, both connected suites and the pull — remains unexercised against a phone.

One consequence of this wave's own change is worth stating because it is visible on the device: the script no longer uninstalls anything, so a run leaves the debug app and both instrumentation packages installed on the phone, which is what keeps the pushed model and the pulled records reachable (R-210). The Android maintainer acceptance for milestone 3.3 remains open, and R-150 remains provisional pending the iPhone spike.
