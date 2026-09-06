# 0004: Operation identity and replay barriers

- Status: Accepted
- Date: 2026-09-06

## Context

PR #1 (milestone 1.2 review) found seven inline findings against the milestone-1/1.1 engine, six
of them P1. Each is a way an unresolved or duplicated WRITE could silently replay, or a control-flow
smell that made the bug possible to write in the first place.

- **F1** — a cancellation or store exception landing between a WRITE tool returning and its
  `Completed` record being durably persisted left a `Started` record that the old cancellation/host-
  failure paths archived as ordinary history instead of a barrier; a later identical request then
  re-executed the mutation.
- **F2** — `recover(Abort)` archived the `Uncertain` record, but dedupe only ever matched
  `ActionStatus.Completed`, so an aborted-but-unresolved WRITE was invisible to the dedupe search and
  the same operation could replay in a later run.
- **F3** — `ConfirmationDecision.Approve`/`Reject` and `Session.recover` carried no target identity,
  so a stale or duplicate decision (e.g. re-sending an already-consumed approval) could approve
  whatever action happened to be pending next.
- **F4** — the wall deadline was polled only *between* engine steps (`canStartTurn`/`canCallTool`);
  a single cooperatively-suspending call (an adapter, a policy, a sink, a tool) could hold the run
  lock forever with no runtime-enforced upper bound.
- **F5** — `executeAction` dispatched a tool unconditionally, with no recheck of budgets or
  cancellation immediately before dispatch; `resume()`/`recover()` additionally built their
  `BudgetTracker` from the session's static `config.budgets` rather than the run's own persisted
  `budgets`, so a per-run override from `send()` time was silently discarded across a pause.
- **F6** — dedupe reused *any* `Completed` record with a matching key regardless of what produced
  it: a `recover(DidNotHappen)` failure (or any transient tool failure) was memoised as a permanent
  barrier, and there was no way to tell "the write ran" from "the write never ran" for dedupe
  purposes.
- **F7** — the dedupe search excluded any record sharing the *current action's id*, including
  historical records from earlier archived runs. An adapter that reuses provider call ids (e.g.
  `call-0`) across turns or runs could therefore bypass cross-run dedupe entirely.
- The review's design recommendations, folded into this milestone alongside the findings: centralise
  the reopen/interrupt table into one pure module shared by every exit path (not just reopen);
  replace the engine's `Raise<RunResult>` early-exit channel, which needed `RaiseCancellationException`
  guards and `@OptIn(DelicateRaiseApi::class)` to coexist safely with cancellation, with an explicit
  step result; retain terminal run outcomes in session state after `activeRun` is cleared; and stop
  `SessionConfig.epochClock` from defaulting to a value (`0L`) that silently disables expiry.

## Decision

### Operation identity is independent of model call ids

The idempotency key is `"$toolName@$toolVersion:" + key`, where `key` is `Tool.operationKey(input)`
(`tool/Tool.kt`) when the tool supplies a non-null value, else the canonical arguments JSON. Model
call ids (`ActionId`) never participate in identity. `Tool.operationKey` defaults to `null`, so a
tool that does not override it keeps the milestone-1 canonical-arguments behaviour; a tool whose
callers legitimately repeat the same arguments for genuinely distinct operations must supply its own
`operationKey` to opt out of dedupe collapsing them.

`ActionRecord.committed: Boolean` (`session/SessionState.kt`, default `false` for old-state
decodability) marks a WRITE record whose tool returned normally — `execute()` completed without
raising `ToolFailure`, including when the runtime then downgrades the outcome to
`ErrorCodes.RESULT_TOO_LARGE` for exceeding `Budgets.maxToolResultBytes` — as well as
`recover(Succeeded)` and `reconcile(Succeeded)` (`TurnEngine.kt` `executeAction`, `Session.kt`
`reconcile`). It stays `false` for a `ToolFailure.Failure` outcome, `recover(DidNotHappen)`, and
`reconcile(DidNotHappen)`. Only a `committed` record is safe to reuse for dedupe.

### `DedupeDecision`

`RunStateTransitions.dedupeDecision(records, key, currentActionId)` searches
`completedActions + activeRun.actions` for records matching `key`, excluding only the current
action's own `Validated` record in the active run (a `Validated` status only ever exists in a live
active run, so this exclusion is unambiguous without needing the run id — a historical
`Completed`/`Started`/`Uncertain` record that happens to share the current action's id, per F7, is
not excluded):

