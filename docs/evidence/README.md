# Evidence records

Each file in this directory records one executed run: what was run, on what, from which commit, and
what it produced. A record is written only after the run happened — or, where a run that was asked
for could not start, a record clearly labelled **BLOCKED** that says exactly why and claims no
measurement of its own. Nothing here is a placeholder for a run that is planned.

| Record | What it covers |
|---|---|
| [2026-09-14-apple-live.md](2026-09-14-apple-live.md) | Milestone 3.1's maintainer run of the Swift consumer on macOS and the iOS Simulator |
| [2026-09-15-android-live.md](2026-09-15-android-live.md) | Milestone 3.2's maintainer run of the Android consumer on the API 34 emulator |
| [2026-09-17-pixel-11-pro-llama.md](2026-09-17-pixel-11-pro-llama.md) | Milestone 3.3's first physical Pixel run: death cases passed; embedded generation blocked by the defects R-209…R-212 fix |
| [2026-09-17-pixel-11-pro-llama-run2.md](2026-09-17-pixel-11-pro-llama-run2.md) | **BLOCKED** agent rerun: the Pixel was locked and dozing; no inference ran (R-213) |
| [2026-09-17-pixel-11-pro-llama-diagnostic.md](2026-09-17-pixel-11-pro-llama-diagnostic.md) | Agent diagnostic via direct `am instrument`, not milestone evidence; the source of R-214's measured deadline (R-222) |
| [2026-09-18-pixel-11-pro-llama-run3.md](2026-09-18-pixel-11-pro-llama-run3.md) | Pixel run3: full 24-attempt matrix recovered after a USB interruption; four reuse probes failed (fixed by R-225) |
| [2026-09-18-desktop-llama.md](2026-09-18-desktop-llama.md) | Desktop development corpus, 84 attempts, at `6266173` |
| [2026-09-22-desktop-llama-prompt-tuning.md](2026-09-22-desktop-llama-prompt-tuning.md) | Desktop development corpus after the R-226 prompt changes, 84 attempts |
| [2026-09-30-desktop-llama-held-out.md](2026-09-30-desktop-llama-held-out.md) | Held-out corpus, 36 attempts, at frozen commit `71c2f69` (R-234) |
| [2026-09-30-pixel-11-pro-llama-run4.md](2026-09-30-pixel-11-pro-llama-run4.md) | Pixel run4: harness acceptance passed; closes Android acceptance |
| [2026-09-30-iphone-13-mini-llama.md](2026-09-30-iphone-13-mini-llama.md) | iPhone spike (R-228), packaging fixes and both physical death cases; the embedded matrix was killed by jetsam that day (R-230) |
| [2026-10-05-iphone-13-mini-llama.md](2026-10-05-iphone-13-mini-llama.md) | iPhone embedded matrix after R-235/R-236: 24 attempts, zero harness failures; closes iOS acceptance (R-237) |
| [2026-10-05-macos-llama-jvm.md](2026-10-05-macos-llama-jvm.md) | Model-gated `pizco-model-llama` JVM suites at head on the macOS host (not device), agent run pending acceptance: grammars parsed by llama.cpp, real-shim smoke cases |
| [2026-10-08-browser-consumer.md](2026-10-08-browser-consumer.md) | Milestone 4.2's `examples/browser/build.sh` run at `f1e390a`, agent run pending acceptance: published JS artifacts resolved and checksum-matched, consumer unit suite in Karma / headless Chrome, nine deterministic Playwright scenarios in bundled Chromium; no live model run |
| [2026-11-25-corpus-reference-preflight.md](2026-11-25-corpus-reference-preflight.md) | Milestone 4.3's reference pre-flight on the macOS host, agent run pending acceptance: Qwen3.8-27B GGUF provenance and identity, both smoke gates, the scoping and final development benchmarks (112 attempts each), the corpus budgets (R-331) and the 2,400-attempt estimate |
| [2026-11-25-corpus-v1-eval-1.md](2026-11-25-corpus-v1-eval-1.md) | Milestone 4.3's `eval-1` campaign on the macOS host, agent run pending acceptance: 2,400 of 2,400 attempts over the frozen `corpus-v1` at `f769ccd`; candidate 0 / 1,200 passed, reference 660 / 1,200; the brief's four gate measures; 286 blinded packets, adjudicated by codex (80 success, 206 failure) and confirmed by codex in the maintainer's stead (R-342, R-344). Desktop model-quality evidence, not device evidence |
| [2026-11-26-m4-4-smoke.md](2026-11-26-m4-4-smoke.md) | Milestone 4.4's historical reproduction and never-scored smoke on the macOS host, agent run pending acceptance: three legacy reports reproduced; smoke run 1, 160 planned entries over five contracts, all five integration checks verified, no repair |
| [2026-11-26-m4-4-development.md](2026-11-26-m4-4-development.md) | Milestone 4.4's development experiment and selection on the macOS host, agent run pending acceptance: batch 1 (A0, A, B, C; 1,344 of 1,344) and batch 2 (A0, A+B; 672 of 672) over `development-v2`, both complete; candidate gains 0 for A, B and A+B and 22/168 ≈ 0.131 for C, below the 0.30 threshold; no arm eligible, A0 retained (R-386). Development evidence, not held-out |
| [2026-11-27-corpus-v2-eval-2.md](2026-11-27-corpus-v2-eval-2.md) | Milestone 4.4's `eval-2` campaign on the macOS host, agent run pending acceptance: 2,400 of 2,400 attempts over the frozen `corpus-v2` at `66ba8a7`, complete with no invalidation; candidate 0 / 1,200 passed, reference 442 / 1,200; viability statistic 0.000 [0.000, 0.000], gate not met, so "Candidate unsuitable under the tested contract and budgets" (R-435); the brief's four gate measures; a resident Ollama runner worsened both models' timing and caused seven reference deadline stops, which cannot move the gate (R-434); 6 packets, model-adjudicated and confirmed in the maintainer's stead (R-439…R-442): 0 success, 4 failure, 2 indeterminate in `SECONDARY.md`; primary results and the gate unchanged. Desktop model-quality evidence, not device evidence |
| [2026-11-27-corpus-v2-blind-env/](2026-11-27-corpus-v2-blind-env/README.md) | Milestone 4.4's isolated environment for the corpus-v2 blind re-authoring on the macOS host: the launcher, per-role sandbox profile, capture proxy and fail-closed context audit with its codex-approved `count_tokens` amendment (R-419), the canonical tool set, the audit regression (30 forged captures rejected), canaries 4, 5, 6a, 6b and 7 (CLEAN); the Task 25 launcher `ctl2/` (34 forged captures rejected, canaries 8 and 9 CLEAN, R-439); and the prompt, profile, verdict and final audit of each of the 71 re-authoring roles (all ACCEPTED and CLEAN, R-416, R-424, R-430); approved by codex at the ninth CX-7 remediation round (R-415). No model outcome; the rewrite prompts quote review rows of corpus-v2 tasks |
| [2026-12-03-release-v0.1.0.md](2026-12-03-release-v0.1.0.md) | Milestone 5's first release: tag `v0.1.0` at `679c674`, release run green, 123 files published to GitHub Packages and verified against the committed manifest; both remote consumers (JVM, Android) resolved it from the registry with provenance ok |
| [2026-12-04-ollama-image-smoke.md](2026-12-04-ollama-image-smoke.md) | A live image round trip from `pizco-model-http` against local Ollama `qwen3.8:27b-mlx`. It checks transport compatibility, not model quality. The masked recording is registered as the `ollama-image-round-trip` replay |
| [2026-12-04-release-v0.2.0.md](2026-12-04-release-v0.2.0.md) | Milestone 5's second release: the image-capable beta. Tag `v0.2.0` at `61f4290`, release run green, 123 files published to GitHub Packages and verified against the committed manifest. Both remote consumers (JVM, Android) resolved it from the registry with provenance ok |
| [2026-12-05-runtime-size.md](2026-12-05-runtime-size.md) | Milestone 5's added runtime size at `827f87e`, agent run pending acceptance: paired probes with identical recorded settings (P-15), build products on the macOS host. Android `benchmark` APK delta 6,354,205 bytes (download size 2,676,428), which includes the host-chosen OkHttp engine, Okio and `androidx.startup` (R-510); iOS `Perf` app bundle delta 13,565,952 bytes. Per platform, never combined; no weights bundled; contributing modules and keep rules listed |

