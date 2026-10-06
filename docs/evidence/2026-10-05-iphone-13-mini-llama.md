# iPhone 13 mini — hashing memory and cancellation observation

Physical iPhone 13 mini (`iPhone14,4`), iOS 26.7 (23H24), debug build, Metal backend.
Host: Mac Studio M3 Ultra, macOS 27.0, Xcode 27.0 (27A266a), Swift 6.4.
Base: `20a9d6d`. Work ran in an isolated checkout. The Qwen3-1.7B Q4_K_M pin, llama.cpp
b10978, 4096-token context, batch size 512, template and sampling are unchanged.
The September 30 records and the frozen desktop corpus are preserved.

## Memory diagnosis (R-235)

The [baseline probes](2026-10-05-iphone-13-mini/baseline-memory-probes.patch) add only
phase measurements to `20a9d6d`. The evidence patches use zero context
(`git apply --unidiff-zero`); both were checked against their corresponding source. The app-hosted test selected `ambiguous-quantity`,
constrained mode, three repeats. It was killed before completing the test.
The [matching jetsam entry](2026-10-05-iphone-13-mini/baseline-jetsam.json) names
`PizcoExampleDevice`, PID 1401, `vm-pageshortage`. Unrelated process entries are excluded.

[Baseline measurements](2026-10-05-iphone-13-mini/baseline-memory.log) locate the growth
in Swift's SHA-256 loop, before llama.cpp loads anything: current footprint starts at
28,771,104 bytes, rises roughly one chunk's size per read, and reaches 1,137,509,944 bytes
after hashing. The lifetime peak is 1,142,883,896 bytes at that point. Native model loading
starts after the hashing task drains its autorelease pool, at 55,182,328 bytes. A later
hashing pass is the last phase recorded before the kill.

