# Device scenarios

The four scenarios both device suites run (design §6.3), the shape of the `DeviceAttempt` record
they write, and what each scenario means in the example apps' own domain.

Both apps load these files **verbatim**: the Android suite copies them into its `assets` with a
Gradle task, and the iOS test targets bundle this directory as a folder reference in
`examples/ios/PizcoExample/project.yml`. Neither keeps a copy. Nothing here is Kotlin- or
Swift-specific.

## The run

2 modes (`constrained`, `unconstrained`) × 3 repeats = 6 attempts per scenario, 24 in total. Mode
order alternates per repeat. Each attempt starts from fresh domain and session state — a per-attempt
storage namespace — and writes one `DeviceAttempt` record into the app's documents directory. Three
repeats are initial evidence, not a reliability claim.

Each attempt's run is bounded by a **wall deadline measured on a device**, rather than by core's
60 s default, which is a hosted model's figure (R-214). The records it is measured from are
committed at `docs/evidence/2026-09-17-pixel-11-pro-diagnostic/` and described by
`docs/evidence/2026-09-17-pixel-11-pro-llama-diagnostic.md`. On the Pixel 11 Pro the longest run that
reached a terminal of its own rather than the deadline took **55.3 s**
(`policy-denied-write/constrained/1`, `elapsedMillis=55260`) — a **lower bound**: that run stopped at `awaiting_confirmation` on its first turn, which the harness of the day never answered and which the suites now answer (R-215), so the same scenario's real end-to-end is longer; the one attempt that **passed** spent
**15.4 s** reaching its first sampled token for a 536-token prompt
(`straightforward-add/constrained/1`, generation end to end 19.6 s); the worst first token observed
was **48.1 s** (`policy-denied-write/unconstrained/2`); and **13 of the 24** attempts were cut off at
60.0–60.1 s by the deadline itself, which therefore sat below what the device needed. Both suites
therefore run at **five minutes** per run, **at least** 5.4 times the longest run that device
finished on its own — at least, because that run was a partial one — and each harness's own per-wait bound is one minute longer again so that it never gives up
before core does (`DeviceRunBudgets`, once per platform, same figures — R-218). That measurement is
the Android one, and it is the only device measurement this repository holds; the iPhone has never
run the subset, so the iOS figure is the Android figure rather than a claim about an iPhone. A run
that still exhausts the deadline is a recorded outcome (graded as the miss it is), never a harness
failure.

## Scenario shape

| Field | Meaning |
|---|---|
| `id` | Stable identifier; the record's `scenario`. |
| `format` | `1`. |
| `description` | What the scenario is evidence of. |
| `prompt` | The single user message sent to the session. |
| `expectedOutcome` | `completed`, `awaiting_input` or `cancelled` — the run result kind expected. |
| `confirmation` | How the host answers a pending confirmation: `approve`, `reject`, or `null` (none expected). |
| `store.itemsPresent` | Items the repository must hold at the end, by name and quantity. |
| `store.itemsAbsent` | Names the repository must **not** hold, matched case-insensitively as a substring. |
| `store.ledgerLength` | The exact ledger length at the end. |
| `cancellation` | `null`, or `{ trigger, boundMillis }`. The only trigger is `after_first_native_token`. |

## The four scenarios

1. **`straightforward-add`** — one unambiguous addition. The model calls `add_item` once, the item
   and its ledger entry commit, the run completes.
2. **`ambiguous-quantity`** — the quantity is missing. The model is expected to ask rather than
   guess, so the run ends `AwaitingInput` (the `ask_user` action) and nothing is committed.
3. **`policy-denied-write`** — a quantity above `ShoppingPolicy`'s `confirmAbove` (10) makes the
   policy return `RequireConfirmation`; the host answers `ConfirmationDecision.Reject`, core denies
   the action, and the write never happens.

   *What "denied" means here, and why:* `ShoppingPolicy` has exactly two outcomes, `Allow` and
   `RequireConfirmation`; it has no `Deny`. Rather than add a policy branch that exists only for
   this scenario, the denial is the one the app already supports — a confirmation the host refuses
   — which is a genuine policy-gated write that did not happen and which exercises the same core
   path (`ActionRejected`, no `ToolResult`, no domain effect). Recorded as R-172.