| Matching record found | Decision | Record states matched |
|---|---|---|
| Any with status `Started` or `Uncertain` (checked first) | `Blocked(record)` | `ActionStatus.Started`, `ActionStatus.Uncertain` |
| A `Completed` record with `committed = true` | `Reuse(outcome, originalActionId)` | `ActionStatus.Completed(outcome)`, `committed = true` |
| Only non-committed matches, or none | `Execute` | `Completed` with `committed = false`, `Rejected`, `Cancelled`, or no match |

`Blocked` is a rejection, not an exhausting failure: `TurnEngine.dedupeOrExecute` persists
`ActionStatus.Rejected(ErrorCodes.UNRESOLVED_WRITE, message)`, appends
`Message.ToolResult(actionId, toolName, ToolOutcome.Failure(ErrorCodes.UNRESOLVED_WRITE,
"a previous attempt at this operation has an unknown outcome; the host must reconcile it",
RetryHint.LATER))`, emits `RunEvent.ActionRejected`, and continues the loop — zero tool invocations.
`Reuse` persists a new `Completed` record for the current action (also `committed = true`, so a
third run can still dedupe against a dedupe-produced record) without invoking the tool, and emits
`RunEvent.ActionDeduplicated` then `RunEvent.ActionCompleted`.

`recover(Abort)` keeps the barrier: it normalises, leaves the `Uncertain` record in
`completedActions` unchanged (still a match for `dedupeDecision`), clears `activeRun`, and returns
`RunResult.Failed(FailureCodes.RECOVERY_ABORTED)`. Nothing about `Abort` marks the record
`committed` or otherwise removes it from the dedupe search — lifting the barrier requires an
explicit reconcile.

### `Session.reconcile`

`Session.reconcile(actionId: ActionId, resolution: RecoveryResolution): Either<ReconcileFailure,
SessionSnapshot>` (`runtime/Session.kt`) resolves an unresolved WRITE barrier recorded in
`completedActions` — one left behind by a run that already finished (crashed, aborted, or exited
before its own `recover()` reached it) — without requiring an active run and without touching the
transcript. It accepts `RecoveryResolution.Succeeded`/`DidNotHappen` only; `Abort` is rejected by a
`require` (there is nothing to abort out of). It acquires the run lock non-blocking
(`ReconcileFailure.Busy` on contention, so it never races `normaliseInterrupted` or another
`reconcile`), loads and normalises via the same path as `open()`, and requires the target record to
exist in `completedActions` as a WRITE with status `Started`/`Uncertain`:

- `ReconcileFailure.NotFound` — no record with that id in `completedActions`.
- `ReconcileFailure.NotUnresolved(message)` — the record exists but is not an unresolved WRITE
  barrier (e.g. it belongs to the currently active/paused run and should go through `resume()`/
  `recover()` instead, or it is a READ record, or it is already resolved).
- `ReconcileFailure.Busy` — another `send`/`resume`/`recover`/`reconcile` call holds the run lock.
- `ReconcileFailure.Store(failure)` — the underlying `StoreFailure` from load or CAS.

On success it rewrites the record to `ActionStatus.Completed(ToolOutcome.Success(output))` with
`committed = true` (`Succeeded`) or `ActionStatus.Completed(ToolOutcome.Failure(ErrorCodes.TOOL_ERROR,
message, RetryHint.LATER))` with `committed = false` (`DidNotHappen`), CAS-persists, and publishes to
`snapshots`.

### Decision identity

`ConfirmationDecision` carries `val actionId: ActionId` on every variant: `Approve(actionId)`,
`Reject(actionId, reason = "rejected by user")` (`runtime/RunResult.kt`). `Session.recover(actionId,
resolution, events)` likewise takes the target id as its first parameter. `TurnEngine.resume` checks
`decision.actionId == pending.actionId`, and `TurnEngine.recover` checks `actionId ==
run.recoveryActionId`, in both cases as the very first check after the phase/pending-null guard —
before the existing action-record/tampering checks. A mismatch fails closed:
`RunResult.Failed(FailureCodes.INVALID_RESUME, "decision targets <id>, pending is <id>")`, zero
tool invocations, no state change. The ids a host passes back are documented on the pausing result
itself: `RunResult.AwaitingConfirmation.pending.actionId` and
`RunResult.RecoveryRequired.action.actionId`.