`FileHandle.read` creates autoreleased buffers on Apple platforms. Chunking alone does not
bound their lifetime. R-235 puts a pool around each read **and** hash update, in the engine
and the app's checksum helper. The checksum helper also reports a read error as unreadable,
instead of returning a partial digest. This follows Apple's [loop-local autorelease pool
guidance](https://developer.apple.com/library/archive/documentation/Cocoa/Conceptual/MemoryMgmt/Articles/mmAutoreleasePools.html).

The [fixed measurements](2026-10-05-iphone-13-mini/fixed-memory.log) use the same configuration
and the [fixed probes](2026-10-05-iphone-13-mini/fixed-memory-probes.patch). The first hash
stays near 30 MB (30,327,584 bytes after hashing). The [isolated test](2026-10-05-iphone-13-mini/fixed-summary.json)
completes all three repeats without a harness failure; its model-quality misses are retained
in [diagnostic records](2026-10-05-iphone-13-mini/diagnostic/). Production code contains no probes.
This identifies a loader defect; it does not establish immunity to system memory pressure.

## Cancellation observation (R-236)

The first full matrix after the memory fix exposed another measurement defect. Core's host
bridge uses advisory cancellation: session idle can precede the Swift adapter returning.
The observer read `lastGeneration` before native cleanup published it, calling this "no
generation at all" even though the later snapshot contained the cancelled generation.

The corrected harness observes adapter return, after `LlamaAdapter.generate` has awaited its
native loop and released its engine slot, before reading cancellation facts or starting the
reuse probe. A continuation-gated regression holds the adapter after core ends and releases
it only when the observer checks for exit. The old observation fails that test; the corrected
one passes. Cancellation latency includes the 25 ms polling resolution and host-return delay,
so it is an upper bound on native exit time. The native stop reason and acceptance gates stay
unchanged. No core, bridge or native engine semantics changed.

## Validation

- `ANDROID_HOME=/Users/wiyarmir/Library/Android/sdk ./gradlew :pizco-model-llama:buildNativeApple ktfmtCheck jvmTest`: passed.
- macOS `PizcoSwift-Package` suite with the pinned model enabled and Swift warnings as errors:
  55 cases: 51 passed, four HTTP cases skipped, zero failures, including the real engine
  contract tests and two new digest tests. [Summary](2026-10-05-iphone-13-mini/macos-tests-summary.json).
- iOS Simulator `PizcoExampleTests`: 43 tests, one embedded-inference skip, zero failures.
  [Summary](2026-10-05-iphone-13-mini/simulator-tests-summary.json).
- Digest regression against the original loop: fails with approximately 135 MB retained for
  a 128 MiB file; fixed loop passes, with equal digest including a partial final chunk and
  the standard empty-file digest.
- Cancellation regression with the old idle-only observation: fails on both repeats, including
  the missing native outcome; restored implementation passes the complete unit suite.

## First matrix after the memory fix

The first full-matrix invocation was intentionally interrupted after the cancellation-observation
failure was reproduced. Its [19 completed records](2026-10-05-iphone-13-mini/partial-matrix/)
are retained: 9 passed, 7 failed, 3 cancelled. One cancellation record carries a harness failure
(`constrained/1`, missing native outcome); other failures are model quality. This partial run
is **not** acceptance evidence. `xcodebuild` exited 75 after SIGINT; the
[interrupted test summary](2026-10-05-iphone-13-mini/partial-matrix-summary.json) is retained.
It did not suffer jetsam. The [manifest](2026-10-05-iphone-13-mini/partial-matrix-manifest.json)
records device modification times and file hashes, excluding any record older than this invocation.
The stopped, unfinished attempt has no fabricated row.

The on-device [SHA-256 check](2026-10-05-iphone-13-mini/model-checksum.log) matches
`b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`.
## Full matrix with both fixes (R-237)

The fresh invocation ran the production build (no memory probes) corresponding to `2ff43f8`,
using `PizcoExampleDevice`, `test-without-building`, only `PizcoExampleDeviceTests`, and
`TEST_RUNNER_PIZCO_EMBEDDED_MODEL=Qwen3-1.7B-Q4_K_M.gguf`. No scenario or mode filter was set.
It completed in 704.525 seconds: **one XCTest passed, zero failures, zero skips; xcodebuild exit 0**.
[Result summary](2026-10-05-iphone-13-mini/matrix-summary.json).

All [24 raw records](2026-10-05-iphone-13-mini/matrix/) were copied off the device before grading
this evidence. The [manifest](2026-10-05-iphone-13-mini/matrix-manifest.json) names the source
commit, run interval, on-device modification time and SHA-256 of every file. Every file was
written during this invocation. The exact four-scenario × two-mode × three-repeat grid is
present, with no duplicate or stale rows and no harness failures. Each row was checked against
the shared JSON schema by the device test before it passed.

| Scenario | Passed | Failed (model quality) | Cancelled |
| --- | ---: | ---: | ---: |
| Straightforward add | 6 | 0 | 0 |
| Ambiguous quantity | 0 | 6 | 0 |
| Policy-denied write | 6 | 0 | 0 |
| Cancellation during generation | 0 | 0 | 6 |

Each mode has six passes, three quality failures and three cancellations. The ambiguity attempts
added an item instead of asking for quantity. All 30 evaluated envelopes were valid; six
cancelled responses were `NOT_EVALUATED`. These are model-quality results, not a claim that the
small model can plan reliably or that constraints improve success. The frozen desktop corpus
and its unsuccessful planning results are unchanged.

All **six cancellation/reuse contracts passed**, exceeding the unchanged 2-of-3 gate in each
mode. Observed exit latencies: constrained **80 / 26 / 26 ms**, unconstrained **27 / 27 / 27 ms**,
against the 2,000 ms bound. Every probe decoded tokens over the same engine and stopped at EOS;
no post-exit event or domain effect was observed. The observer includes native completion,
Swift adapter return and polling delay (R-236).

[Aggregate measurements](2026-10-05-iphone-13-mini/matrix-aggregate.json), derived from the rows:

- First load in the fresh test process: **4,426 ms**; filesystem cache state unknown.
- Sampled process footprint over each attempt: **555,452,656–635,947,296 bytes**.
- Current footprint after close: **65,750,032–67,929,104 bytes** across all 24 attempts.
- Three load/close cycles: **66,503,696 / 66,552,848 / 66,634,768 bytes** after close.
- Recorded native first-token times: **1,925.7–4,820.1 ms**.
- Thermal state: **serious on all 24 records**. This is a debug correctness run, not a release
  performance benchmark. Sampled `phys_footprint` is not a bound on all resident or mapped memory.

This closes the iOS embedded acceptance item from R-230 without changing the model, context,
microbatch, prompts or acceptance rules. The September 30 physical process-death results remain
separate; they were not rerun and do not establish jetsam or power-loss recovery. Together with
Pixel run4, the confirmed iPhone spike and the frozen desktop corpus, M3.3's maintainer evidence
requirements are complete. Final PR review and CI are separate from this hardware verdict.

## Note 2026-10-05: qualifications added after verification

These notes are appended; nothing above is edited.

- **Platform gap not attributed.** Pixel run4 passed 6 of 18 model-quality tasks and this matrix
  passed 12 of 18. Scenarios, prompts, protocol and engine are identical between the runs, but the
  difference is observed, not explained or attributed: the backends differ (CPU on the Pixel, Metal
  here), the partial iPhone matrix already shows run-to-run variance, and there are three repeats.
  Outcomes and metrics are not compared across platforms (`README.md` in this directory).
- **Release performance not claimed.** This is a debug correctness run. Release-configuration device
  performance is not claimed (R-238), so "M3.3's maintainer evidence requirements are complete"
  above refers to the correctness acceptance items only.
- **Bounds in force.** The harness ran under the five-minute wall deadline and the 512-token output
  cap from `DeviceRunBudgets.swift`, unchanged (R-214, R-218, R-225).
- **Operator.** Operator not stated in the record (R-213 asks for it).
- **`llama_decode: failed to decode, ret = 2` in `matrix-test.log`.** The five lines are
  abort-callback cancellations during prompt processing at position 488, one per cancellation that
  decoded a token. They are the expected cancellation path, not failures.
- **Decode-rate maximum.** The 475.76 tok/s maximum in `matrix-aggregate.json` comes from cancelled
  one-token generations; the aggregate is not a throughput figure.