Milestone 3.3's acceptance rests on Pixel run4, the 2026-09-30 iPhone spike and death cases, the
2026-10-05 iPhone matrix and the two desktop partitions (R-237); release-configuration device
performance is not claimed (R-238). Agent-run records stand only if the maintainer accepts them
(R-213). Older records retain the failures and limits observed at their respective revisions.
This page defines measurement vocabulary; each dated record states its own results.

## Measurement terms

These are the terms of the milestone 3.3 design (§6.4). A figure that is reported under one of these
names means exactly what the row says, and nothing else. **Metrics are never combined across
platforms**: an Android number and an iOS number measuring "memory" measure different things and are
reported separately, under their own names, always.

Performance runs are separate from death-test and diagnostic runs. Every figure states its build
configuration: release on device for any performance figure (none is claimed in M3.3, R-238), debug for correctness runs on a device, simulator or emulator, and which it was.

### Timing

The Android key is the name the `benchmark` performance records (`examples/android/perf`) carry
the figure under, and the iOS key the name the `Perf` build's records
(`examples/ios/PizcoExample/App/Perf`) carry it under; each names this term and no other. The two
platforms' figures under one key are still never combined.

| Term | Definition | Android key | iOS key |
|---|---|---|---|
| Fresh-process model load | Process start — the first call into the engine — to engine ready, in a process that had not previously loaded the model. Filesystem cache state is recorded as unknown | `freshProcessModelLoadMs` | `freshProcessModelLoadMs` |
| Native first token | Generate start — the adapter's own entry, before the request is prepared or the prompt rendered — to the first sampled token | `nativeFirstTokenMs` | `nativeFirstTokenMs` |
| First visible output | Generate start to the first `TextDelta` delivered to the host. Only meaningful with streaming on, and it is not the same number as native first token | `firstVisibleOutputMs` | `firstVisibleOutputMs` |
| End to end | Generate start to the terminal event | `endToEndMs` | `endToEndMs` |
| Decode rate | Generated tokens divided by decode wall time, **excluding** prompt processing | `decodeTokensPerSecond` | `decodeTokensPerSecond` |
| Cancellation latency | The cancel call to the native loop's exit. On iOS the figure is an upper bound that includes the adapter's return and the 25 ms polling interval (R-236), so values of 26–27 ms show the observation resolution, not the native exit time | — | — |

