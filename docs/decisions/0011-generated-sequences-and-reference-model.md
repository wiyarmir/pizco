# 0011: Generated operation sequences and the reference model

- Status: Accepted
- Date: 2026-10-07

## Context

Layer 1 of the [testing strategy](../testing-strategy.md) asks, once the hand-written scenarios
work, for generated operation sequences driven by a small independent reference state machine:
send, approve, reject, cancel, recover and reopen, with explicit preconditions, a failing sequence
shrunk into a minimal regression, and a model that checks observable invariants rather than copying
the engine. Milestones 1.2 and 1.3 built the hand-written `SequenceTest` rows and the barrier
fixtures (R-40); the generated layer was left to milestone 4 ("broaden evidence"), the same
milestone R-04 deferred the browser runner to.

Milestone 4 is cut into 4.1 (this ADR), 4.2 (browser runner and consumer) and 4.3 (held-out
100-task corpus), one branch and one PR each. The binding design is
`docs/superpowers/specs/2026-10-07-m4-1-generated-sequences-design.md`; the rulings taken while
building it are R-243…R-269 in [rulings.md](rulings.md).

## Decision

One generated-sequence suite, `GeneratedSequenceTest` in `pizco-testing` commonTest, drives
`Session` through its public API with randomly chosen host operations, controlled fault outcomes
and generated policy conditions, and checks the public guarantees of
[ADR 0002](0002-core-execution-contract.md) and [ADR 0004](0004-operation-identity-and-replay-barriers.md)
against effects recorded by independent fixtures.

