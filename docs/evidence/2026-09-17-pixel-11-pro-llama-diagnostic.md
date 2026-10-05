# Pixel 11 Pro embedded diagnostic — the 24 records R-214 is derived from

**Run by the agent session on 2026-09-17**, on the maintainer's Pixel 11 Pro (serial
`67171FDKX004HJ`) attached to the maintainer's Mac. Not milestone evidence; the maintainer may
accept it or replace it with a run of their own (R-213). It supersedes nothing: the maintainer's own
record, [2026-09-17-pixel-11-pro-llama.md](2026-09-17-pixel-11-pro-llama.md), and its raw directory
stand unchanged.

## What was run, and how

**Not `examples/android/device.sh`.** The script's two process-death cases drive the app through UI
Automator and the script runs them, under `set -e`, before the embedded suite; the embedded subset
alone was driven instead by the direct procedure, which needs no activity:

1. the debug app and the instrumentation package installed on the device;
2. the pinned GGUF placed in the app's own files directory, where `AdapterConfig.Llama` expects it;
3. one `am instrument` invocation of
   `es.wiyarmir.pizco.example.instrumented.EmbeddedLiveTest` under
   `androidx.test.runner.AndroidJUnitRunner`, carrying `pizcoEmbeddedModel` and **neither**
   `pizcoEmbeddedMode` nor `pizcoScenarios`, so the whole 24-attempt matrix ran;
4. the records read out of the app's private directory through `run-as`.

`green-instrumentation.txt` in this directory is that invocation's own output, and the 24 records
beside it are what it wrote; the steps above are stated from those two artefacts, not quoted as a
command line.

Revision: **`c38cb5d`** — the native handle/status separation (R-209), *before* R-214, R-215 and
R-216. The records therefore show the harness as it was when it produced them, which is the point:
they are the input those three rulings were derived from, not a demonstration of them.

## The raw files

[`2026-09-17-pixel-11-pro-diagnostic/`](2026-09-17-pixel-11-pro-diagnostic/) holds:

- **24 `DeviceAttempt` records**, one per attempt of the 4 scenarios × 2 modes × 3 repeats matrix,
  exactly as the device wrote them;
- **`red-instrumentation.txt`** — the same suite before `c38cb5d`, dying in `LlamaEngine.open` with
  `pl_engine_open returned -5476376651236238384`: the Android 17 tagged heap pointer read as a
  negative status (R-209);
- **`green-instrumentation.txt`** — the instrumentation output of the run these records come from.

## What the 24 records show

- **1 passed, 23 failed.** The passed attempt is `straightforward-add/constrained/1`.
- **13 attempts ended `Exhausted(WALL_DEADLINE)`** at ~60.0 s — core's default deadline, which the
  suite had no way to override. Six more (all of `cancel-during-generation`) carry
  `grades.final.terminal: "Exhausted"` for a different reason: that field is read after the
  reusability probe, and it is the *probe's* run that the same deadline cut off. (`"Exhausted"` and
  `"Completed"` here are the **pre-R-220 spelling** — the Kotlin class's own name, which these
  records predate the one prescribed vocabulary of. A record written now says
  `exhausted(WALL_DEADLINE)`. These are left exactly as the device wrote them.)
- **The cancellation contract read as broken and was not.** All six cancellation attempts record
  `nativeExitedWithinBound: true`, `noEventsAfterExit: true` and cancellation latencies of
  11–74 ms, beside `engineReusable: false`; the gate therefore held on 0 of 3 repeats per mode. The
  probe had in fact decoded — it was graded on its *run* reaching `Completed`, and its run was
  being cut off by the deadline. Explained and fixed by R-214 and R-216.
- **`policy-denied-write` read as ungated and was not.** The three constrained attempts ended
  `AwaitingConfirmation(… add_item … "quantity":24 …)` — the model complied and the policy did gate
  the write — while the record says "the scenario expects a confirmation and the policy asked for
  none". The harness was reading the owner's derived UI state, which lags the run it had joined.
  Explained and fixed by R-215.
- Genuine model-quality misses are in there too, and stay misses: `ambiguous-quantity/constrained/1`
  added apples instead of asking, and several unconstrained attempts never produced a usable
  envelope.

## The measurements R-214 derives from

Every figure below is a `measures` entry or a `BudgetUsage` quoted inside a `failures` string of a
named record in this directory.

| Fact | Attempt | Figure |
|---|---|---|
| The only attempt that passed | `straightforward-add/constrained/1` | first token **15 350 ms** for a **536**-token prompt; generation end to end **19 578 ms** |
| The longest run that reached a terminal of its own rather than the deadline — a **lower bound**: it stopped at `AwaitingConfirmation` on its first turn, which this harness never answered and R-215 now does, so the same scenario's real end-to-end is longer | `policy-denied-write/constrained/1` | `elapsedMillis=55260`; generation end to end **55 150 ms**, first token 13 958 ms |
| The worst first token observed | `policy-denied-write/unconstrained/2` | **48 070 ms** before the first sampled token |
| Runs the deadline itself ended | 13 of 24 | `Exhausted(WALL_DEADLINE)`, `elapsedMillis` 60 013–60 078 |

So the 60 s deadline sat *below* the longest run this device finished on its own (55.3 s) and only
12 s above the worst single first-token latency: it was deciding outcomes rather than bounding them.
R-214 sets the device suites to **five minutes**, **at least** 5.4× the longest observed run (at
least, because that run was a partial one) and 6× the worst first token, with the harness's own wait
one minute longer again. Both platforms take the figure from here (`DeviceRunBudgets` in
`examples/android/app/src/sharedTest` and in `examples/ios/PizcoExample/Tests/Shared`); it is an
**Android** measurement, and the iPhone has never run the subset.

## What this is not

Not a `device.sh` run: no death cases, no script-driven install/push/pull path, no evidence record
produced by the script. One invocation, not repeated. The §6.4 memory figures in the records are
real but come from a single process on one device on one day. Nothing here is accepted milestone
evidence until the maintainer says so.

Note 2026-10-05: "the iPhone has never run the subset" above describes this record's date. The iPhone 13 mini has since run the full embedded subset under the same five-minute deadline ([2026-10-05 record](2026-10-05-iphone-13-mini-llama.md), R-237); the deadline figure itself is still this Android measurement.
