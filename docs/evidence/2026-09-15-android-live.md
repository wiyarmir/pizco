# Android live consumer evidence — 2026-09-15

Tested source: `76bcfe7c3e3ebdaac4bc83760c87cd6a9fd4c1b3`. Production artifacts were published from `ee76ede` into a fresh
Maven repository; the subsequent code changes were the test-only corrections in R-146 and R-147.

| Configuration | Value |
|---|---|
| Server | Local Ollama `0.32.14`, reached from the emulator at `http://10.0.2.2:11434/v1` |
| Model | `qwen3.8:27b-mlx`, MLX / safetensors, nvfp4 |
| Model digest | `5642e97495e1a088883805981563dcdc4a040c2f53388b7a41d1f24d3622cf7e` |
| Emulator | Pixel 6, API 34, AOSP, arm64-v8a, headless |
| Managed AVD | `dev34_default_arm64-v8a_Pixel_6` |
| JVM unit tests | 48 passed, zero failures or skips |
| Instrumented tests | 27 passed: 23 scripted/UI cases and 4 live cases; zero failures or skips |
| Other checks | Android and root ktfmtCheck, root jvmTest, and verifyPizcoResolution passed |

No API key was supplied. Both consumer test tasks were forced to execute with `--rerun`.
This is compatibility evidence through the OkHttp adapter on an emulator. It does not establish
physical-device behavior, process-death recovery, embedded inference, or repeated-run model reliability.

## Procedure

The Gradle tasks were invoked directly instead of `examples/android/build.sh`: its emulator
cleanup still has an open review finding, so this run did not use that cleanup. Gradle Managed
Devices managed the test device. No custom emulator-kill commands were issued.

The following commands ran with `ANDROID_HOME=/Users/wiyarmir/Library/Android/sdk`.
The repository was newly created at `/tmp/pizco-android-live-20260915/maven.j8cKrz` with `mktemp -d` for this invocation.
Publication ran from the repository root:

```sh
./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo=/tmp/pizco-android-live-20260915/maven.j8cKrz
```

The final consumer invocation, from the repository root, exited 0:

```sh
examples/android/gradlew --no-daemon -p examples/android -PpizcoRepo=/tmp/pizco-android-live-20260915/maven.j8cKrz -PpizcoLiveBaseUrl=http://10.0.2.2:11434/v1 -PpizcoLiveModel=qwen3.8:27b-mlx :app:ktfmtCheck :app:verifyPizcoResolution :app:testDebugUnitTest --rerun :app:api34DebugAndroidTest --rerun --info
```

The root check `./gradlew ktfmtCheck jvmTest` also exited 0.
The temporary repository paths are recorded invocation paths, not checked-in dependencies.

## First run and test correction

The first run at `ee76ede` executed all 27 instrumented cases with no skips: 26 passed, one failed.
The failed live tool test filtered `ActionCompleted.actionKey` with `startsWith("add_item:")`.
Core generates opaque keys; the trace contained one `ActionStarted`, one `ActionCompleted` and a
completed run, but the test discarded that completion. Its failure was:

```text
add_item never completed: phase=Idle events={RunStarted=1, TurnStarted=2, AssistantMessage=2, ActionValidated=1, ActionStarted=1, ActionCompleted=1, TextDelta=13, RunFinished=1}
```

R-146 changes the test to match completion keys against `ActionStarted` events naming `add_item`.
The success-outcome, repository-item and ledger assertions remain. The second run passed all four live cases, but consumer item 1 failed by reading `lastRun` before
the combined UI state published it: its wait for Idle could match the initial Idle value. R-147
changes that assertion to wait for Idle plus the completed run's id through the existing awaitState
helper. Both full runs had 26 passes and one failure, with zero skips. The final full rerun after both corrections produced the results below. No model prompt or production behavior
was changed to obtain a passing result.

One subsequent Gradle invocation exited 0 with an empty instrumentation XML (`tests="0"`).
It was rejected as evidence. The next full invocation added `--info` diagnostics: all 23 scripted/UI cases passed, then
instrumentation stopped during the first live case with `Test failed with status -1` and an empty
XML failure element. No app exception was present in the captured per-test log; the cause remains
unresolved. That invocation failed and is not a clean full-suite pass. A focused live retry was then externally interrupted: Gradle reported
`Gradle build daemon has been stopped: stop command received`. The final full retry used
`--no-daemon` to avoid sharing the long-lived build daemon and executed all 27 cases successfully.
Its XML was checked for exactly 27 cases, including four live cases, with no failures or skips.
The empty-result cause was not established; a task exit code alone is insufficient evidence.
A formatting preflight also failed before instrumentation and was corrected with ktfmt.