- **The model guides generation; checks are host-observable outcomes plus trace-global
  invariants.** The model advances from generated operations, their scheduled fault or policy
  condition, and fixture observations. It never reads `SessionSnapshot` to advance. It may capture
  an opaque identifier (a confirmation's `ActionKey`, a recovery key) from a public result after it
  has independently predicted that the confirmation or recovery is required; that is learning a
  binding, not learning behaviour.
- **Generation and shrinking use `io.kotest:kotest-property` 6.2.5**, commonTest of
  `pizco-testing` only, independently of the kotest test framework; assertions stay on
  `kotlin.test`. The pin was verified on all five executing targets and the `iosArm64` test compile
  before it became binding.
- **The generated value is a choice list**, `Arb.list(Arb.int(0..255), 1..64)`, interpreted against
  the model into a symbolic operation list. Shrinking is kotest's default list shrinker.
- **Faults are scheduled up front and observed independently.** A scheduled fault that is never
  reached (policy denied the call, dedupe reused an outcome, the run stopped first) is unfired and
  the model advances as if it did not exist.
- **Policy decisions are generated conditions, not faults.** Denial and confirmation are supported
  behaviour.
- **Recovery answers agree with the ledger.** After an observed commit the generator produces
  `Succeeded`; after a verified absence, `DidNotHappen`; `Abort` in either case. False host
  resolutions are out of scope: the engine cannot defend its dedupe invariants against a host that
  lies.
- **Illegal operations are generated deliberately** and assert the documented refusal by result
  type and failure code, plus three no-effect conditions.
- **Regressions are symbolic**: operation lists with step-relative bindings, replayed directly.
- **Known safety defects do not become green CI.** At-most-once violations, lost barriers and
  execution after rejection block the milestone and cannot be quarantined.

### Operations

| Operation | Meaning |
|---|---|
| `Send(script)` | `Session.send(text)` with the scripted adapter programmed for that run |
| `Approve(confirmation)` / `Reject(confirmation)` | `Session.resume(...)` with a binding captured at an earlier step, or `Unknown` |
| `Recover(recovery, resolution)` | `Session.recover(key, resolution)`; `Succeeded`, `DidNotHappen` or `Abort` |
| `Reconcile(target, resolution)` | `Session.reconcile(key, resolution)`; `Succeeded` or `DidNotHappen` |
| `CancelRun(script, barrier, overlap)` | launch `send` in a child job, await the barrier, optionally issue an overlapping call, cancel the job, release the barrier, await termination |
| `Reopen` | new `Session(id, config)` over the same store, then `open()`; session recreation, not process death |

A script is one to three turns (`Read`, `Write(op, policy, fault)`) ending in `Text`, `Ask` or
`ModelError`. `Write` calls `ledger_write` with a scenario `op` drawn from `A`, `B`, `C`; the
tool's `operationKey` is `op`, so repeated operations with different call ids and payloads are
reachable. Every scripted tool call gets an id `call-<n>` from one counter across the whole
sequence, so an `ActionId` is unique within a sequence and joins ledger entries to persisted
records without a core schema change. `deduplicateWrites` is generated once per sequence.

## Model state and advancing rules

The model is a plain Kotlin class in the test source set (`ReferenceModel`):

- `phase`: `IDLE`, `AWAITING_CONFIRMATION`, `RECOVERY_REQUIRED`, `HELD`.
- `authorizations`: per confirmation binding, `PENDING`, `APPROVED`, `REJECTED`, `SUPERSEDED`. A
  binding is superseded when its run ends by any other path; reopen does not supersede, since a
  paused run survives reopen.
- `attempts`: per scenario `op`, an ordered list of `Attempt`s with status `IN_FLIGHT`,
  `COMMITTED`, `NOT_COMMITTED`, `REFUSED`, `UNRESOLVED` or `REUSED`. An attempt is created when the
  model predicts the engine will try to execute `op` (a `Write` turn that policy allows or the host
  approves), not when the fixture reports entry. Each attempt also carries:
  - `entered`: whether a handler entry was observed (or, in simulation, predicted). Ordinals count
    entries only, matching the ledger, whatever status a later settlement gives the attempt; a
    never-entered attempt can settle as `UNRESOLVED` after a cancel because a `Started` checkpoint
    can persist before entry.
  - `authorizedBy`: for an approved write, the confirmation step whose authorization permitted it.
    It attaches to the approved write's own attempt only.
  - `committed` and `keyStep` (the step whose captured key identifies the attempt's record).
- `bindings`: opaque `ActionKey`s captured from public results, indexed by the step that produced
  them.

`advance` runs after every operation, from the operation and its generated conditions, the fixture
observations for that operation (handler entries `(op, ordinal)`, commit log entries, handler
returns, fault firings, store refusals fired, persist acknowledgements), and the public result, used
for binding capture and the outcome check, never to decide the next model state. Example:
`Write(A, ThrowAfterCommit)` with `Allow` and no prior `A` barrier predicts entry and commit; if the
fixture then reports entry, one commit and the fault fired, the attempt becomes `UNRESOLVED` and the
phase `RECOVERY_REQUIRED`, with the binding captured from `RunResult.RecoveryRequired.action.key`.
If instead the fixture reports no entry, the model records `REFUSED(UNRESOLVED_WRITE)` and the fault
as unfired.

After a cancel, whenever the §2.4 verdict for an attempt is `UNRESOLVED`, the harness binds that
attempt's durable record key (`activeRun.recoveryActionKey`, or the `Started`/`Uncertain` record's
key in completed actions) at the reopen step, so a later `Recover` or `Reconcile` can target it.

## Fixture contracts

Both fixtures live in `pizco-testing` commonMain.

**`LedgerTool`** is a `Tool<LedgerInput, LedgerOutput>` named `ledger_write`, `kind = WRITE`,
`operationKey(input) = input.op`. Per execution it appends, in order:

1. `LedgerEvent.Entry(op, ordinal, actionId, runId, payload)`, with the execution identity taken
   from the `ToolContext`; the same identity is carried on the later events of that execution;
2. if the slot for `(op, ordinal)` is `FAILURE_BEFORE_COMMIT` or `THROW_BEFORE_COMMIT`, a `Fault`
   event, then it raises `ToolFailure.Failure` or throws `LedgerFaultException`;
3. `Commit(op, ordinal, ...)`, the domain effect;
4. if the slot is `THROW_AFTER_COMMIT`, a `Fault` event, then it throws;
5. `Return(op, ordinal, ...)`.

`schedule(op, ordinal, fault)` installs a slot; `fired(op, ordinal)` reads it back;
`unschedule(op, ordinal)` removes a slot that has not fired. After a `CancelRun` terminates, the
harness unschedules every slot it scheduled for that step that did not fire, so an unreached slot
cannot fire on a later attempt with the same `(op, ordinal)`. `onEntry`, `afterCommit` and
`beforeReturn` return barriers keyed by `(op, ordinal)`. `events`, `entries`, `commits` and
`returns` are read-only; nothing is keyed, overwritten or deduplicated, so a runtime
duplicate-write defect is visible. `read_probe`, a `RecordingTool`, is the READ tool scripts call.

**`CountingStore`** is a `SessionStore` decorator, composable under `BarrierStore`:

- `persistCount` counts successful `compareAndSet` acknowledgements; `lastAcknowledgedRevision`
  is the last acknowledged revision;
- `durable(id)` reads the delegate's current `Versioned<SessionState>` directly, bypassing the
  refusal, the counts and any barrier wrapped above it, so the harness can tell what was durably
  written from what the engine was told. It returns null only when the delegate holds nothing; a
  delegate load failure throws `IllegalStateException("durable read failed: ...")` instead of
  reading as absent;
- `refuseNext(slotId)` makes the next `compareAndSet` return `StoreFailure.Io("fixture:<slotId>")`
  once and records it in `refusals`. The `fixture:` prefix distinguishes it from a genuine `Io`;
  `StoreFailure` gains no subtype.

**Barrier reachability.** The three tool-side R-40 points are `LedgerTool`'s hooks (*write
execution starts*, *domain write commits*, *tool returns*); the two persistence points are
`BarrierStore` predicates over `CountingStore`, targeted at the `Started` checkpoint of the first
executed `Write` when one exists, else the run's first persist; *result event delivered* is
`BarrierSink`. The interpreter offers only reachable targets: *write execution starts* for any
executed write, *domain write commits* only for `NoFault` and `ThrowAfterCommit`, *tool returns*
only for `NoFault`. The held run's id is observed at the barrier itself: the `activeRun.runId` of
the state passed to `compareAndSet` for the persistence points, the `Entry.runId` for tool-side
points, the `RunFinished.runId` the sink sees for result delivery; the snapshot is a cross-check
only.

