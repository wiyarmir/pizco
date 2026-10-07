# Milestone 4.1 — Generated operation sequences with an independent reference model

Status: design approved in conversation with the maintainer on 2026-10-06 and 2026-10-07;
implementation plan follows under `docs/superpowers/plans/`. Roadmap row **4.1**, strategy step 6
(first part). Milestone 4 is cut into 4.1 (this document), 4.2 (browser runner and consumer) and
4.3 (held-out 100-task corpus), one branch and one PR each.

## Goal

Add one generated-sequence suite to `pizco-testing` that drives `Session` through its public API
with randomly chosen host operations, controlled fault outcomes and generated policy conditions,
and checks the public guarantees of ADR 0002 and ADR 0004 against effects recorded by independent
fixtures. The reference model describes what a host is entitled to observe; it never reconstructs
how the engine gets there. A shrunk failing sequence becomes a committed, symbolic regression test.

## Exit evidence (roadmap)

"Generated operation sequences with an independent reference model." The suite runs on every PR on
the five executing targets (`jvm`, android host, `iosSimulatorArm64`, `macosArm64`, `js` on Node),
compiles for `iosArm64`, and requires coverage of the essential transitions. Any safety defect it
finds blocks the milestone or is quarantined under a tracked roadmap entry.

## Decisions taken with the maintainer

- **Generation and shrinking use `io.kotest:kotest-property` 6.2.5**, commonTest of
  `pizco-testing` only. The pin was verified on this branch before becoming binding: a 50-iteration
  probe ran on `jvmTest`, `testAndroidHostTest`, `jsNodeTest`, `iosSimulatorArm64Test` and
  `macosArm64Test`, and `compileTestKotlinIosArm64` passed. The library is used independently of
  the kotest test framework; assertions stay on `kotlin.test`.