### Deadline semantics

`BudgetTracker.remainingWall()` (`budget/Budgets.kt`) is the wall time left before
`Budgets.wallDeadline`, clamped at zero. Every suspending host boundary in `TurnEngine.kt` is wrapped
in `withTimeoutOrNull(tracker.remainingWall())`:

- adapter generation (`collect()`, including the nested `TextDelta` sink emit inside the same
  boundary)
- `policy.allowedTools` and `policy.decide` (both the initial validation call and the resume-time
  re-decide, via a shared `decideWithDeadline()`)
- every non-terminal `EventSink.emit` call (via a private `emit()` helper) — the two terminal
  `RunEvent.RunFinished` emissions (in `finish()` and `hostFailure()`) are instead bounded by
  `Budgets.cleanupDeadline` under `withContext(NonCancellable)`, the same pattern as
  `persistBestEffort`, so a hanging sink cannot block a result the run has already decided
- `registered.execute` (the tool call itself)
- the hot-path store CAS in `persistRaw`

`ContextSelector.select` is **not** wrapped: it is a plain, non-suspend `fun` in this codebase, so
there is no suspension boundary to bound. `withTimeoutOrNull`'s documented "a timeout `<= 0` fails
immediately without ever starting the block" behaviour is relied on for the zero-remaining-wall
case rather than an explicit pre-check at each call site.

A `null` from any of these `withTimeoutOrNull` calls is the runtime's own wall deadline, distinct
from external caller cancellation (`withTimeoutOrNull` only converts *its own* internally-scheduled
timeout to `null`; a `CancellationException` from the caller's own job cancellation propagates
through unchanged). For generation, policy, sink, and a READ tool, a deadline timeout becomes
`RunResult.Exhausted(runId, BudgetLimit.WALL_DEADLINE, tracker.usage)` via `finish()`, which routes
through `RunStateTransitions.normaliseInterrupted` + `archive` like every other exit path. For a
WRITE tool, the barrier takes priority over exhaustion (R-32/R-35): the record becomes
`ActionStatus.Uncertain("deadline exceeded during execution")`, the run moves to
`RunPhase.RECOVERY_REQUIRED` with `recoveryActionId` set, and the result is
`RunResult.RecoveryRequired` — a timed-out WRITE is exactly as unresolved as a cancelled or
thrown one, and gets the identical barrier treatment.

`GenerationLimits.deadline: Duration?` (`model/ModelAdapter.kt`, default `null`) carries
`tracker.remainingWall()` to the adapter on every `ModelRequest`, so an adapter that wants to bound
its own upstream HTTP call can do so.

`executeAction` rechecks `tracker.canCallTool()` and `currentCoroutineContext().ensureActive()`
immediately before dispatch, before `ActionStatus.Started` is persisted, on every path that reaches
it (`send`'s `runTurn`, `resume`'s `resumeTurn`'s Approve re-decide) — exhaustion here is a bare
`Exhausted(limit)` with no record mutation and zero invocations, because budgets or cancellation may
have changed since the action was first validated (most visibly across a `resume()` pause).
`recover()` never reaches `executeAction` — it only records a host-supplied resolution — so no
separate recheck exists there.

`resume()` and `recover()` construct their `BudgetTracker` from the persisted `run.budgets`, not
`config.budgets`, so a per-run budget override from the original `send()` call survives a pause and
is not silently replaced by the session's static default. This is a deliberate asymmetry, not an
oversight: `config.budgets` still governs everything that is not "the currently active run's
tracker" — argument-size and result-size limits (`Budgets.maxArgumentBytes`,
`maxToolResultBytes`), the `Budgets.wallDeadline` used to bound `loadTracked()`'s own load (no
`BudgetTracker` exists yet at that point), and `Budgets.cleanupDeadline` for every best-effort
cleanup persist (`persistBestEffort`, the terminal archive CAS in `persistFinalOrFail`, the two
terminal `RunFinished` emissions). Only the tracker that measures and enforces the *active run's*
turn/tool-call/wall-deadline consumption is rebuilt from `run.budgets` on resume.

`Budgets.cleanupDeadline: Duration = 5.seconds` bounds every terminal or best-effort boundary that
runs after the run has already decided its outcome, so a hanging store or sink cannot block the
caller's own cancellation (or a terminal result) from completing:

- `persistBestEffort` (the cancellation-path and `hostFailure` cleanup persist) - under
  `withContext(NonCancellable) { withTimeoutOrNull(cleanupDeadline) { ... } }`
- the two terminal `RunEvent.RunFinished` emissions (in `finish()` and `hostFailure()`) - also under
  `withContext(NonCancellable) { withTimeoutOrNull(cleanupDeadline) { ... } }`
- the terminal archive CAS in `persistFinalOrFail` - bounded by `withTimeoutOrNull(cleanupDeadline)`
  alone, *not* wrapped in `withContext(NonCancellable)` (unlike the other two sites above): an
  external cancellation racing this specific CAS still propagates as `CancellationException` rather
  than being held off for up to `cleanupDeadline`

### `RunSummary` and `lastRun`

`SessionState.lastRun: RunSummary?` (`session/SessionState.kt`) retains the outcome of the most
recently archived (terminal) run after `activeRun` is cleared, so a host can read what happened
without subscribing to events:

```kotlin
public enum class RunOutcome { COMPLETED, AWAITING_INPUT, EXHAUSTED, FAILED, ABORTED, CANCELLED }

public data class RunSummary(
  val runId: RunId,
  val outcome: RunOutcome,
  val failureCode: String? = null,
  val message: String? = null,
  val usage: BudgetUsage,
  val finishedAtMillis: Long,
)
```

Written by `RunStateTransitions.archive` on every terminal path, using the caller's live
`tracker.usage` at the moment the run finished (never the last-persisted `RunState.usage`, which can
be stale by up to one turn).

### `Step` and the pure `RunStateTransitions` module

`TurnEngine`'s internal control flow is an explicit step result rather than an early-exit `Raise`
channel:

```kotlin
internal sealed interface Step {
  data object Continue : Step
  data class Stop(val result: RunResult) : Step
}
```