## Live results

| Test | Result |
|---|---|
| `aPromptAskingForAnAdditionCallsTheHostToolAndLeavesTheItemInTheRepository` | passed |
| `cancellingAfterTheFirstDeltaEndsTheRunWithNoResult` | passed |
| `theModelStreams` | passed |
| `aRecreatedSessionReopensThePersistedRevisionAndTheNextRunAdvancesIt` | passed |

The assertions cover a real tool call and committed domain effect, streamed output, cancellation
after observing a model delta, and session recreation over the persisted revision followed by a
completed model run that advances it. These are executed cases, not skips counted as passes.

## Artifact resolution

The verifier checked Pizco resolution on the consumer classpaths and matched the Android AARs
against the fresh repository by SHA-256. The following report excerpt replaces the temporary
repository prefix with `<fresh-maven-repository>`:

```text
pizco resolution report
evidence repository: <fresh-maven-repository>
expected version: 0.1.0

debugCompileClasspath -> es.wiyarmir.pizco:pizco-core-android:0.1.0 -> e3de57c8913c7cf1069db7ba9e15dbc2be328bca233924337ace47c4230b3313 -> <fresh-maven-repository>/es/wiyarmir/pizco/pizco-core-android/0.1.0/pizco-core-android-0.1.0.aar
debugCompileClasspath -> es.wiyarmir.pizco:pizco-model-http-android:0.1.0 -> 74e3c3e6ec5736f2787c99467715266adfd55c1e5ab5f8fa4d866549da301afc -> <fresh-maven-repository>/es/wiyarmir/pizco/pizco-model-http-android/0.1.0/pizco-model-http-android-0.1.0.aar
debugRuntimeClasspath -> es.wiyarmir.pizco:pizco-core-android:0.1.0 -> e3de57c8913c7cf1069db7ba9e15dbc2be328bca233924337ace47c4230b3313 -> <fresh-maven-repository>/es/wiyarmir/pizco/pizco-core-android/0.1.0/pizco-core-android-0.1.0.aar
debugRuntimeClasspath -> es.wiyarmir.pizco:pizco-model-http-android:0.1.0 -> 74e3c3e6ec5736f2787c99467715266adfd55c1e5ab5f8fa4d866549da301afc -> <fresh-maven-repository>/es/wiyarmir/pizco/pizco-model-http-android/0.1.0/pizco-model-http-android-0.1.0.aar
debugUnitTestRuntimeClasspath -> es.wiyarmir.pizco:pizco-core-android:0.1.0 -> e3de57c8913c7cf1069db7ba9e15dbc2be328bca233924337ace47c4230b3313 -> <fresh-maven-repository>/es/wiyarmir/pizco/pizco-core-android/0.1.0/pizco-core-android-0.1.0.aar
debugUnitTestRuntimeClasspath -> es.wiyarmir.pizco:pizco-model-http-android:0.1.0 -> 74e3c3e6ec5736f2787c99467715266adfd55c1e5ab5f8fa4d866549da301afc -> <fresh-maven-repository>/es/wiyarmir/pizco/pizco-model-http-android/0.1.0/pizco-model-http-android-0.1.0.aar
debugAndroidTestCompileClasspath -> es.wiyarmir.pizco:pizco-core-android:0.1.0 -> e3de57c8913c7cf1069db7ba9e15dbc2be328bca233924337ace47c4230b3313 -> <fresh-maven-repository>/es/wiyarmir/pizco/pizco-core-android/0.1.0/pizco-core-android-0.1.0.aar
debugAndroidTestCompileClasspath -> es.wiyarmir.pizco:pizco-model-http-android:0.1.0 -> 74e3c3e6ec5736f2787c99467715266adfd55c1e5ab5f8fa4d866549da301afc -> <fresh-maven-repository>/es/wiyarmir/pizco/pizco-model-http-android/0.1.0/pizco-model-http-android-0.1.0.aar
```

## Remaining review work

This completes the maintainer live-evidence step. It does not close the separate review findings
about emulator cleanup ownership or a streamed preamble hiding a clarification question.