- **The model guides generation; checks are host-observable outcomes plus trace-global
  invariants.** The model advances from generated operations, their scheduled fault or policy
  condition, and fixture observations. It never reads `SessionSnapshot` to advance. It may capture
  an opaque identifier (a confirmation's `ActionKey`, a recovery key) from a public result after
  it has independently predicted that the confirmation or recovery is required; that is learning
  a binding, not learning behaviour.
- **Faults are scheduled up front and observed independently.** A scheduled fault that is never
  reached (policy denied the call, dedupe reused an outcome, the run stopped first) is recorded as
  unfired and the model advances as if it did not exist.
- **Policy decisions are generated conditions, not faults.** Denial and confirmation are supported
  behaviour and are generated as ordinary operation parameters.
- **Recovery answers agree with the ledger.** After an observed commit the generator produces
  `Succeeded`; after a verified absence, `DidNotHappen`; `Abort` is generated in either case. False
  host resolutions are out of scope for 4.1; the engine cannot defend its dedupe invariants against
  a host that lies.
- **The ledger exposes duplicate commits.** The fixture keeps an append-only commit log. Nothing in
  the fixture deduplicates or overwrites, so a runtime duplicate-write defect is visible.
- **Illegal operations are generated deliberately** and assert the exact documented refusal by
  result type and failure code, plus no handler entry, no ledger change and no persisted-state
  change against a stationary baseline.
- **Cancellation is a structured operation** (`CancelRun(script, barrier)`), with the barrier chosen
  from those reachable for that script, job termination awaited under a bounded watchdog, and the
  guarantee stated over durable evidence rather than handler entry alone.
- **Reopen is session recreation over persisted state.** It happens only after the previous
  operation's job has terminated and the run lock is released. It claims nothing about process
  death; that label stays with milestone 3.3's evidence.
- **Regressions are symbolic.** A committed regression lists operations such as
  `Approve(confirmationFrom = step 3)`, together with scripts, fault slots, policy decisions, the
  dedupe setting and the violated invariant identifier. Replay executes them directly, without the
  weighted interpreter.
- **Known safety defects do not become green CI.** At-most-once violations, lost barriers and
  execution after rejection block 4.1. An explicitly accepted quarantine needs a roadmap entry and
  a test that fails when the defect disappears.

## 1. Operations and conditions

### 1.1 Host operations

| Operation | Parameters | Meaning |
|---|---|---|
| `Send(script)` | a `Script` (1.3) | `Session.send(text)` with the scripted adapter programmed for that run |
| `Approve(confirmation)` | a binding to a confirmation captured at an earlier step, or `Stale`/`None` for illegal cases | `Session.resume(ConfirmationDecision.Approve(key))` |
| `Reject(confirmation)` | as above | `Session.resume(ConfirmationDecision.Reject(key))` |
| `Recover(recovery, resolution)` | a binding to a recovery captured earlier, or `Stale`/`None`; `Succeeded`, `DidNotHappen` or `Abort` | `Session.recover(key, resolution)` |
| `Reconcile(target, resolution)` | a binding to an unresolved barrier in completed actions, a binding to an active-run record, an unknown key, or a resolved record; `Succeeded` or `DidNotHappen` | `Session.reconcile(key, resolution)` |
| `CancelRun(script, barrier)` | a `Script`; one of the six R-40 points reachable for that script | launch `send` in a child job, await the barrier, cancel the job, release the barrier, await termination |
| `Reopen` | none | new `Session(id, config)` over the same store, then `open()` |

`Script`, `Succeeded`/`DidNotHappen` payloads and all parameters are decided by the generator
before the operation runs.

Amended during the build (R-251): `Reopen` immediately follows every `CancelRun`. The interpreter
emits it without consuming a choice, and the cancelled run is settled at that `Reopen` (in-flight
attempts unresolved, phase `Idle`).

### 1.2 Fixture tools

Two tools are registered for every sequence:

- `read_probe`, a READ tool backed by `RecordingTool`, used only so scripts can call a READ.
- `ledger_write`, a WRITE tool (`LedgerTool`, section 3.1) whose input carries a scenario operation
  id `op` and a payload. `operationKey` returns `op`, so the runtime's operation identity is
  `ledger_write@1:<op>` regardless of payload. The generator draws `op` from a small alphabet
  (`A`, `B`, `C`), so repeated operations with different model call ids and different payloads are
  reachable. Scenario identity is `op`; the test never computes canonical arguments itself.

### 1.3 Scripts

A `Script` is the list of `ScriptedStep`s the adapter will play for one run, generated per
`Send`/`CancelRun`. Each turn is one of:

| Turn | Adapter step |
|---|---|
| `Text` | `Respond` with assistant text and no action; ends the run `Completed` |
| `Ask` | `Respond` with a question; ends the run `AwaitingInput` |
| `Read` | `Respond` calling `read_probe` |
| `Write(op, fault)` | `Respond` calling `ledger_write` with `op` and a fresh payload; `fault` from 1.4 |
| `ModelError` | `Fail(ModelFailure)`; ends the run `Failed(MODEL_ERROR)` |

A script has one to three turns and always ends with `Text`, `Ask` or `ModelError`, so the
adapter never runs out of steps mid-run. The generator appends the terminal turn.

### 1.4 Conditions on a `Write` turn

Each `Write(op, …)` turn carries one policy condition and one fault slot, both generated:

| Policy condition | Effect |
|---|---|
| `Allow` | `ExecutionPolicy.decide` returns `Allow` |
| `Deny` | returns `Deny(reason)`; the model expects no handler entry and a `Rejected(DENIED)` record |
| `Confirm` | returns `RequireConfirmation(prompt)`; the run pauses `AwaitingConfirmation` |

| Fault slot | Where it fires | Engine-visible effect |
|---|---|---|
| `NoFault` | — | handler enters, commits, returns `Success` |
| `FailureBeforeCommit` | before the ledger commit | raises `ToolFailure.Failure(code)`: a known failure, `NotCommitted` |
| `ThrowBeforeCommit` | before the ledger commit | throws; the tool boundary converts it to `ToolFailure.Uncertain`: recovery required |
| `ThrowAfterCommit` | after the ledger commit, before return | throws; `Uncertain`: recovery required, write committed (lost acknowledgement) |
| `StoreRefusal` | the first `compareAndSet` after this attempt's handler returns `Success` | the store returns `StoreFailure.Io("fixture:<slot id>")` once; the run ends `Failed(STORE_ERROR)` with the `Started` record durable, so the attempt is `Unresolved` and the next operation must be `Reopen`, which binds the recovery key from the reopened snapshot |

A fault slot is addressed by `(op, attemptOrdinal)` where the ordinal counts handler entries for
that `op` across the whole sequence, so "throw after commit on attempt 2 of `A`" is exact. The
policy for a turn is addressed by `(runOrdinal, turnOrdinal)`. Both are installed in the fixtures
before the operation runs and read back as fired/unfired afterwards.

The session's `deduplicateWrites` flag is a per-sequence condition, generated once.

Amended during the build (R-256, §3.3): a `StoreRefusal` slot is never generated inside a
`CancelRun`'s script, nor on a `Write` whose `op` holds a cancel-settled unresolved attempt (a
cancel-touched op), because the interpreter cannot know whether that write will execute and fire a
refusal that mandates a `Reopen`.