On both platforms the shipped `LlamaEngine.load` digests the model file (SHA-256) before the native
open, so `freshProcessModelLoadMs` includes one full read of the file.

### Memory — Android

| Term | Definition | Android key |
|---|---|---|
| Pre-load baseline | Current RSS (`VmRSS`) and PSS, sampled once before the engine loads | `rssPreloadKb` (the RSS half) |
| RSS lifetime high-water | `VmHWM` from `/proc/self/status` at attempt end. A process-lifetime maximum that never decreases, so it is attributable to one load only when that process loaded exactly once | `vmHwmKb` |
| PSS (sampled) | `ActivityManager.getProcessMemoryInfo` total PSS, sampled every 500 ms over the stated window; the maximum is reported | `pssSampledMaxKb` |
| After close | **Current** RSS and PSS after `close()`, and after each of three load-close cycles. Never `VmHWM` | `rssAfterCloseKb`, `pssAfterCloseKb` (after the record's one load and close) |

The `Kb` keys are in kilobytes as the kernel and `ActivityManager` report them; the `DeviceAttempt`
records state the same terms in bytes.

### Memory — iOS

| Term | Definition | iOS key |
|---|---|---|
| Pre-load baseline | Current `phys_footprint`, sampled once before the engine loads | `physFootprintPreloadKb` |
| Physical footprint (sampled) | `task_info` `phys_footprint`, sampled every 500 ms over the stated window; the maximum is reported | `physFootprintSampledMaxKb` |
| After close | **Current** `phys_footprint` after `close()`, and after each of three load-close cycles | `physFootprintAfterCloseKb` (after the record's one load and close) |

The `Kb` keys are kibibytes, `phys_footprint` bytes divided by 1024; the `DeviceAttempt` records
state the same terms in bytes.

`phys_footprint` does not count clean file-backed pages, and llama.cpp memory-maps the weights. A
footprint figure from an Apple host is therefore not a statement about total resident cost; where
the two must be added, the record says so and names `llama_model_size` alongside.

### Runtime overhead

What the runtime itself costs on the device with the model taken out: a scripted adapter answers at
once, each adapter call is timed, and the overhead is the send's wall time minus the adapter's,
through the app's own `FileSessionStore`. These are **core-only** figures, measured by calling core
from Kotlin in the app's process. A figure measured through the Apple facade and the Swift bridge
is a different term, named with a `bridged` prefix, and is never placed beside or compared with
these.

| Term | Definition | Android key |
|---|---|---|
| Harness overhead per turn | Over 50 text-only sends on one session, the sum of (send wall time − adapter time) divided by 50, in microseconds. The fresh process's first send is included | `harnessOverheadPerTurnMicros` |
| Harness overhead per tool call | (t(k) − t(0)) / k with k = 10, in microseconds, where t(n) is the harness time of one send whose script makes n READ no-op calls, one per model turn, before answering. Each shape is sent once untimed in the same process first. t(0) and t(k) are recorded as `harnessSendK0Micros` and `harnessSendKMicros` | `harnessOverheadPerToolCallMicros` |
| Persistence checkpoint | The mean duration of `FileSessionStore.compareAndSet` over the checkpoints of 50 text-only sends, in microseconds, timed by a decorator around the store; the number of checkpoints is recorded beside it | `persistenceCheckpointMicros`, `checkpointCount` |

### Runtime overhead — bridged (iOS)

What the runtime costs a **Swift host** on the device with the model taken out. A Swift host
reaches core only through the Apple facade, so these figures include core, the Apple facade and the
Swift bridge: a Swift `ScriptedHostAdapter` answers at once through `ModelAdapter.host`, the session
persists through the app's own Swift `FileSessionStore` through the facade's store bridge, and each
send is the app's shape (start the run, drain its event stream, await its outcome). The adapter
time subtracted is the scripted adapter's own time up to its `complete` call; awaiting the emitter
is the bridge into core and stays on the harness side. These are distinct terms from the core-only
ones above, never placed beside or compared with them.

| Term | Definition | iOS key |
|---|---|---|
| Bridged harness overhead per turn | Over 50 text-only sends on one session, the sum of (send wall time − adapter time) divided by 50, in microseconds. The fresh process's first send is included | `bridgedHarnessOverheadPerTurnMicros` |
| Bridged harness overhead per tool call | (t(k) − t(0)) / k with k = 10, in microseconds, where t(n) is the bridged harness time of one send whose script makes n calls of a READ no-op Swift tool, one per model turn, before answering. Each shape is sent once untimed in the same process first. t(0) and t(k) are recorded as `bridgedHarnessSendK0Micros` and `bridgedHarnessSendKMicros` | `bridgedHarnessOverheadPerToolCallMicros` |
| Bridged persistence checkpoint | The mean duration of the app's `FileSessionStore.compareAndSet`, as core calls it through the facade's store bridge, over the checkpoints of 50 text-only sends, in microseconds, timed by a Swift decorator around the store; the number of checkpoints is recorded beside it | `bridgedPersistenceCheckpointMicros`, `bridgedCheckpointCount` |

### Cooldown and thermal gate

Every performance record comes from its own fresh process, and every invocation, warm-up or
measured, waits at the gate first (`examples/perf/perf_gate.sh`, shared by the platforms' `perf.sh`):

- **Fixed cooldown.** A fixed sleep after the previous invocation, the same before every one:
  `PIZCO_PERF_COOLDOWN_SECONDS`, 60 s unless stated otherwise in the record.
- **Fresh probe.** Then a thermal probe, a separate command that is never a measured run, is run
  afresh every `PIZCO_PERF_POLL_SECONDS` (30 s) until its answer is at or below the platform's
  threshold. An earlier answer is never reused.
- **Threshold.** Android: `adb shell dumpsys thermalservice` reads `Thermal Status: 0` or `1`
  (none or light). iOS: a fresh launch of the `Perf` build with `-pizco.thermalProbe` writes
  `ProcessInfo.thermalState` to `Documents/thermal.json` with that launch's nonce, and the state
  is `nominal` or `fair`. A `thermal.json` that does not carry the launch's nonce is an earlier
  launch's and is never an answer.
- **Timeout.** If the threshold is not reached within `PIZCO_PERF_TIMEOUT_SECONDS` (1200 s) of
  the first probe, the gate fails and the whole run stops. Records already taken are kept, the case
  is incomplete, and the run produces no summary.
- **Recorded fields.** One JSON line per invocation: `timeout` (false, or true when the gate timed
  out), `cooldownSeconds`, `gateWaitSeconds` (first probe to the passing one), `probes` (each
  probe's `atSeconds`, `ok` and `status` line) and `thermalAtGate` (null after a timeout). Android's
  two setup invocations, which measure nothing (the app creating its model directory and checking
  the model from its own process), are probed the same way with no cooldown. iOS's one setup
  launch, the app opening the container's copy of the model and checking its size and SHA-256 (the
  container checksum), measures nothing and runs ungated, before the first gated case. A gate whose
  probe cannot answer (on iOS, a probe launch devicectl refuses or that does not end) is aborted at
  once rather than polled until the timeout: its line carries `"aborted": true` and `abortReason`,
  and the whole run stops. Each record also states the platform's own thermal status at its start and end
  (`thermalAtStart`, `thermalAtEnd`).

A case is summarised only from one warm-up and ten measured records from eleven distinct pids. The
warm-up is reported apart, and a cancelled generation is excluded from the decode aggregates. An
embedded generation that does not complete fails its invocation, which stops the run.

### Attribution and windows

| Term | Definition |
|---|---|
| Sampling window | Stated per figure: *load plus generation* when the figure is labelled peak app footprint; *generation only* when labelled generation footprint |
| Independently attributed peak | A figure claiming a per-load or per-attempt peak comes from a fresh process that loaded once. A peak from a reused process is reported as cumulative, under that name |
| Load-close cycle | One load followed by one `close()`. Three are reported; the first is the attempt's own load and close, and the record says which cycles generated (R-175) |
| Warm-up | The first attempt of each mode is marked warm-up. It is reported, never excluded |

Each record also states prompt token count and context occupancy, device model, OS version,
backend, and thermal state where the platform exposes it.

## Grading vocabulary

Per model response, three independent facts, never inferred from one another (design §6.2):

- **Envelope** — `VALID`, `INVALID` with a reason, or `NOT_EVALUATED` when the run was cancelled or
  failed before that response existed.
- **Arguments** — `VALID`, `SCHEMA_INVALID` with the violations, or `NA` when the response made no
  call. A policy denial (`denied`, `denied_by_user`) is never an argument grade: core validated the
  arguments before the policy saw the action, so the denial is recorded as an effect.
- **Effect** — the policy outcome of each action the response proposed, and the *names* of the
  attempt's domain predicates. The verdicts live on the attempt, in `predicates`; a response that
  dispatched nothing points at nothing.

An attempt aggregates the counts explicitly and records whether a repair followed an invalid output.
An attempt may hold an invalid response and a successful repair; both facts survive. Schema validity
is never inferred from task success, and no response's grade is read off the run's final outcome.

One algorithm produces all of this — `pizco-model-llama`'s `Grading` — and the desktop evaluation
runner, both device suites and the Apple string bridge call it (R-202). Two records of the same
event sequence therefore say the same thing.

**Cancellation is graded as a contract, not an outcome**: the decode loop announced its first
sampled native token (design §6.3's `after_first_native_token` trigger, raised inside the loop and
never a `TextDelta`, which a `call` or `ask_user` envelope does not produce), cancellation was
requested, the native loop exited within the declared bound **and recorded its stop reason as
cancelled**, no event or effect followed the exit, and the engine was reusable. Any missing element
fails the scenario. `inconclusive` means exactly one thing: the engine recorded a generation that
finished, *not* cancelled, before the cancel took effect. A model or engine failure is a harness
failure, never `inconclusive` (R-205).

A generation's stop reason separates a cancellation somebody asked for from the run's own budget
running out: the shim tests the generation's deadline **before** the cancel flag, so `DEADLINE` is a
budget and `CANCELLED_BY_HOST` is a cancellation, and the statistics say which (R-225).
`engineReusable` is therefore graded on the probe's **own** generation — it exists, and it decoded —
and the record states that generation's `probeStop` and `probeTokens`. A probe that ran to the
run's wall deadline is a harness bound, not evidence of engine failure.

## What fails a device run

A device run's suite and its `device.sh` fail for **harness, recovery and cancellation-contract**
failures only (R-204):

- a refused admission, an engine failure, a run that did not finish in its bound;
- a record that is missing, unwritable, or violates `device-attempt.schema.json`;
- a cancellation contract that did not hold on at least **2 of the 3 repeats per mode**;
- a suite that was requested with a verified model and skipped (R-136).

A **model-quality miss** — an expected outcome the model did not reach, a store predicate it did not
satisfy — is not one of these. It is recorded as `outcome: failed` with the failed predicates named
in `failures` and in `grades.final.failedPredicates`, counted in the suite's summary line and in
`device.sh`'s own `attempt outcomes:` block, and it does not fail the run. There is no stated or
unstated model-quality threshold: the report is the result.

Records are written **before** anything is asserted against them, and both `device.sh` pull them
before turning the suite's exit status into a verdict. A run that failed is exactly the run whose
records need reading.

## Labels

A label names the machine the evidence came from, and a record never claims a stronger one:

- **Simulator / emulator evidence, never device evidence.**
- **Session recreation, not process death** — dropping a `Session` and rebuilding it over the same
  store (milestones 3.1 and 3.2).
- **Process-death recovery** — an external kill of the process and a relaunch (milestone 3.3). It
  establishes nothing about jetsam, power loss or an arbitrary crash.
- **Physical device, debug build** — a named phone running a debug build: correctness evidence for
  the harness, the death cases and the embedded subset, never a release-configuration performance
  figure (R-238).
- **Desktop llama.cpp on macOS, model-quality evidence, not embedded** — what the model can do on a
  Mac, and nothing about what a phone can do.
- **macOS host, debug, not device** — the JVM binding and the native shim exercised on the Mac against
  the pinned model (the model-gated JVM suites); engine correctness, never a device figure.
- Three repeats show counts and spread. They support no statistical reliability claim.

[Pixel run3 (2026-09-18)](2026-09-18-pixel-11-pro-llama-run3.md) recovers the full 24-attempt matrix after a USB interruption. Native cancellation was prompt, but four reuse probes failed; run4 below closes Android acceptance.

[Mac Studio development corpus (2026-09-18)](2026-09-18-desktop-llama.md): 84 attempts and three mode comparisons; 0 passed, 54 failed, 30 human review. Held-out tasks were untouched at this record's date; they were run once on 2026-09-30 at the frozen commit `71c2f69` (R-234).

[Development prompt tuning (2026-09-22)](2026-09-22-desktop-llama-prompt-tuning.md): both R-226 changes checked across required targets; 84 fresh development attempts show no task-success gain. Held-out tasks were untouched at this record's date; they were run once on 2026-09-30 at the frozen commit `71c2f69` (R-234).

[Pixel run4 (2026-09-30)](2026-09-30-pixel-11-pro-llama-run4.md): all 24 attempts, all six cancellation/reuse checks and both death cases pass with no harness failures; model quality is 6 passed / 12 failed. Records recovered by the repaired pull (R-232). Android acceptance is closed.

[iPhone 13 mini (2026-09-30)](2026-09-30-iphone-13-mini-llama.md): the feasibility spike completes for both 1.7B candidates and confirms the Q4 pin (R-228); both process-death cases pass. The embedded matrix was killed for `vm-pageshortage` leaving acceptance open at that date (R-230); the October 5 run below closes it.

[iPhone 13 mini (2026-10-05)](2026-10-05-iphone-13-mini-llama.md): hashing-buffer retention and a cancellation-observation race are fixed (R-235, R-236). The fresh matrix completes all 24 attempts with zero harness failures and all six cancellation/reuse contracts holding in 26–80 ms. Model quality is 12 passed / 6 failed; six cancellation cases are separate. iOS embedded acceptance is closed (R-237).

## Generated operation sequences (milestone 4.1)

**2026-10-07, commit `faca963`, agent run.** `GeneratedSequenceTest` in `pizco-testing`
([ADR 0011](../decisions/0011-generated-sequences-and-reference-model.md)):
`generatedSequencesCoverRequiredEvents` ran the 19 mandatory symbolic prefixes, then 200 random
choice lists at seed 41. All 34 events in `Coverage.REQUIRED` were observed by the mandatory
prefixes alone, and the assertion held again after the random iterations.
`aSeededFailureShrinksAndReplays` passed. The module suite was 187/187 (0 failures, 0 skipped) on
each executing target at `faca963`; `compileTestKotlinIosArm64` passed, which claims nothing about
a physical device. The jvm row was re-executed with `./gradlew :pizco-testing:jvmTest --rerun` on
2026-10-07 at `61b16d7` (exit 0): 188 tests, 0 failures, 0 errors, 0 skipped, the added test being
`ReferenceModelTest.recoverOnACancelSettledBarrierFailsLoudly`, with the shrink proof routing every
candidate through the direct path; the other four targets' figures are from the `faca963` run.

| Target | Tests | `generatedSequencesCoverRequiredEvents` | `aSeededFailureShrinksAndReplays` |
|---|---|---|---|
| jvm (`61b16d7`, `--rerun`) | 188/188 | 0.264 s | 0.117 s |
| android host | 187/187 | 0.353 s | 0.057 s |
| iosSimulatorArm64 | 187/187 | 0.932 s | 0.001 s |
| macosArm64 | 187/187 | 1.594 s | 0.001 s |
| js (Node) | 187/187 | 0.852 s | 0.027 s |

Times are the JUnit XML test durations. **No defects found in this run**, so there is no
`GeneratedRegressionTest`. The three defects found while building the suite were harness and
generator defects, not engine defects: the held run's id (R-253, superseded by R-254), an
unreached fault slot left armed after a cancel (R-255), and a store refusal drawn on a
cancel-touched operation (R-256). A check defect, I4/I5 applied to READ records, was
fixed earlier (R-250). The commands run are listed in the
[roadmap](../roadmap.md) row 4.1.