## Outcome checks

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

The `StoreRefusal` slot is the one place a persist is refused by design. It targets the first
`compareAndSet` after this attempt's handler returns `Success`, so its outcome is predictable from
the fixture event rather than from engine internals, and the next operation must be `Reopen`; a
hand-written sequence that does anything else fails as `MALFORMED`.

## Cancellation guarantee

After `CancelRun` terminates and `Reopen` runs, for every attempt the model marked `InFlight` at
the time of cancellation:

> Reopening preserves either a durable resolved outcome or an unresolved barrier for every
> possibly executed WRITE.

Four distinct observations are used: handler entry, commit log entry, handler return (including the
fault it raised or threw), and durable persistence. Durable persistence is what the underlying
`InMemorySessionStore` holds, read directly through `CountingStore.durable` after termination; it is
distinct from the acknowledgement the engine received, because `BarrierStore.afterPersist` parks
the call after the delegate has committed and before the engine sees the result.

For the key of every such attempt, the reopened state must hold one of the following, and nothing
else:

- a **resolved outcome**: a `Completed` record with `committed = true`, allowed only when the
  commit log has an entry for the attempt and the handler returned `Success`; or a `Completed`
  record with `committed = false` holding a `Failure` outcome, allowed only when the handler
  returned a `ToolFailure.Failure` and the commit log has no entry for the attempt;
- an **unresolved barrier**: `RecoveryRequired` for the key, or a `Started`/`Uncertain` record for
  it in completed actions, allowed whenever the handler was entered, and also when it was not
  entered, since a `Started` checkpoint can persist before entry;
- **no execution**: no record, or a `Cancelled`/`Rejected` record, allowed only when the handler
  was never entered and the commit log has no entry for the attempt.

What is forbidden is a commit log entry for the attempt with no `committed = true` record and no
barrier, or a handler entry with no record of any kind. The check never asserts the absence of a
barrier, never requires uncertainty merely because the engine's acknowledgement was not observed,
and never asserts `lastRun == CANCELLED` under a persistence fault.

## Invariants

Checked after every operation, over fixture records and the current snapshot. I4 and I5 apply to
`ledger_write` (WRITE) records only; `read_probe` records have no commit log.

