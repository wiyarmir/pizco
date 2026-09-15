# Evidence records

Each file in this directory records one executed run: what was run, on what, from which commit, and
what it produced. A record is written only after the run happened. Nothing here is a placeholder for
a run that is planned.

| Record | What it covers |
|---|---|
| [2026-09-14-apple-live.md](2026-09-14-apple-live.md) | Milestone 3.1's maintainer run of the Swift consumer on macOS and the iOS Simulator |
| [2026-09-15-android-live.md](2026-09-15-android-live.md) | Milestone 3.2's maintainer run of the Android consumer on the API 34 emulator |

Milestone 3.3's three records — desktop corpus, Pixel 11 Pro, iPhone 13 mini — do not exist yet.
The runs that would produce them are listed under "Milestone 3.3 maintainer todos" in
[the roadmap](../roadmap.md). This page defines the vocabulary those records will use, which is a
statement about definitions and not about results.

## Measurement terms

These are the terms of the milestone 3.3 design (§6.4). A figure that is reported under one of these
names means exactly what the row says, and nothing else. **Metrics are never combined across
platforms**: an Android number and an iOS number measuring "memory" measure different things and are
reported separately, under their own names, always.

Performance runs are separate from death-test and diagnostic runs. Every figure states its build
configuration: release on device, debug on a simulator or emulator, and which it was.

### Timing

| Term | Definition |
|---|---|
| Fresh-process model load | Process start — the first call into the engine — to engine ready, in a process that had not previously loaded the model. Filesystem cache state is recorded as unknown |
| Native first token | Generate start — the adapter's own entry, before the request is prepared or the prompt rendered — to the first sampled token |
| First visible output | Generate start to the first `TextDelta` delivered to the host. Only meaningful with streaming on, and it is not the same number as native first token |
| End to end | Generate start to the terminal event |
| Decode rate | Generated tokens divided by decode wall time, **excluding** prompt processing |
| Cancellation latency | The cancel call to the native loop's exit |

### Memory — Android

| Term | Definition |
|---|---|
| Pre-load baseline | Current RSS (`VmRSS`) and PSS, sampled once before the engine loads |
| RSS lifetime high-water | `VmHWM` from `/proc/self/status` at attempt end. A process-lifetime maximum that never decreases, so it is attributable to one load only when that process loaded exactly once |
| PSS (sampled) | `ActivityManager.getProcessMemoryInfo` total PSS, sampled every 500 ms over the stated window; the maximum is reported |
| After close | **Current** RSS and PSS after `close()`, and after each of three load-close cycles. Never `VmHWM` |

### Memory — iOS

| Term | Definition |
|---|---|
| Pre-load baseline | Current `phys_footprint`, sampled once before the engine loads |
| Physical footprint (sampled) | `task_info` `phys_footprint`, sampled every 500 ms over the stated window; the maximum is reported |
| After close | **Current** `phys_footprint` after `close()`, and after each of three load-close cycles |

`phys_footprint` does not count clean file-backed pages, and llama.cpp memory-maps the weights. A
footprint figure from an Apple host is therefore not a statement about total resident cost; where
the two must be added, the record says so and names `llama_model_size` alongside.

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

- **Envelope** — `valid`, `invalid(reason)`, or `not_evaluated` when the generation was cancelled or
  failed before a complete output.
- **Arguments** — `valid`, `schema_invalid(violations)`, or `n/a` when the response made no call.
- **Effect** — the policy outcome and the domain predicate results.

An attempt aggregates the counts explicitly and records whether a repair followed an invalid output.
An attempt may hold an invalid response and a successful repair; both facts survive. Schema validity
is never inferred from task success.

**Cancellation is graded as a contract, not an outcome**: generation started (a native first token
was observed), cancellation was requested, the native loop exited within the declared bound, no
event or effect followed the exit, and the engine was reusable. Any missing element fails the
scenario. A generation that completed before cancellation took effect is `inconclusive` and counts
as evidence for neither side.

## Labels

A label names the machine the evidence came from, and a record never claims a stronger one:

- **Simulator / emulator evidence, never device evidence.**
- **Session recreation, not process death** — dropping a `Session` and rebuilding it over the same
  store (milestones 3.1 and 3.2).
- **Process-death recovery** — an external kill of the process and a relaunch (milestone 3.3). It
  establishes nothing about jetsam, power loss or an arbitrary crash.
- **Desktop llama.cpp on macOS, model-quality evidence, not embedded** — what the model can do on a
  Mac, and nothing about what a phone can do.
- Three repeats show counts and spread. They support no statistical reliability claim.