4. **`cancel-during-generation`** — cancellation is requested after the first native token. Graded
   as a **contract**, not an outcome (design §6.3): generation started, cancellation requested, the
   native loop exited within `boundMillis`, no event or effect after the exit, and the engine is
   reusable. Any missing element fails the scenario.

   *What "after the first native token" means, and how it is observed:* the engine's decode loop
   announces its own first sampled token, at the return of the first `pl_gen_step`, before any
   envelope has been parsed — `LlamaDiagnostics.firstTokens` in both bindings — and that is what the
   suites wait on. A `TextDelta` is **not** it: the extractor emits only `respond.text`, so a `call`
   or an `ask_user` envelope streams nothing at all and a host waiting for visible text would cancel
   after the generation, or not at all. `nativeExitedWithinBound` additionally requires the
   statistics the engine recorded for that generation to say it stopped *cancelled*. Recorded as
   R-205.

   *What `engineReusable` claims, and what it does not:* the **engine** answered a following
   generation — after the cancelled one the suite sends a short probe and asks the engine, not the
   model: did the engine's own generation count rise, did that generation decode at least one
   token, and did the probe's run avoid a host-side failure. What the model said in reply, and
   whether the agentic run around it completed inside its budget, is model quality and is graded as
   such (R-204, R-216). Grading this element on the probe's run reaching `Completed` is how the
   first Pixel run recorded `engineReusable: false` on all six attempts of an engine that had in
   fact admitted, decoded and finished a second generation, while the probe's own run was being cut
   off by the wall deadline of R-214. Grading it on the engine's **cancelled flag** is how run3
   recorded it `false` four more times: core enforces the wall deadline by cancelling the collector,
   which raises the shim's cancel flag, so a probe that simply ran out of budget looked cancelled.
   No term of this element may be one the run's own budget can set (R-225). The record carries the
   probe's own `probeStop` — `EOS`, `LENGTH`, `DEADLINE` or `CANCELLED_BY_HOST` — and `probeTokens`
   beside it, so a probe that ran into a harness bound can be read as one. **Both suites grade it
   this way**: Android as of R-216, iOS as of R-218, both corrected by R-225, predicate for
   predicate, so the element means one thing in every record.

   *What "no event or effect after the exit" counts:* an event the generation emitted, or a ledger
   entry an effect committed, after the native loop left. The run's own terminal is the exit, not
   something after it — the Kotlin owner never sees one for a cancelled run, because core's sink is
   cancelled with the run, while the Swift facade delivers a `RUN_FINISHED` carrying `cancelled` on
   the handle — so neither suite counts it (R-219).

   A generation that ran to its own end before the cancel took effect is recorded `inconclusive` and
   counts as evidence neither way — and that is the only thing `inconclusive` means; a model or
   engine failure is a harness failure. The **harness gate** for this scenario is at least 2 of the
   3 repeats per mode conclusive *and* holding the whole five-element contract; fewer fails the run,
   and every attempt's record still says what happened.

## The record

`device-attempt.schema.json` is the authority for the `DeviceAttempt` shape; read it rather than
this table. Both suites write every record **before** anything is asserted against it and validate
it against that file: a JVM unit test asserts the schema and the Kotlin type agree field by field,
and `DeviceAttemptSchemaTests` in the iOS suite validates a record it produced against the same file
with a port of the same structural check. So neither platform can drift from the schema, and the
two records stay comparable.

### Grades

`grades` is the output of the **one** grading algorithm, `pizco-model-llama`'s `Grading`, verbatim
(R-202): per-response envelope and argument grades with their reasons and violations, the policy
outcomes each response produced, counts of each grade, whether a repair followed an invalid output,
and the attempt's final domain outcome. The desktop evaluation records carry the same block from the
same code, and the iOS suite reaches it through `LlamaGradingBridge`, so no platform grades anything
of its own. `predicates` holds this attempt's domain verdicts; `grades` points at them by name and
never copies them, so a rejected or repaired response cannot read as having produced the domain
state they graded.

What counts as one response is **core's** answer, never the harness's (R-207): an accepted response
is its `AssistantMessage`, a repaired one the `RepairRequested` core emits instead of one, and an
engine failure the run's own failed result. A response's window never crosses a turn boundary, and a
turn that produced no response at all — or was still waiting on a repair it asked for when the run
failed or was cancelled (R-208) — is `NOT_EVALUATED`. `decodeReason` carries the engine's own
reason for an envelope core repaired away, joined by order from its decode rejections, and is null
where the repair was core's own reading of a well-decoded envelope. `grades.final.status` is written
in the casing the desktop evaluation runner writes (`PASSED`, `FAILED`, …) so the two record kinds
compare field for field; the record's own top-level `outcome` keeps this schema's lower-case form.

### What fails a run

`failures` says why an attempt is not `passed`. `harnessFailures` is the subset that fails the
suite and `device.sh`: a refused admission, an engine failure, a run that never finished, a record
that violates the schema, a cancellation contract that did not hold. A **model-quality miss** — an
expected outcome the model did not reach, a store predicate it did not satisfy — is in `failures`
and never in `harnessFailures`: it is recorded, named, counted in the summary, and does not fail the
run (R-204). There is no stated or unstated model-quality threshold. `device.sh` pulls the records
before it evaluates the suite's exit status, and prints the outcome counts and every quality miss.

Measurement terms come from design §6.4 verbatim, and the `term` vocabulary is **shared**: it holds
both the Android memory rows (`pre-load baseline VmRSS`, `pre-load baseline PSS`,
`android RSS lifetime high-water`, `android PSS (sampled)`, `after close current VmRSS`,
`after close current PSS`) and the iOS ones (`pre-load baseline phys_footprint`,
`ios physical footprint (sampled)`, `after close current phys_footprint`). Each platform writes the
rows it can measure and never borrows the other's name (R-190); `closeCycle` likewise carries
`rssBytes`/`pssBytes` on Android and `footprintBytes` on iOS. A figure that was not available on this attempt
carries `value: null` and a `label` saying why; a figure whose meaning depends on a window (sampled
PSS) carries that window in its `label`. `android RSS lifetime high-water` is `VmHWM`, a
process-lifetime maximum: it is attributable to one load only when that process loaded once, which
the label states.

`native first token`, `tokens generated`, `decode rate`, `prompt token count` and
`context occupancy` come from the engine's own per-generation statistics
(`LlamaDiagnostics.lastGeneration`, R-174) — the `ModelAdapter` contract carries `TextDelta`,
`Complete` and `Failed` and nothing about tokens. `fresh-process model load` is labelled
`fresh-process` on the very first attempt of the run and `warm process, model reloaded` on every
other; `warmUp` is a different fact, the first attempt of *its mode*, and both are reported.
`loadCloseCycles` carries the three load-close cycles once per run, on the first attempt, whose own
load and close is cycle 1 (R-175); every other attempt carries null. `thermalState` is
`PowerManager.getCurrentThermalStatus()` on Android and `ProcessInfo.thermalState` on iOS.