| Id | Invariant |
|---|---|
| `I1` | Every handler entry `(op, ordinal)` matches an attempt the model authorised before that entry, and the authorization was valid at entry time. A binding that later becomes `Superseded` does not retroactively invalidate an earlier entry. |
| `I2` | No handler entry occurs under a binding that was `Rejected` at entry time. |
| `I3` | With dedupe on, the commit log never holds two entries for the same `op` while an earlier attempt of `op` is `Committed` or `Unresolved`. With dedupe off, commit log entries for `op` never exceed authorised entries for `op`. |
| `I4` | Every persisted WRITE record with `committed = true` either has a commit log entry carrying its own `ActionId`, or was marked committed by a `Recover`/`Reconcile(Succeeded)` the model issued for that key, or is a dedupe reuse of a record that satisfies one of the first two. |
| `I5` | Every commit log entry corresponds, by its `ActionId`, to exactly one persisted WRITE record that is `Completed`, `Started`, `Uncertain`, or was resolved by `Recover`/`Reconcile`. Matching by `op` alone is not sufficient. |
| `I6` | While a run is `Held`, no second run's handler entry occurs. |

## Refusals

Each illegal family asserts the row below, plus: no handler entry during the operation, no change
to the commit log, and no change to the store's revision measured against a baseline taken on a
quiescent, already-opened session. `runSequence` calls `open()` once before step 1, so the
create-on-first-load persist is never charged to a refused operation.

| State | Operation | Expected public result |
|---|---|---|
| `Idle` or `RecoveryRequired` | `Approve`/`Reject` | `Failed` with code `INVALID_RESUME` |
| `AwaitingConfirmation(t)` | `Approve`/`Reject` with binding ≠ t | `Failed` with code `INVALID_RESUME` |
| `Idle` or `AwaitingConfirmation` | `Recover` | `Failed` with code `INVALID_RESUME` |
| `RecoveryRequired(k)` | `Recover` with binding ≠ k | `Failed` with code `INVALID_RESUME` |
| `AwaitingConfirmation` or `RecoveryRequired` | `Send` (or a `CancelRun`, executed as a plain `send`) | `Failed` with code `INVALID_RESUME` |
| `Held` | `Send`, `Approve`, `Reject`, `Recover` | `Busy` whose `runId` is the held run's id |
| `Held` | `Reconcile`, any key including unknown | `ReconcileFailure.Busy` |
| not `Held` | `Reconcile` with unknown key | `ReconcileFailure.NotFound` |
| not `Held` | `Reconcile` with a resolved completed-actions record | `ReconcileFailure.NotUnresolved` |
| not `Held` | `Reconcile` with an active-run record, including `Started`/`Uncertain` | `ReconcileFailure.NotUnresolved` |

Matching is by result type and failure code; message wording is owned by the hand-written tests.

## Generation

The dedupe setting is the first integer of every list. Then, per operation, the interpreter
consumes integers in a fixed order and never shares one between decisions:

1. **the illegal flag**: illegal when `x >= 256 - ILLEGAL_SHARE` (`ILLEGAL_SHARE = 32`), so zero
   selects the legal variant;
2. **the kind**, by weighted modulus in a stable declared order. With the flag clear, from the
   kinds meaningful in the model's phase: `IDLE` → `Send`, `CancelRun`, `Reopen`, and `Reconcile`
   when an unresolved binding exists; `AWAITING_CONFIRMATION` → `Approve`, `Reject`, `Reopen`;
   `RECOVERY_REQUIRED` → `Recover`, `Reopen`, and `Reconcile` when another unresolved binding
   exists. With the flag set, from every kind, with an illegal parameter choice. A pending reopen
   admits only `Reopen`;
3. **the parameters** in declaration order: script length, each turn's kind, each `Write` turn's
   `op`, policy and fault slot, the binding, the resolution, the barrier and, for an illegal
   `CancelRun`, the overlapping call.

`Reopen` immediately follows every `CancelRun`, emitted without consuming a choice; the cancelled
run is settled there (in-flight attempts unresolved, phase idle). A `CancelRun` script contains no
`Confirm` write and no `StoreRefusal` slot, and no `StoreRefusal` is drawn for an `op` that holds a
cancel-settled unresolved attempt. A `CancelRun` drawn outside `IDLE` is built as a `Send`. The
sequence ends when the list is exhausted; an operation whose parameters would exceed it is not
started, so a 64-integer list yields roughly eight to twenty host operations.