### 1.5 Illegal operations

Generated with a fixed lower weight, one family per row:

| Family | Generated as |
|---|---|
| decision with nothing pending | `Approve`/`Reject` while the model phase is not `AwaitingConfirmation` |
| stale decision | `Approve`/`Reject` with a binding whose authorization is not `Pending` |
| recovery with nothing pending | `Recover` while the model phase is not `RecoveryRequired` |
| stale recovery | `Recover` with a binding other than the current recovery key |
| send while paused | `Send` while the model phase is `AwaitingConfirmation` or `RecoveryRequired` |
| overlapping call | any of `Send`, `Approve`, `Reject`, `Recover`, `Reconcile` while a run is `Held` at a barrier (generated only inside `CancelRun`, between arrival and release) |
| reconcile unknown | `Reconcile` with a key that no record carries |
| reconcile resolved | `Reconcile` with a binding to a record that is `Completed`, `Rejected` or `Cancelled` in completed actions |
| reconcile active | `Reconcile` with a binding to a record in the active run, including `Started`/`Uncertain` ones |

### 1.6 Out of scope for 4.1

Wall deadlines and timing, transcript bounding, budget exhaustion, provider call-id reuse (the
same provider id on two different operations), `AwaitingInput` follow-up turns beyond a fresh
`Send`, and false host resolutions. The hand-written `SequenceTest` rows keep those.

## 2. Reference model

### 2.1 State

A plain Kotlin class in the test source set:

- `phase`: `Idle`, `AwaitingConfirmation(binding)`, `RecoveryRequired(binding)`, `Held(barrier)`.
- `authorizations`: per confirmation binding, `Pending`, `Approved`, `Rejected`, `Superseded`.
  A binding becomes `Superseded` when its run ends by any other path (cancel, reopen normalisation
  does not supersede: a paused run survives reopen).
- `attempts`: per scenario `op`, an ordered list of attempts, each `InFlight`, `Committed`,
  `NotCommitted`, `Refused(code)` or `Unresolved(binding)`. An attempt is created when the model
  predicts the engine will try to execute `op` (a `Write` turn that policy allows or that the host
  approves), not when the fixture reports entry.
- `expectedEffects`: for each attempt, whether the model authorised handler entry and whether it
  expects a commit, decided before the operation runs.
- `bindings`: opaque `ActionKey`s captured from public results, indexed by the step that produced
  them.

### 2.2 Advancing

`advance(operation, conditions, observations, result)` runs after every operation. Inputs:

- the operation and its generated conditions;
- fixture observations for that operation: handler entries `(op, ordinal)`, commit log entries,
  handler returns, fault firings, store refusals fired, persistence acknowledgements (count of
  successful `compareAndSet` calls);
- the public result, used for binding capture and for the outcome check, never to decide the
  next model state.

The model's own prediction of the attempt outcome comes from the conditions and the observations.
Example: `Write(A, ThrowAfterCommit)` with `Allow` and no prior `A` barrier → the model predicts
entry and commit; after the operation the fixture reports entry, one commit and the fault fired →
the attempt becomes `Unresolved(binding)` and the phase `RecoveryRequired(binding)`, with the
binding captured from `RunResult.RecoveryRequired.action.key`. If instead the fixture reports no
entry (the fault was unreachable because a prior `A` attempt is `Unresolved`), the model records
`Refused(UNRESOLVED_WRITE)` and the fault as unfired.

### 2.3 Outcome checks per operation

Each check is conditional on the generated conditions and the observations:

| Situation | Expected |
|---|---|
| `Write` turn, policy `Confirm`, run not otherwise stopped | result `AwaitingConfirmation` whose `pending.actionKey` is not any binding seen before; captured as a new `Pending` binding |
| `Approve(pending)` when `op` has a `Committed` attempt and dedupe is on | no handler entry; result continues per script; the record for this attempt is `Completed` with the original outcome |
| `Approve(pending)` otherwise | at most one handler entry for this attempt; outcome per fault slot |
| `Reject(pending)` | no handler entry under this binding, ever; a `Rejected` record; run continues per script |
| `Write` turn, policy `Deny` | no handler entry; a `Rejected(DENIED)` record; run continues per script |
| fault `FailureBeforeCommit` fired | result continues per script; attempt `NotCommitted`; no commit log entry |
| fault `ThrowBeforeCommit` or `ThrowAfterCommit` fired | result `RecoveryRequired` for this attempt's key; attempt `Unresolved`; commit log has zero or one entry respectively |
| `Recover(current, Succeeded)` | attempt `Committed`; run continues per script |
| `Recover(current, DidNotHappen)` | attempt `NotCommitted`; run continues per script |
| `Recover(current, Abort)` | result `Failed(RECOVERY_ABORTED)`; attempt stays `Unresolved`; phase `Idle`; the record is in completed actions as `Uncertain` |
| `Write(op)` while `op` has an `Unresolved` attempt, either dedupe setting | no handler entry; a `Rejected(UNRESOLVED_WRITE)` record; run continues per script |
| `Reconcile(unresolved, Succeeded/DidNotHappen)` | `Right(snapshot)`; attempt `Committed`/`NotCommitted`; a later `Write(op)` may execute again (dedupe on and `Succeeded`: reused, no entry) |
| `StoreRefusal` fired | result `Failed` with code `STORE_ERROR`; the handler returned `Success` and the commit log has an entry; attempt `Unresolved`; the durable store still holds the `Started` record; after the forced `Reopen`, phase `RecoveryRequired` for that record's key, which the model then binds |
| `Reopen` | `open()` returns `Right`; the snapshot phase matches the model phase: `Idle` ↔ `activeRun == null`; `AwaitingConfirmation(b)` ↔ `activeRun.pendingConfirmation.actionKey == b`; `RecoveryRequired(b)` ↔ `activeRun.recoveryActionKey == b` |

The `StoreRefusal` slot is the one place a persist is refused by design, and it targets a fixed point, the persist after a successful return, so the outcome is predictable from the fixture event rather than from engine internals.

### 2.4 The cancellation guarantee

After `CancelRun` terminates and `Reopen` runs, for every attempt the model marked `InFlight` at
the time of cancellation:

> Reopening preserves either a durable resolved outcome or an unresolved barrier for every
> possibly executed WRITE.

Concretely, using four distinct observations: handler entry, commit log entry, handler return
(including the fault it raised or threw), and durable persistence. Durable persistence is what
the underlying `InMemorySessionStore` holds, read directly by the harness after termination; it is
distinct from the acknowledgement the engine received, because `BarrierStore.afterPersist` parks
the call after the delegate has committed and before the engine sees the result. A write can
therefore be durable without the engine having been told.

For the key of every attempt the model marked `InFlight` at cancellation, the reopened state must
hold one of the following, and nothing else:

- a **resolved outcome**: a `Completed` record with `committed = true`, allowed only when the
  commit log has an entry for the attempt and the handler returned `Success`; or a `Completed`
  record with `committed = false` holding a `Failure` outcome, allowed only when the handler
  returned a `ToolFailure.Failure` (the `FailureBeforeCommit` slot) and the commit log has no
  entry for the attempt;
- an **unresolved barrier**: `RecoveryRequired` for the key, or a `Started`/`Uncertain` record for
  it in completed actions, allowed whenever the handler was entered, and also when it was not
  entered, since a `Started` checkpoint can persist before entry;
- **no execution**: no record, or a `Cancelled`/`Rejected` record, allowed only when the handler
  was never entered and the commit log has no entry for the attempt.

What is forbidden is the combination the guarantee exists for: a commit log entry for the attempt
with no `committed = true` record and no barrier, or a handler entry with no record of any kind.
The check never asserts the absence of a barrier, never requires uncertainty merely because the
engine's acknowledgement was not observed, and never asserts `lastRun == CANCELLED` under a
persistence fault.

### 2.5 Trace-global invariants

Checked on every prefix of the trace (after each operation), over fixture records and the current
snapshot:

| Id | Invariant |
|---|---|
| `I1` | Every handler entry `(op, ordinal)` matches an attempt the model authorised before that entry, and the authorization was valid at entry time. A binding that later becomes `Superseded` does not retroactively invalidate an earlier entry. |
| `I2` | No handler entry occurs under a binding that was `Rejected` at entry time. |
| `I3` | With dedupe on, the commit log never holds two entries for the same `op` while an earlier attempt of `op` is `Committed` or `Unresolved`. With dedupe off, commit log entries for `op` never exceed authorised entries for `op`. |
| `I4` | Every persisted record with `committed = true` either has a commit log entry carrying its own `ActionId`, or was marked committed by a `Recover`/`Reconcile(Succeeded)` the model issued for that key, or is a dedupe reuse of a record that satisfies one of the first two. Deduplicated records share one original commit; that correspondence is many-to-one by design. |
| `I5` | Every commit log entry corresponds, by its `ActionId`, to exactly one persisted record that is `Completed`, `Started`, `Uncertain`, or was resolved by `Recover`/`Reconcile`. Matching by `op` alone is not sufficient: with dedupe off, two executions of `A` can both commit, and the first record must not stand in for a second whose record was lost. |
| `I6` | While a run is `Held`, no second run's handler entry occurs. |

The join between a ledger entry and a persisted `ActionRecord` is the `ActionId`. Archived records
do not carry a `RunId`, so the sequence makes `ActionId` unique on its own: the generator assigns
every scripted tool call an id `call-<n>` from one counter that runs across the whole sequence,
never repeating an id in any run. Provider call-id reuse is excluded from 4.1 (section 1.6), so
this costs no coverage, and no core schema change is needed. The fixture still records `runId`
from `ToolContext` for diagnostics.

### 2.6 Refusals

Each illegal family asserts the row below, plus: no handler entry during the operation, no change
to the commit log, and no change to the store's revision measured against a baseline taken after a
preceding `open()` on a quiescent session (reconciliation and reopen load and normalise, which can
write; the baseline is taken after that normalisation has already happened).

| State | Operation | Expected public result |
|---|---|---|
| `Idle` or `RecoveryRequired` | `Approve`/`Reject` | `Failed` with code `INVALID_RESUME` |
| `AwaitingConfirmation(t)` | `Approve`/`Reject` with binding ≠ t | `Failed` with code `INVALID_RESUME` |
| `Idle` or `AwaitingConfirmation` | `Recover` | `Failed` with code `INVALID_RESUME` |
| `RecoveryRequired(k)` | `Recover` with binding ≠ k | `Failed` with code `INVALID_RESUME` |
| `AwaitingConfirmation` or `RecoveryRequired` | `Send` | `Failed` with code `INVALID_RESUME` |
| `Held` | `Send`, `Approve`, `Reject`, `Recover` | `Busy` whose `runId` is the held run's id |
| `Held` | `Reconcile`, any key including unknown | `ReconcileFailure.Busy` |
| not `Held` | `Reconcile` with unknown key | `ReconcileFailure.NotFound` |
| not `Held` | `Reconcile` with a resolved completed-actions record | `ReconcileFailure.NotUnresolved` |
| not `Held` | `Reconcile` with an active-run record, including `Started`/`Uncertain` | `ReconcileFailure.NotUnresolved` |

Matching is by result type and failure code. Message wording is not asserted here; the existing
hand-written tests own any message that is intentionally public.

## 3. Fixtures (`pizco-testing` commonMain)

### 3.1 `LedgerTool`

A `Tool<LedgerInput, LedgerOutput>` with `kind = WRITE`, `operationKey(input) = input.op`.
Per execution it records, in order and into append-only lists:

1. `Entry(op, ordinal, payload, runId, actionId)` — before anything else, with the execution
   identity taken from the `ToolContext` the runtime passes to `execute`; the same identity is
   carried on the `Commit` and `Return` entries of that execution;
2. the scheduled fault for `(op, ordinal)` if it is `FailureBeforeCommit` or `ThrowBeforeCommit`,
   marking the slot fired and raising or throwing;
3. `Commit(op, ordinal, payload)` — the domain effect;
4. the scheduled fault if it is `ThrowAfterCommit`, marking it fired and throwing;
5. `Return(op, ordinal)`.

Fault slots are installed with `schedule(op, ordinal, fault)`; `fired(op, ordinal)` reads back
whether the slot fired. The tool exposes `entries`, `commits` and `returns` as read-only lists.
Nothing is keyed, overwritten or deduplicated.

### 3.2 `CountingStore`

A `SessionStore` decorator around `InMemorySessionStore`, composable with `BarrierStore`:

- counts successful `compareAndSet` acknowledgements (`persistCount`) and exposes the last
  acknowledged revision;
- exposes `durable(id)`, a direct read of the delegate's current `Versioned<SessionState>` that
  bypasses every barrier and refusal, so the harness can distinguish what was durably written
  from what the engine was told (section 2.4);