Every function that can end a run (`runTurn`, `resumeTurn`, `recoverTurn`, `completeRecovery`,
`prepareAction`'s dedupe path, `executeAction`) returns `Step`, or a value alongside a possible
`Step.Stop` via small local wrapper types (`PrepareOutcome.Execute(value) | Halt(step)`,
`Outcome.Value(value) | Stopped(step)`) where a function produces data as well as a control
decision. `finish(result)` persists as before and returns `Step.Stop(result)` — it no longer raises.
The turn loop is `when (val s = runTurn()) { Continue -> {}; is Stop -> return s.result }` inside a
plain `while (true)`. `Raise` scopes remain only for genuine typed failures (`Raise<StoreFailure>`
on the raw persist helper, `Raise<ToolFailure>`/`Raise<DecodeFailure>` on the tool path) — never for
engine termination.

`RunStateTransitions` (`runtime/RunStateTransitions.kt`) is a pure `internal object` with no
suspend, store, or clock dependency, used by every run-exit path — not just reopen:

- `normaliseInterrupted(state, reason): SessionState` — resolves an in-flight action left behind by
  an interruption so it is never silently lost or replayed. Rule table:

  | Phase | In-flight record | Result |
  |---|---|---|
  | `GENERATING` | — | Unchanged by the phase rule itself (see orphan pairing below) |
  | `VALIDATING` | `Validated` | Rejected as interrupted + paired `Message.ToolResult`; run kept for archival |
  | `VALIDATING` | none | Unchanged |
  | `EXECUTING` | `Started`, READ tool | Rejected as interrupted + paired `Message.ToolResult`; run kept for archival |
  | `EXECUTING` | `Started`, WRITE tool | `Uncertain(reason)`; phase → `RECOVERY_REQUIRED`, `recoveryActionId` set, run kept (not archived) |
  | `EXECUTING` | none | Unchanged |
  | `AWAITING_CONFIRMATION` / `RECOVERY_REQUIRED` | — | Unchanged — a host resolves these explicitly; the orphan pairing below does not run for these phases either, since their own pending/checkpointed action is legitimately unpaired until then |
  | `COMPLETED` / `STOPPED` | — | Unchanged (never persisted as a phase in practice) |

  Every "rejected as interrupted" case appends the same shape via
  `RunStateTransitions.interruptedToolResult(actionId, toolName, reason)`:
  `Message.ToolResult(actionId, toolName, ToolOutcome.Failure(ErrorCodes.INTERRUPTED, reason,
  RetryHint.LATER))`.

  For every phase except `AWAITING_CONFIRMATION`/`RECOVERY_REQUIRED`/`COMPLETED`/`STOPPED` - and
  except a run this very call just checkpointed as `RECOVERY_REQUIRED` (the `EXECUTING`/WRITE row
  above) - `normaliseInterrupted` finishes with an orphan-pairing pass over the whole transcript:
  any `Message.Assistant` action id with no matching `Message.ToolResult` yet gets paired. An orphan
  with no matching record at all, or one whose record is `Started`/`Uncertain` in `activeRun.actions`
  or `completedActions`, gets `interruptedToolResult` appended; an orphan whose record is already
  `Completed` instead gets `Message.ToolResult(actionId, toolName, completed.outcome)` - the
  record's own outcome, never a fabricated `interrupted` failure, since the real outcome is already
  known (this is the `reconcile()` case: it resolves the record without ever touching the
  transcript - see below - so the pairing happens here, on some later normalisation, instead). This
  is what covers `GENERATING` (a tool call whose assistant message was persisted and then the run
  was interrupted before any `ActionRecord` for it was ever created - e.g. cancellation landing on
  the `RunEvent.AssistantMessage` emission itself). The `Started`/`Uncertain` exclusion matters
  twice over: it keeps this pass from immediately fabricating a result for the WRITE the phase rule
  *just* checkpointed (belt-and-braces with the `RECOVERY_REQUIRED` skip above), and it keeps a
  later, unrelated normalisation (e.g. of a plain `Completed` run) from fabricating one for a
  *historical* unresolved WRITE still sitting in `completedActions` from an earlier
  `recover(Abort)`. The pass is idempotent: an id already paired by the phase-specific rule above
  (or by a caller that paired it itself before calling `normaliseInterrupted` - see the
  cancelled-READ case next) is never paired twice.

  Together, the phase rule and the orphan pass guarantee that after `normaliseInterrupted` runs,
  every `Message.Assistant` action in the transcript has a matching `Message.ToolResult` - **except**
  an action whose record is `Started` or `Uncertain`: its barrier is the record itself, and it is
  paired later with the record's own outcome once it is resolved (`reconcile()` in particular never
  touches the transcript at all - see below - so such an action can stay permanently unpaired until
  reconciled, and only then gets paired by a later `normaliseInterrupted` call). So a reopened
  session's next `ModelRequest.messages` is always a valid model context for every *resolved*
  action; an unresolved WRITE's assistant call remains legitimately unpaired, exactly like a
  still-`AwaitingConfirmation`/`RecoveryRequired` action's would be.

  An in-flight *cancelled* READ tool call (R-41) is a special case handled by `executeAction`
  itself, not by the rule table above: the record's status is already rewritten to
  `ActionStatus.Cancelled` (not `Rejected` - R-41 keeps that distinction) and its paired
  `Message.ToolResult` is already appended to the transcript by `executeAction`, both *before*
  `normaliseInterrupted` is called - so by the time `normaliseInterrupted` runs, `EXECUTING`'s
  `Started` search finds nothing (the record is `Cancelled`) and the orphan pass finds nothing
  either (the result is already paired).

  `stopOnCancellation`, `hostFailure`, `persistFinalOrFail` (including the `recover(Abort)`
  finishing path), `startRun` (folding a stale run superseded by a new `send()`), and reopen
  normalisation (`normaliseReopenedState`) all call `normaliseInterrupted` first. Only
  `persistFinalOrFail` additionally distinguishes the outcome: it calls `archive` when no unresolved
  WRITE remains, otherwise leaves the run `RECOVERY_REQUIRED` and returns
  `RunResult.RecoveryRequired` instead of the terminal result it was about to persist.
  `stopOnCancellation` and `hostFailure` archive-or-keep the same way but have no result to
  substitute: `stopOnCancellation` unconditionally rethrows the `CancellationException` regardless
  of which way normalisation went, and `hostFailure` always returns
  `RunResult.Failed(FailureCodes.HOST_ERROR, ...)` either way - a `RECOVERY_REQUIRED` pause from
  either path is still discoverable via the session's own state (`resume()`/`recover()`), just not
  reflected in that call's own return value.
- `archive(state, summary): SessionState` — moves `activeRun.actions` into
  `SessionState.completedActions`, adds `summary.usage` into `cumulativeUsage`, and records
  `summary` as `lastRun`. Precondition (`require`): no `Started` action remains in the run — callers
  must run `normaliseInterrupted` first.