The seed override is passed as `./gradlew :pizco-testing:jvmTest -DPIZCO_SEQUENCE_SEED=<seed>` and
forwarded to the test tasks by `pizco-testing/build.gradle.kts`.

## Coverage

One test, `generatedSequencesCoverRequiredEvents`, owns the requirement end to end: it runs the 19
`MandatoryPrefixes` through the direct replay path, asserts that they alone cover every event, runs
`checkAll` over 200 random lists (seed 41, overridable on JVM and the android host test through `PIZCO_SEQUENCE_SEED`) with
the same `Coverage` collector, and asserts again in the same test body.

| Event | Count required |
|---|---|
| sequence run with `deduplicateWrites = true`; with `= false` | ≥ 1 each |
| confirmation approved and the handler entered; confirmation rejected | ≥ 1 each |
| fault slot fired: `FailureBeforeCommit`, `ThrowBeforeCommit`, `ThrowAfterCommit`, `StoreRefusal` | ≥ 1 each |
| `Recover` with `Succeeded`, `DidNotHappen`, `Abort` | ≥ 1 each |
| `Reconcile` lifting a barrier with `Succeeded`; with `DidNotHappen` | ≥ 1 each |
| `Write` refused as `UNRESOLVED_WRITE`; dedupe reuse with no handler entry | ≥ 1 each |
| `CancelRun` arriving at each of the six R-40 points | ≥ 1 each |
| `Reopen` while `AwaitingConfirmation`; while `RecoveryRequired`; while `Idle` with an `Unresolved` attempt | ≥ 1 each |
| each illegal family: decision with nothing pending, stale decision, recovery with nothing pending, stale recovery, send while paused, overlapping call (`Busy`), overlapping reconcile (`ReconcileFailure.Busy`), reconcile unknown, reconcile resolved, reconcile active | ≥ 1 each |

`Coverage.REQUIRED` has 34 entries.

## Regressions

A defect the suite finds is committed to `GeneratedRegressionTest` as a symbolic operation list
with step-relative bindings, replayed directly through the same fixtures and model with no weighted
selection, and naming the ruling that fixed it (illustrative format; no regression exists at this
commit):

```
dedupe = on
1. Send(script = [Write(A, Confirm, ThrowAfterCommit), Text])
2. Approve(confirmationFrom = 1)
3. Recover(recoveryFrom = 2, Abort)
4. Send(script = [Write(A, Allow, NoFault), Text])
violated: I3
```

The class exists only when there is a regression to hold; the first run found no engine defect, so
there is none (see [docs/evidence](../evidence/README.md)).

## Consequences

- There is no custom stateful shrinker. Deleting an integer re-interprets every later choice, so a
  shrunk list is a valid but possibly different sequence; zero-biased choices map to the simplest
  candidate everywhere. `aSeededFailureShrinksAndReplays` proves a seeded failure shrinks strictly
  and that the shrunk candidate executes through the direct path and reproduces the deliberate
  symbolic failure; every candidate kotest tries, shrink candidates included, executes through the
  direct path before that failure is raised.
- Two timeouts with different reach: the barrier watchdog is `withTimeout(10.seconds)` on
  `runTest`'s virtual clock around every barrier arrival and job join; the wall-clock guard is
  `runTest(timeout = 120.seconds)`. The guard relies on cooperative cancellation: a non-suspending
  loop is ended only by the Gradle executor or the CI job limit. No hard termination is claimed.
- The interpreter settles a cancelled run conservatively (in-flight attempts unresolved, no
  binding), while the harness settles it from durable evidence and binds the keys it finds. The two
  models can diverge after a cancel, so a `Recover` or `Reconcile` on a cancelled run's barrier is
  never generated; it is a roadmap follow-up.
- Cancellation after a confirmation pause is not generated; reopen-while-awaiting-confirmation is
  covered without cancellation.
- No core change was needed: unique `ActionId`s come from the scripted call-id counter, and the
  store refusal reuses `StoreFailure.Io`.

## Status

Accepted. `GeneratedSequenceTest` runs on `jvm`, android host, `iosSimulatorArm64`, `macosArm64`
and `js` on Node, and compiles for `iosArm64`; it claims nothing about execution on a physical
device. Commands, results and the first run's evidence are in [roadmap.md](../roadmap.md) row 4.1
and [docs/evidence](../evidence/README.md).
