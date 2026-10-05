# iPhone 13 mini — spike completed; consumer acceptance blocked

Physical iPhone 13 mini (`iPhone14,4`), iOS 26.7 (23H24), debug builds, Metal backend.
Host: Mac Studio / M3 Ultra, macOS 27.0, Xcode 27.0 (27A266a), Swift 6.4.
Base implementation `038df31`; device packaging corrections are committed in `68237fd`.
The model, template, context (4096), sampling and engine pin did not change.
The model SHA-256 was verified on the device.

## Feasibility spike

Executed `spikes/llama-ios/run.sh 00008110-00190D5E2650401E` with the signing team supplied through
`DEVELOPMENT_TEAM`. The first physical build exposed missing test-bundle Info.plist generation,
provisioning-update support and a macOS source plist copied into the iOS app. R-227 fixes these.
The [spike log](../../spikes/llama-ios/spike.log) contains the resulting measurements.

| Candidate | Result | Model load | Sampled process peak | After three close cycles |
|---|---|---|---|---|
| 1.7B Q4_K_M | Completed | 1608 ms | 534.7 MiB | 41.5 MiB |
| 1.7B Q6_K | Completed | 3708 ms | 545.5 MiB | 41.4 MiB |
| 4B Q4_K_M | Test killed; no completed measurement log | Not recorded | Not recorded | Not recorded |

Both 1.7B candidates rendered the tool result, produced the constrained `add_item` envelope,
cancelled prompt/decode work and completed repeated load/close. Q4 closed-think first-token time
was 698 ms, including prompt processing; decode cancellation exited in 4 ms. The spike's model-load
measurement excludes context creation and must not be compared directly with consumer engine-ready time.
The 4B result is a failure, so the complete spike command did not pass. A contemporaneous
[filtered jetsam entry](2026-09-30-iphone-13-mini/spike-jetsam-summary.json) records `LlamaSpike`
killed for `vm-pageshortage`; no total-memory margin is inferred from the sampled footprint.
R-228 confirms the unchanged Q4 pin for feasibility, not full-app acceptance.

## Consumer startup and linkage fix

Executed `examples/ios/device.sh 00008110-00190D5E2650401E` with `DEVELOPMENT_TEAM` set.
Build, installation, model transfer and on-device checksum succeeded. The death-test runner
could not enable UI automation. Running the app-hosted inference suite separately then exposed
a startup segmentation fault in `KotlinBase.createRetainedWrapper`, called while converting
`ToolKind.WRITE`.

Xcode's automatic Swift product linkage embedded the static Kotlin runtime in three frameworks.
Those frameworks were also copied into the hosted test bundle. R-229 makes the products static
and lets hosted tests use their app's linked symbols. The binary regression check rejects the
original app (six file copies defining `PizcoSessionHandle`) and accepts the fixed app (one
owner, its debug dylib). The corrected app started the inference suite without duplicate-class
warnings. [Startup failure summary](2026-09-30-iphone-13-mini/startup-failure.json).

## Embedded matrix and isolated diagnostic

The corrected app ran the full matrix using `test-without-building`, scheme `PizcoExampleDevice`,
`-only-testing:PizcoExampleDeviceTests`, and
`TEST_RUNNER_PIZCO_EMBEDDED_MODEL=Qwen3-1.7B-Q4_K_M.gguf`.
It wrote one [passing constrained add record](2026-09-30-iphone-13-mini/first-matrix/straightforward-add-constrained-1.json):
the item and ledger predicates passed, and both response envelopes were valid.

The next attempt did not finish. The [test summary](2026-09-30-iphone-13-mini/first-matrix-summary.json)
reports a signal kill, and the [matching process entry](2026-09-30-iphone-13-mini/consumer-jetsam-summary.json)
identifies PID 1618 with reason `vm-pageshortage`. A single diagnostic invocation added
`TEST_RUNNER_PIZCO_SCENARIOS=ambiguous-quantity` to the same command, starting a fresh process.
It too was killed, before writing an attempt: [test summary](2026-09-30-iphone-13-mini/ambiguity-summary.json),
[matching jetsam entry for PID 1973](2026-09-30-iphone-13-mini/ambiguity-jetsam-summary.json).
There were no further inference retries or configuration changes.

The completed record sampled 663,340,264 bytes at peak and approximately 66 MB after close and
all three load/close cycles. This does not show retained model memory after close, but also does
not identify which allocation or system condition caused the subsequent kill. `phys_footprint`
excludes clean mapped pages, and 500 ms sampling can miss peaks. These are debug correctness
measurements, not a release performance benchmark.

The 24-attempt iOS matrix, cancellation gate and full consumer acceptance are **not established**.
Missing attempts are not passes, model-quality failures or fabricated `DeviceAttempt` rows.
The two interrupted invocations remain separate evidence (R-230).

## Process-death tests

Initially, both before and after the linkage fix, the physical UI-test runner timed out while
enabling automation, before either death case ran. The phone was paired and unlocked with
Developer Mode enabled. The [initial result](2026-09-30-iphone-13-mini/death-summary.json) is retained.

After the maintainer enabled **Settings → Developer → Enable UI Automation**, the same corrected
build ran both cases successfully: **2 tests, 0 failures**, in 136.7 seconds. No app-code change
or inference rerun accompanied this retry. [Passing summary](2026-09-30-iphone-13-mini/death-enabled-summary.json).

- Gate A: termination before the domain effect; recovery resolves `DidNotHappen`, then retry
  executes once and leaves one item and one ledger entry.
- Gate B: termination after the durable commit; recovery resolves `Succeeded`, then retry
  deduplicates and leaves the same single item and ledger entry.

Label: **XCUITest termination and relaunch on iPhone 13 mini**. This is physical-device evidence,
not simulator evidence, jetsam recovery or power-loss coverage. The separate inference jetsam
failures above do not establish recovery under jetsam. Filtered diagnostic records omit unrelated
applications.

## Checks for the packaging fixes

- `./gradlew :pizco-interop-apple:assemblePizcoReleaseXCFramework :pizco-model-llama:buildNativeApple ktfmtCheck jvmTest :evaluation:test`: passed.
- `examples/ios/build.sh`: passed on iPhone 16 / iOS 18.4 Simulator; 43 unit cases (one embedded-subset skip), both death cases, single-runtime binary check, and release-build gate exclusion.
- `swift/PizcoSwift/build.sh`: both macOS and iOS Simulator destinations passed, including artifact checks. HTTP and model-dependent cases were visibly skipped (14 skips on macOS, four on the simulator); these do not add device inference evidence.
- `examples/ios/tests/device-ordering-test.sh` and shell syntax checks: passed.
- The linkage check rejected the original crashing app and accepted the fixed device and simulator apps. An incremental rebuild in the original build directory also passed with Swift warnings treated as errors; Xcode removed the stale dynamic frameworks.

Xcode 27 changed the destination-list headings. R-231 updates both build scripts to select
compatible simulator rows without depending on those headings.

Note 2026-10-05: Operator: run by the maintainer (commit author of `3036b27`). Appended under the R-213 operator rule; nothing above is edited.
