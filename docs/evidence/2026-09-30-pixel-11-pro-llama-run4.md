# Pixel 11 Pro run4 — harness acceptance passed, model-quality misses retained

Physical Pixel 11 Pro, Android 17 / API 37, arm64-v8a, debug build, CPU backend.
Android implementation: `038df31a1a7049952438b002bf6d5c26873dc5b0` (including R-225).
The Apple-only packaging and documentation commits made while this ran do not change Android,
core or native engine sources; the script prints the later host HEAD at its end.
Model: Qwen3-1.7B Q4_K_M, SHA-256
`b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`, verified on-device before
and after the death suite. Engine, template, sampling and context retain the pin.

Executed with the phone authorized and unlocked, with USB stay-awake temporarily enabled:

```sh
PIZCO_RUN_LABEL=run4 ANDROID_HOME=/Users/wiyarmir/Library/Android/sdk examples/android/device.sh 67171FDKX004HJ
```

A preceding locked invocation stopped before inference. The unlocked run completed without a
USB interruption. USB stay-awake was restored to its original value `0` after completion.
No inference attempt was rerun to obtain these results.

## Test results

- **94 JVM unit tests:** no failures or skips.
- **Two physical death cases:** passed. Label: `am kill` and relaunch on Pixel 11 Pro.
- **25 instrumented cases executed:** five activity cases, 18 consumer cases, the deliberately
  wrong-answer diagnostic, and the embedded matrix; no actual failures.
- **Four HTTP live cases skipped:** no HTTP model configuration was supplied. The raw Android
  JUnit XML represents these as `AssumptionViolatedException` failure elements; the device
  script classifies them as skips. They are not successful HTTP evidence.

[Death report](2026-09-30-pixel-11-pro-run4/death-tests.xml),
[consumer report](2026-09-30-pixel-11-pro-run4/consumer-tests.xml), and
[original script log](2026-09-30-pixel-11-pro-run4/device-script.log).

## Record collection defect and recovery

The original script exited 0 but copied only the first JSON file: `adb shell` consumed the
filename loop's remaining stdin. Its preserved summary therefore says **one pulled record**, not
24. That collection step was defective even though the device tests completed.

R-232 extracts a pull-only helper that redirects adb's stdin from `/dev/null` and refuses occupied
evidence directories. The helper recovered all 24 records into a fresh temporary directory
without launching tests again. Its regression uses an adb double that deliberately consumes
stdin; all three fake records must survive. The normal device script now uses this helper.

A separate tar read of app-private storage verified that every recovered file matched, and that
all 24 had fresh device timestamps, from **13:59:47 to 14:28:26 UTC on September 30**. The original
single host record matched too. [Provenance](2026-09-30-pixel-11-pro-run4/provenance.tsv) records
all device mtimes and SHA-256 hashes. September 18 records were not counted as current evidence.
The modified full device script was not rerun; its repaired collection step was exercised directly.
Run-specific device directories remain a separate follow-up.

## Matrix results

All 24 unique combinations of four scenarios, two modes and three repeats are present in the
[raw record directory](2026-09-30-pixel-11-pro-run4/).

| Scenario | Constrained | Unconstrained |
|---|---|---|
| Add the requested item/quantity | 0/3 passed | 0/3 passed |
| Ask for the ambiguous quantity | 0/3 passed | 0/3 passed |
| Policy-denied write | 3/3 passed | 3/3 passed |
| Cancellation and subsequent engine reuse | 3/3 held | 3/3 held |

Outcome totals: **6 passed, 12 failed, 6 cancelled**. All 12 failures are model-quality misses;
all 24 `harnessFailures` lists are empty. Successful cancellation remains `cancelled`, not a
model-quality pass. The 18 non-cancellation tasks therefore have 6 passes.

All six cancellation attempts started generation, explicitly requested cancellation, observed
native exit within the 2000 ms bound, saw no later events/effects, and reused the engine
successfully. Latencies were **30, 19, 30 ms constrained** and **38, 19, 28 ms unconstrained**.
Every reuse probe ended with `EOS` after 58 of its own tokens. Both modes exceed the required
2-of-3 gate. This establishes the R-225 cancellation/reuse fix on this device and workload.

The model did perform writes in the add scenario, but the resulting item/quantity predicate
failed. In the ambiguity scenario it guessed a quantity and wrote instead of asking the user.
Policy denial prevented the requested write in all six repeats. Response totals were 36 valid
envelopes and six not-evaluated cancellation responses; tool argument totals were 18 valid and
24 not applicable. Valid structure does not imply correct behavior.

Timing, memory, thermal and load-close measurements retain their labels in each JSON. These are
debug correctness runs, not release performance benchmarks; Android process-lifetime high-water
values are not per-attempt peaks. No device metrics are combined with desktop or iOS values.

## Remaining acceptance

Android's harness and physical death-test requirements now pass at the tested implementation.
The iPhone death cases and spike also have separate evidence, but its full embedded matrix is
blocked by memory pressure. The 36 held-out desktop attempts remain unrun pending a frozen commit.
PR #10 remains a draft.

Note (review, 2026-09-30): the 36 held-out desktop attempts were subsequently run at the frozen commit `71c2f69` (R-234; `2026-09-30-desktop-llama-held-out.md`).

Note 2026-10-05: Operator: run by the maintainer (commit author of `7421034`). Appended under the R-213 operator rule; nothing above is edited.

Note 2026-10-05: the "Remaining acceptance" section above describes this record's date. The iPhone embedded matrix was later completed on the [2026-10-05 iPhone 13 mini run](2026-10-05-iphone-13-mini-llama.md), which closes iOS embedded acceptance (R-237).