- `dedupeDecision(records, key, currentActionId): DedupeDecision` — see above.

## Consequences

- This is a breaking change to the public API (`ConfirmationDecision`, `Session.recover`,
  `ActionRecord`, `Tool.operationKey`, the new `Session.reconcile`) — acceptable pre-1.0, consistent
  with every prior milestone-1.x ruling in this vein (R-22, R-24, R-31, R-37).
- **Host obligations, new or changed:**
  - Supply `Tool.operationKey(input)` for any WRITE tool whose callers can legitimately repeat the
    exact same arguments for two distinct operations — the default canonical-arguments key would
    otherwise treat them as one.
  - Reconcile unresolved WRITEs left behind by a prior run via `Session.reconcile(actionId,
    resolution)`, or via `Session.recover(actionId, resolution)` while the owning run is still
    active/paused — an unresolved barrier permanently blocks a matching later request otherwise.
  - Pass the exact action id back on every `resume()`/`recover()` call
    (`RunResult.AwaitingConfirmation.pending.actionId` /
    `RunResult.RecoveryRequired.action.actionId`) — a stale or mismatched id now fails closed instead
    of silently targeting the wrong action.
  - Never catch `CancellationException` or `Throwable` broadly inside a `Tool.execute` or
    `EventSink` implementation (unchanged from ADR 0003, restated here because the new deadline
    boundaries make a swallowed cancellation easier to trigger accidentally — a tool or sink that
    catches broadly can turn a runtime-issued deadline timeout into an ordinary return value).
- A deadline can now interrupt a slow tool or host callback mid-flight where it previously could
  only be interrupted between engine steps; this is a documented behaviour change; hosts relying on
  cooperative-only enforcement should verify their tools/policies/sinks honour
  `withTimeoutOrNull`/cancellation correctly.
- `SessionConfig.epochClock` defaulting to real wall-clock time closes a silent-expiry-disable
  footgun (a `0L` default meant every confirmation TTL and reopen timestamp was permanently "already
  expired" territory unless a host explicitly overrode it).

## Alternatives considered

- **Keep model call ids as part of identity, document the caveat.** Rejected: F7 showed this is not
  a documentation problem — a real adapter behaviour (reusing provider call ids across turns) defeats
  cross-run dedupe silently, with no way for a host to detect it after the fact.
- **A single `dedupe: Boolean` flag on `ActionRecord` instead of `committed`.** Considered
  equivalent in shape but `committed` was chosen for the name to match the domain vocabulary already
  used throughout the engine and this ADR ("did the mutation commit"), rather than a
  runtime-mechanism-flavoured name.
- **Let `recover(Abort)` also mark the record non-blocking (e.g. rewrite it to `Rejected`).**
  Rejected: `Abort` means "the host is walking away without verifying what happened", not "the host
  verified it didn't happen" — only `reconcile(DidNotHappen)`/`recover(DidNotHappen)`, an explicit
  verified resolution, may lift the barrier.
- **Bind decisions by (tool, version, arguments) instead of a target `ActionId`.** Rejected: two
  pending confirmations could coincidentally share tool/version/arguments; the action id is already
  the unique handle the host receives on the pausing result, so reusing it costs nothing extra and
  is unambiguous.
- **A single outer `withTimeout` around the whole turn instead of per-boundary
  `withTimeoutOrNull`.** Rejected: an outer timeout cannot distinguish "the adapter hung" from "a
  WRITE tool committed and we're mid-persist" — exactly the ambiguity that must resolve to a
  recovery barrier rather than a bare `Exhausted`. Per-boundary wrapping is the only way to keep the
  WRITE-vs-everything-else distinction.
- **Keep `Raise<RunResult>` and fix the `RaiseCancellationException` hazard some other way (e.g. a
  narrower guard).** Rejected: the guard itself (`if (e is RaiseCancellationException) throw e`,
  `@OptIn(DelicateRaiseApi::class)`) was the reviewer's flagged smell — relying on an Arrow-internal,
  delicate API to distinguish "a raise unwinding" from "a genuine cancellation" inside every
  cancellation handler in the engine. An explicit `Step` result removes the need to distinguish them
  at all: only genuine `CancellationException` ever reaches those handlers now.
