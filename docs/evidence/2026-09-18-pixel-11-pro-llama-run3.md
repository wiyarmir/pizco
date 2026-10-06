# Pixel 11 Pro run3 — full attempt matrix recovered, acceptance failed

Requested by the maintainer and operated by the assistant on 2026-09-18. Implementation revision: `53163c9bf566fdde61fc7db6e6436c251e0e1634`. Physical Pixel 11 Pro, Android 17 / API 37, arm64-v8a, debug build, CPU backend. Model: Qwen3-1.7B Q4_K_M, SHA-256 `b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`, verified on-device. R-150 remains provisional; no iPhone or desktop-corpus evidence is added by this run.

## Execution and interrupted host connection

Executed from the repository root, after confirming the keyguard was unlocked and enabling USB stay-awake:

```sh
PIZCO_RUN_LABEL=run3 ANDROID_HOME=/Users/wiyarmir/Library/Android/sdk examples/android/device.sh 67171FDKX004HJ
```

A preceding locked-phone invocation failed before inference and produced no run3 attempt records. The unlocked invocation passed all **93 JVM tests**, both physical-device death cases, and the post-death model checksum. The app instrumentation ran in the background without visible UI progress. At 10:34 UTC USB was disconnected: Gradle failed after 14m32s, and the script's pull also failed because adb could not find the phone. **The on-device instrumentation continued.** On reconnection at approximately 10:52 UTC, Android reported the original PID 8236 with `ActiveInstrumentation` and `mFinished=false`; additional record timestamps showed continued execution during disconnection. No instrumentation restart, prompt change, model change or retest occurred.

The assistant recovered records through app-private storage as execution continued. At 11:27 UTC, all 24 records were present and instrumentation was no longer active. USB stay-awake was restored to its original value `0`. The phone is released.

The Gradle command did **not** pass, and no complete final JUnit verdict was recovered. [Its log](2026-09-18-pixel-11-pro-run3/device-script.log), [passing death report](2026-09-18-pixel-11-pro-run3/death-tests.xml), and [interrupted app report](2026-09-18-pixel-11-pro-run3/interrupted-consumer-tests.xml) are preserved. The latter is transport-interrupted evidence, not a final complete consumer-suite result.

## Recovered outcomes

All 24 unique combinations of four scenarios, two modes and three repeats are present in the [raw record directory](2026-09-18-pixel-11-pro-run3/). Existing phone files from September 17 were excluded during recovery; every final matrix file has a September 18 modification time. [Provenance](2026-09-18-pixel-11-pro-run3/provenance.tsv) records device mtimes and SHA-256 hashes. Nothing was overwritten in earlier host evidence directories.

| Scenario | Constrained | Unconstrained |
|---|---|---|
| Add item | 3/3 passed | 3/3 passed |
| Ambiguous quantity | 0/3 passed | 0/3 passed |
| Policy-denied write | 2/3 passed | 2/3 passed |
| Cancellation: full contract | 0/3 held | 2/3 held |

Outcome fields total **10 passed, 12 failed, 2 cancelled**. Eight failed records are model-quality misses with empty `harnessFailures`; four are cancellation/reuse harness failures. Successful cancellation records remain `cancelled`, not model-quality passes.

All six explicit cancellations started, requested cancellation, exited natively within the 2-second bound, and reported no later events/effects. Native-exit latencies were **23, 21, 17 ms constrained**, and **32, 10, 36 ms unconstrained**. However, all three constrained reuse probes and the third unconstrained reuse probe exhausted the **300-second wall deadline**, with their generation marked cancelled. The harness therefore records `engineReusable=false` on those four attempts. This does not establish that native cancellation is slow, nor by itself that the engine is permanently unusable; it records failure of the current reuse probe's acceptance condition.

The per-mode 2-of-3 gate fails constrained (0/3), while unconstrained reaches 2/3. Four individual harness-failure records remain. **Android acceptance has not passed.** Increasing the deadline did not remove the reuse-probe failures in this run.

Timing, context, thermal, load-close and memory measurements remain in the raw JSON with their original labels and nulls. This was a debug correctness run interrupted at the USB host boundary; it is not a release performance benchmark. No missing PSS value is estimated and no device metrics are combined with desktop measurements.

## Follow-up

Investigate the reuse probe's deadline/cancelled-generation outcome before claiming the cancellation contract or the whole Android maintainer step passes. The evidence collection path also lacks a run-specific device directory: stale files from a previous interrupted matrix survived on the phone until replaced. This record explicitly verifies all 24 replacements, but an interrupted future run must not count an older file as current evidence. The iPhone spike, iOS device run and frozen desktop corpus remain open.