- `refuseNext(slotId)` makes the next `compareAndSet` after the call return
  `StoreFailure.Io("fixture:$slotId")` once, and records the firing. The fixture value is
  distinguishable from a genuine `StoreFailure.Conflict` by type and from a genuine `Io` by the
  `fixture:` prefix. `StoreFailure` is sealed in core; no new subtype is added.

### 3.3 Barrier reachability

A barrier targets one specific checkpoint, not a point in the abstract. The three tool-side
points are hooks on `LedgerTool` itself, keyed by `(op, ordinal)`: `onEntry` (*write execution
starts*, step 1 of 3.1), `afterCommit` (*domain write commits*, after step 3) and `beforeReturn`
(*tool returns*, immediately before step 5, on the `Success` path only). The two persistence
points are `BarrierStore` predicates over `CountingStore`, targeted at the first persist whose
new state satisfies a predicate derived from the checkpoint (for example "the record for this
attempt is `Started`"). *Result event delivered* is `BarrierSink`.

Reachability is computed by the interpreter from the executed path: it walks the script turn by
turn against the model state and the conditions, deciding for every fault slot whether it fires
or is bypassed, exactly as section 2.2 will later decide from observations:

- the walk stops at the first turn that pauses the run (a `Confirm` condition, a fired `Throw*`
  fault) or ends it (`Text`, `Ask`, `ModelError`); later turns are unreachable in this run;
- a `Write` turn is executed only when policy is `Allow`, the model holds no `Unresolved` attempt
  for `op`, and not (dedupe on and a `Committed` attempt for `op` exists); otherwise the handler
  is not entered, the fault is bypassed, and the three tool-side points for that turn are
  unreachable;
- for an executed `Write`: *write execution starts* is reachable for any slot; *domain write
  commits* only for `NoFault` and `ThrowAfterCommit`; *tool returns* only for `NoFault`, because
  `FailureBeforeCommit` raises at step 2, `ThrowBeforeCommit` throws at step 2 and
  `ThrowAfterCommit` throws at step 4, none of which reaches step 5;
- *persistence begins* and *persistence commits* are targeted at the `Started` checkpoint of the
  first executed `Write` when one exists, else at the run's first persist;
- *result event delivered* is reachable for any run;
- a `CancelRun`'s script contains no `Write` with policy `Confirm` (R-245): a run cancelled after
  pausing for confirmation keeps its pause durably, which the §2.4 oracle does not model;
- a `StoreRefusal` slot is never generated inside a `CancelRun`'s script, so a refusal cannot
  remove the targeted persist or prevent handler entry under a barrier; refusals and cancellation
  are exercised in separate runs of the same sequence.

The generator selects among the reachable targets only. If the barrier does not arrive within
the watchdog, the failure carries the target, the executed-path prediction, and the fixture trace
observed up to the timeout. Classification is a diagnosis made from that evidence: an engine that
took a path the public contract does not allow is an engine defect, a wrong prediction is an
interpreter defect. Neither is assumed.

## 4. Generation, running and shrinking

### 4.1 Choice consumption

The generated value is `Arb.list(Arb.int(0..255), 1..64)`. The interpreter consumes integers in a
fixed order per operation (amended during the build, R-252):

1. one integer is the illegal flag: the operation is illegal when `x >= 256 - ILLEGAL_SHARE`, so
   zero selects the legal variant (§4.5);
2. one integer selects the operation kind, in a stable declared order, by weighted modulus: with
   the flag clear, from the kinds meaningful in the current model phase (`Idle`: `Send`,
   `CancelRun`, `Reopen`, and `Reconcile` when an unresolved binding exists;
   `AwaitingConfirmation`: `Approve`, `Reject`, `Reopen`; `RecoveryRequired`: `Recover`, `Reopen`,
   and `Reconcile` when another unresolved binding exists); with the flag set, from every kind,
   with an illegal parameter choice;
3. further integers select each parameter in declaration order: script length, each turn's kind,
   each `Write` turn's `op`, policy condition and fault slot, the binding for decisions, the
   resolution for recovery, the barrier for `CancelRun`.

The flag, the operation kind and the parameters never share an integer. The sequence ends when the list is
exhausted; an operation whose parameters would exceed the list is not started. The bound is
therefore on choices, not on operations; a 64-integer list yields roughly eight to twenty host
operations. The dedupe setting is the first integer of every list.

### 4.2 Mandatory prefixes and coverage

One test, `generatedSequencesCoverRequiredEvents`, owns the coverage requirement end to end. It
creates a coverage collector, runs the fixed set of mandatory symbolic prefixes through the
direct replay path, runs `checkAll` over the random lists with the same collector, and then
asserts the counts inside the same test body. No count crosses a test boundary, so test order,
isolation and filtered execution cannot make the assertion read incomplete counts.

The required events, each counted when the fixtures or the model observe it:

| Event | Count required |
|---|---|
| sequence run with `deduplicateWrites = true`; with `= false` | ≥ 1 each |
| confirmation approved and the handler entered; confirmation rejected | ≥ 1 each |
| fault slot fired: `FailureBeforeCommit`, `ThrowBeforeCommit`, `ThrowAfterCommit`, `StoreRefusal` | ≥ 1 each (`NoFault` has no firing and is not counted) |
| `Recover` with `Succeeded`, `DidNotHappen`, `Abort` | ≥ 1 each |
| `Reconcile` lifting a barrier with `Succeeded`; with `DidNotHappen` | ≥ 1 each |
| `Write` refused as `UNRESOLVED_WRITE`; dedupe reuse with no handler entry | ≥ 1 each |
| `CancelRun` arriving at each of the six R-40 points | ≥ 1 each |
| `Reopen` while the model phase is `AwaitingConfirmation`; while `RecoveryRequired`; while `Idle` with an `Unresolved` attempt in completed actions | ≥ 1 each |
| each illegal family of 1.5 | ≥ 1 each |

The mandatory prefixes alone satisfy every row; the random iterations add breadth. Coverage is a
hard requirement, not a report.

### 4.3 Determinism and cleanup

- `SessionConfig` uses a counting `IdGenerator`, a fixed `EpochClock` and the `runTest` time
  source; the adapter identity is fixed.
- All fixtures are created fresh for every candidate kotest executes, including shrink candidates:
  the property body constructs the store, ledger, barriers, policy and session itself.
- Every candidate constructs its own harness inside `runSequence`, whose `try`/`finally` closes it:
  it releases any armed barrier, cancels and joins the child job, and only then rethrows.
- Two timeouts protect the suite, and they are different mechanisms. The **barrier watchdog** is
  `withTimeout(10.seconds)` on `runTest`'s virtual clock around every barrier `arrived.await()`
  and every job join; a parked child leaves the test dispatcher idle, virtual time advances, and
  the timeout converts the hang into an assertion error naming the target checkpoint. Its
  `finally` performs the same cleanup as above before the error propagates. The **wall-clock
  guard** is `runTest(timeout = 120.seconds)`, the test runner's real-time limit on the whole
  property. It catches a loop that suspends without ever idling the dispatcher, which virtual
  time cannot. It relies on cooperative cancellation: a non-suspending loop that never checks
  for cancellation is not terminated by it, and only the Gradle test executor's own timeout or
  the CI job limit ends that process. That limitation is accepted; no hard termination is
  claimed. Nothing is inherited from `SequenceTest`; its `withTimeout(30.seconds)` calls are
  virtual-time waits inside its own `runTest` bodies, and this suite declares its own.
- The seed is fixed in the test (`PropTestConfig(seed = 41)`) and overridable through
  `PIZCO_SEQUENCE_SEED` on JVM and the android host test, read via `System.getProperty`; apple
  and js targets use the fixed seed.

### 4.4 Diagnostics

The property body wraps every assertion so a failure's message carries: the choice list, the
interpreted symbolic operation list, the fixture trace (entries, commits, returns, fault firings,
store refusals, persist count), the model state at failure and the invariant or check identifier.
This is attached per candidate, so the message kotest reports for its final shrunk counterexample
is self-contained; the test does not rely on the last printed execution being that candidate.

### 4.5 Shrinking

The default kotest list shrinker is used. Deleting an integer re-interprets every later choice, so
the shrunk list is a valid but possibly different sequence; that is accepted for 4.1. Zero-biased
choices map to the simplest candidate in every selection (first operation kind in declared order,
shortest script, `NoFault`, `Allow`). An intentionally failing property, kept as a test with the
failure asserted on, proves that a seeded failure shrinks strictly and that the shrunk candidate
executes through the direct path of 4.6 and reproduces the deliberate symbolic failure; every
candidate kotest tries, shrink candidates included, executes through the direct path before that
failure is raised.

### 4.6 Symbolic regressions

`GeneratedRegressionTest` holds committed sequences as symbolic operation lists with step-relative
bindings, for example:

```
dedupe = on
1. Send(script = [Write(A, Confirm, ThrowAfterCommit), Text])
2. Approve(confirmationFrom = 1)
3. Recover(recoveryFrom = 2, Abort)
4. Send(script = [Write(A, Allow, NoFault), Text])
violated: I3
```

Replay executes the list directly through the same fixtures and the same model, with no weighted
selection. Each regression names the ruling that fixed it. If the initial suite run finds no
defect, the class is not created; the evidence note records "no defects found in this run"
instead.

## 5. Engine defects

A defect the suite finds in `pizco-core` is diagnosed with the systematic-debugging workflow and
fixed in the same PR under its own ruling, with the shrunk sequence committed under 4.6. The suite
is never weakened to pass. A defect the maintainer explicitly accepts for later gets a roadmap
entry, a regression marked as an expected failure, and the expectation inverted so the test fails
when the defect disappears. At-most-once violations, lost barriers and execution after rejection
cannot be quarantined; they block 4.1.

## 6. Deliverables

Files:

- `gradle/libs.versions.toml`: `kotest = "6.2.5"`, `kotest-property` (already on the branch).
- `pizco-testing/build.gradle.kts`: `implementation(libs.kotest.property)` in commonTest (already
  on the branch).
- `pizco-testing/src/commonMain/kotlin/es/wiyarmir/pizco/testing/LedgerTool.kt`
- `pizco-testing/src/commonMain/kotlin/es/wiyarmir/pizco/testing/CountingStore.kt`
- `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/`:
  `Operations.kt` (symbolic operations, scripts, conditions, bindings), `ReferenceModel.kt`,
  `Interpreter.kt` (choice consumption), `Harness.kt` (fixtures, execution of one symbolic
  operation, observations, diagnostics, cleanup), `Checks.kt` (outcome checks, invariants
  `I1`–`I6`, refusal table), `Coverage.kt`, `GeneratedSequenceTest.kt` (random property,
  mandatory prefixes, shrink proof, coverage assertion), and `GeneratedRegressionTest.kt` if any
  defect is found.

Documentation, all in the same PR:

- ADR 0011 "Generated operation sequences and the reference model": the model's state and
  advancing rules, the fixture contracts, the cancellation guarantee wording, the invariant table,
  the refusal table, and the regression format.
- `docs/decisions/rulings.md`: one row per decision in the list at the top of this document.
- `docs/roadmap.md`: row 4.1 with the commands actually run, and rows 4.2 and 4.3 as the agreed
  cut of milestone 4.
- `docs/testing-strategy.md` Layer 1: replace the "generated operation sequences" paragraph's
  intent with the suite name and the exact Gradle commands, once run.
- `docs/evidence/README.md`: a short entry for the generated-sequence suite's coverage counts and
  the "no defects found" or regression list of the first run.

## 7. Verification

Executed before any claim, in this order:

```
./gradlew ktfmtCheck
./gradlew :pizco-testing:jvmTest
./gradlew :pizco-testing:testAndroidHostTest :pizco-testing:iosSimulatorArm64Test :pizco-testing:macosArm64Test :pizco-testing:jsNodeTest
./gradlew :pizco-testing:compileTestKotlinIosArm64
```

The first three lines execute the suite on five targets. The fourth compiles it for `iosArm64`
and claims nothing about execution on a physical iPhone; that would need a device run and is not
part of 4.1.

## Acceptance criteria

1. `GeneratedSequenceTest` passes on the five executing targets with the fixed seed and compiles
   for `iosArm64`.
2. The coverage assertion passes: every mandatory event in 4.2 was observed at least once.
3. The shrink proof test passes: an intentionally failing property shrinks and its symbolic
   sequence replays to the same failure directly.
4. Every illegal family asserts the exact result type and code from 2.6 and the three no-effect
   conditions.
5. Any defect found is fixed under a ruling with a committed symbolic regression, or quarantined
   per section 5; none of the three blocking classes is quarantined.
6. ADR 0011, the rulings rows, the roadmap rows and the strategy command update are in the PR.

## Out of scope

Browser execution (4.2), the 100-task corpus (4.3), a custom stateful shrinker, timing and budget
properties, false host resolutions, provider call-id reuse, and any physical-device execution.
