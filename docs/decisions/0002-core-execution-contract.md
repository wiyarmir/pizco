# 0002: Core execution contract

- Status: Accepted
- Date: 2026-09-06

## Context

`pizco-core` runs a model in a loop that proposes tool calls against application-provided
`Tool`s. Milestone 1 must fix the exact contract for what counts as a valid model turn, how a
proposed action is checked before it runs, how uncertain outcomes are surfaced to the host, how
retried/duplicate mutations are handled, how confirmation and cancellation interact with the run
lifecycle, and what an interrupted (crashed or store-failed) run looks like on reopen — so that
later adapters, tools, and hosts can rely on stable, tested behaviour rather than re-deriving it
per integration.

## Decision

### One action per model turn

The runtime accepts exactly one tool call per model turn. A `ModelResponse` with more than one
`ActionRequest` is not executed — none of its actions run — and is treated as a protocol repair,
not a policy rejection. Sequential batch mode (multiple actions per turn, each rechecked against
policy immediately before it runs, with a defined outcome for every unexecuted call if an earlier
one fails) and parallel tool execution are both deferred past milestone 1.

### Three checks, in order

Every proposed action is checked in this fixed order before it executes:

1. **Wire/schema validity** — `SchemaValidator.validate` against the tool's `Schema.Obj`.
2. **Typed argument validation** — decode the arguments with the tool's `KSerializer`, then run
   `Tool.validate` on the decoded value.
3. **Application policy** — `ExecutionPolicy.decide`, rechecked *immediately before execution*
   (not only when the action was first validated), so a policy change between validation and
   execution (including across a confirmation pause) is honoured.

A failure at check 1 or 2 is a **rejection**: it becomes a `Message.ToolResult` with a
`ToolOutcome.Failure` carrying a stable `ErrorCodes` constant, the tool is not invoked, and the
loop continues with that feedback — bounded by `maxTurns` like any other turn. A `Deny` at check 3
is likewise a rejection (`ErrorCodes.DENIED`).

Protocol-invalid model output — no completion event, more than one completion, a `LENGTH` or
`ERROR` finish reason, a multi-action batch, or a duplicate action ID — is different in kind: it is
a **repair**, not a rejection. Nothing is persisted to the transcript for a repair; the model is
asked again with a transient `repairHint` describing the problem, and each repair attempt is
counted against `Budgets.maxRepairs` (default 1), independently of `maxTurns`.

### Tool kinds and the `Uncertain` rule

Every `Tool` declares `ToolKind.READ` or `ToolKind.WRITE`. This governs how execution failures are
surfaced:

- A **READ** tool that raises `ToolFailure.Failure` (or throws, which the registry converts to
  `ToolFailure.Failure(ErrorCodes.TOOL_ERROR, ...)`) is fed back to the model as
  `ToolOutcome.Failure`; a READ tool whose execution is cancelled mid-flight is recorded as
  `Cancelled`.
- A **WRITE** tool that raises `ToolFailure.Uncertain` (or throws, which the registry converts to
  `ToolFailure.Uncertain`), or is cancelled mid-execution,
  transitions the run to `RunResult.RecoveryRequired` / `RunPhase.RECOVERY_REQUIRED`. The runtime
  never guesses whether the mutation committed. The host must resolve it explicitly via
  `Session.recover(actionKey, resolution)` with `Succeeded(output)` (supplying the verified output
  to record), `DidNotHappen(message)` (recorded as a `Failure`, and the loop continues), or
  `Abort`.

### Idempotency key and in-session write dedupe

Every action's idempotency key is `"$toolName@$toolVersion:" + key`, where `key` is
`Tool.operationKey(input)` when the tool supplies a non-null value, else the canonical arguments
JSON (`JsonElement.canonicalString()`: object keys sorted recursively, no whitespace, arrays in
element order). Numbers are **not** normalised in the canonical-arguments fallback — `1e3` and
`1000` canonicalize to different strings despite being numerically equal — so a tool whose numeric
arguments can vary in formatting across calls should either normalise before comparing or supply
its own `operationKey`. Model call ids never participate in identity, regardless of which form the
key takes — see ADR 0004 for why (F7) and for the full dedupe/barrier decision table
(`DedupeDecision`: `Reuse`/`Blocked`/`Execute`), which now distinguishes a *committed* completion
from one that merely happened to be `Completed` (F6) and treats an unresolved WRITE as a replay
barrier until reconciled (F1/F2), superseding the simpler "matches a `Completed` record" rule this
section originally described.

When `SessionConfig.deduplicateWrites` is true (the default), a WRITE action whose idempotency key
matches a prior *committed* completion returns that recorded outcome without invoking the tool
again, and emits `RunEvent.ActionDeduplicated`. This covers both a literal retry of the same call
and the model requesting the same logical mutation again in a later turn — see ADR 0004 for the
full decision table, `Session.reconcile`, and how an unresolved WRITE blocks a matching request
instead of either replaying it or letting it through unblocked.

### Confirmation authorises only the recorded action

`PolicyDecision.RequireConfirmation(prompt, ttl)` pauses the run: it is persisted as a
`PendingConfirmation` tied to the exact tool name, tool version, and arguments, and the run returns
`RunResult.AwaitingConfirmation` — releasing the active-run slot rather than holding a coroutine.
`ConfirmationDecision.Approve(actionKey)`/`Reject(actionKey, reason)` carry the durable
[`ActionKey`](0004-operation-identity-and-replay-barriers.md#durable-action-identity) of the action
they target — the host's copy of `RunResult.AwaitingConfirmation.pending.actionKey` — and
`resume()` checks that key against the recorded pending action's before anything else. Once that
check passes, `Session.resume(Approve(actionKey))` re-runs checks 1–3 from scratch (schema, decode,
`policy.decide`) against that recorded tool version and arguments before executing — an edited
action is a new decision, not a resumed one. `Reject` and TTL expiry both become ordinary `Failure`
feedback and the loop continues. If the decision's `actionKey` does not match the pending action's
(a stale or duplicate decision — e.g. re-sending the approval for an already-resolved action after
the run has paused again on a later one), or the pending action itself has been tampered with, the
runtime fails closed with `FailureCodes.INVALID_RESUME` and leaves the session paused, with zero
tool invocations — by design, so a host cannot be tricked into authorising a different action than
the one a user actually approved. Budgets and elapsed wall time are carried across the pause and
resume; they are not reset. `Session.recover(actionKey, resolution)` applies the same binding: the
host passes back `RunResult.RecoveryRequired.action.key`, and a mismatched `actionKey` fails
closed the same way.

### Event delivery

`RunEvent`s are delivered inline, synchronously, on the run's own coroutine through the
host-supplied `EventSink`. A slow sink applies backpressure to the run itself — there is no
internal buffering or dropping. Coalescing bursty events (e.g. `TextDelta`) for UI purposes is a
host concern, implemented by wrapping the sink; the core does not do it. `Session.snapshots` is a
`StateFlow<SessionSnapshot?>` updated after every successful store write; merely collecting it
never starts or affects execution, and it remains the authoritative record of completed actions and
terminal outcomes even with no event subscriber. Only one run is active per `Session` at a time; a
concurrent `send`/`resume`/`recover` call while a run is active returns `RunResult.Busy` rather than
queuing or racing.

### Cancellation

Coroutine cancellation is never converted into model-facing tool feedback and continued past — it
propagates. A cancelled run is cleared from the session's `activeRun` (folded into
`completedActions`/`cumulativeUsage`), except a WRITE tool cancelled mid-execution: that run stays
active, moved to `RECOVERY_REQUIRED` with the action recorded `Uncertain("cancelled during
execution")`, so the host must still resolve it via `recover()` — cancellation does not bypass the
`Uncertain` rule for WRITE tools. The durable evidence of what happened is the resulting
`Cancelled`/`Uncertain` action records and the cumulative usage counters, not a special terminal
state. `RunPhase.STOPPED` and `RunPhase.COMPLETED` are transient/reported values that are never
themselves persisted as an `activeRun` phase.

### Reopen and interrupt normalisation

`Session.open()`, and every `TurnEngine` entry point (`send`, `resume`, `recover`) internally,
normalise a dangling `activeRun` left behind by a crash, store failure, cancellation, host failure,
or a wall-deadline timeout before doing anything else — one shared rule table, in the pure
`runtime/RunStateTransitions.kt` module, now governs every one of those exit paths, not reopen
alone (milestone 1 had a reopen-only table here; ADR 0004 generalised it and is the place to look
for the current, complete rule set, including the R-41 paired `interrupted` tool-result behaviour
for a cancelled READ tool). See ADR 0004's "`Step` and the pure `RunStateTransitions` module"
section for the table.

`open()` takes the session's run lock to normalise; if a run is already live when it is called, it
returns the live snapshot unchanged rather than racing normalisation against the live run.
`StoreFailure.IncompatibleFormat` from the store (a `formatVersion` mismatch) is never swallowed by
normalisation — it surfaces unchanged as `Either.Left(StoreFailure.IncompatibleFormat)` from
`Session.open()`, and as `RunResult.Failed(FailureCodes.STORE_INCOMPATIBLE_FORMAT)` from
`send`/`resume`/`recover`.

Orphan pairing (`pairOrphanedAssistantToolCalls`, part of this normalisation) decides which
assistant calls are unanswered from `es.wiyarmir.pizco.session.transcriptGroups` — the same
group-owned partition transcript retention uses (see "Transcript retention" below) — rather than
from a transcript-wide id set, and it inserts each fabricated result into that call's own group
rather than at the transcript tail. Both are behaviour fixes, not only retention prerequisites: the
transcript-wide id set de-duplicated by id, so an earlier resolved call's result could make a later
unanswered call sharing the same repeated provider id look already paired and reopen would leave it
unpaired; and a result appended at the tail behind a since-closed group is an ownerless group, so
its owner stays unanswered — protected forever, and gaining another fabricated result on every
later normalisation (reachable through an `Uncertain` WRITE abandoned by `recover(Abort)` and later
resolved by `reconcile()`, which never touches the transcript).

Two rules govern what an unanswered call gets, and they are kept separate (R-57, R-58):

- An action with an unresolved (`Started`/`Uncertain`) `ActionRecord` is not paired at all. Its
  barrier is the record, its group stays protected, and only `recover()`/`reconcile()` may resolve
  it.
- Every other orphan is paired with an `interrupted` result — always. The runtime never infers an
  orphan's outcome from an `ActionRecord`, not even a `Completed` one whose action id, tool and
  arguments match the call: provider ids repeat across runs, and once retention has trimmed an
  answered occurrence the transcript can no longer establish which occurrence a record belongs to.
  A model that retries the operation receives the committed outcome through ordinary operation-key
  dedupe, without re-running the tool; the extra model turn after a `reconcile()` is the accepted
  cost of never claiming an unperformed operation succeeded.

### Transcript retention

`SessionState.transcript` is bounded by `RunStateTransitions.retainTranscript(state, cap)`, applied
at every compare-and-set that writes `SessionState` — every `TurnEngine` persist helper, reopen
(`loadNormalisedSessionState`, shared by `Session.open()` and every engine entry point), and
`Session.reconcile`. There is one commit point; hosts never need to call it themselves.

The unit of trimming is a tool-call/result group, not a whole user turn (see
`es.wiyarmir.pizco.session.transcriptGroups`): a `User` message is a group of one; an `Assistant`
message forms a group with the `Message.ToolResult`s assigned to it; an `Assistant` with no actions
is a group of one. A group is protected while any of its assistant actions has no result assigned
to *that* group — an unresolved call, awaiting confirmation, started, or uncertain. Provider action
ids repeat across runs, so a result belonging to an earlier, complete group never protects (or
resolves) a later call that reuses the same id. Trimming removes unprotected groups oldest-first
until the transcript is at or under `SessionConfig.maxTranscriptMessages` (default 200, minimum 4)
or no unprotected group remains, whichever comes first. The bound is therefore soft: `cap` plus
whatever protected content survives it, and `SessionState.transcript.size` is the observable truth
— no hard bound is claimed. Protection lasts exactly as long as the call is unresolved, which for
an `Uncertain` write nobody has reconciled is indefinite: that transcript can sit above the cap
until the host calls `recover()`/`reconcile()`. `SessionState.droppedMessages` counts messages
removed across the session's lifetime; there is no model-visible marker of a trim.

Reopen applies the *current* configuration's cap, including a cap lowered since the state was last
written, and persists the trimmed result. `ContextSelector.select` receives the retained transcript,
whatever its own window; a selector bounds model context, retention bounds storage, and the two are
independent.

`SessionState.completedActions` is explicitly not bounded by this mechanism. It is the dedupe and
replay-barrier history (ADR 0004): a committed WRITE's record can be safely forgotten once its
outcome no longer needs to be findable for dedupe (permits eventual re-execution of an old,
already-forgotten operation — an acceptable, bounded staleness), but an unresolved write barrier
(`Started`/`Uncertain`) must never expire, because dropping it permits replaying a mutation whose
outcome is unknown. Those two need different retention rules, so `completedActions` retention is
left for its own future ruling rather than folded into this one (see `docs/roadmap.md`).

The performance claim is scoped to transcript storage and its serialisation only: `SessionState`'s
total size and the per-write serialisation cost can still grow with `completedActions`, so R-20's
quadratic behaviour is reduced, not eliminated.

Shipped after milestone 2 as its own change (R-50, R-57).

## Consequences

- Hosts get a small, closed set of terminal/paused `RunResult` values to switch on, each with a
  precise persisted meaning, instead of ad hoc booleans or exceptions.
- A WRITE tool author must accept that `Uncertain` (or an uncaught exception) pauses the *entire
  run*, not just that call — this is deliberate: the runtime will not guess at a mutation's
  outcome, and recovery is always explicit.
- The idempotency key's non-normalisation of numbers is a known, documented limitation, not an
  oversight (see Deferred/follow-ups below): tools whose numeric arguments can be formatted
  differently across turns should normalise before comparing, or accept the smaller-than-ideal
  in-session dedupe hit rate.
- Because `EventSink` delivery is inline with backpressure, a host that wants non-blocking UI
  updates must implement its own bounded/coalescing wrapper; the core intentionally does not ship
  one.
- Every interrupted-rejection path (including a cancelled READ tool, R-41) appends a paired
  `Message.ToolResult` for the interrupted action, so a reopened session's next `ModelRequest`
  never leaves an assistant tool call without a matching result — see ADR 0004; milestone 1's
  original gap here (an assistant action with no matching result) is closed, not merely deferred.

## Departures from the guide

- The guide (§3) lists a `cancelled` `RunResult`. This implementation instead propagates
  `CancellationException` out of `send`/`resume`/`recover` rather than returning normally, because
  a cancelled coroutine must not return a value — doing so would hide the cancellation from
  structured concurrency and the caller's own cancellation handling. The durable evidence that a
  run was cancelled is the store: the folded `Cancelled`/`Uncertain` action records and the
  session's `cumulativeUsage`, not a terminal `RunResult` value.
- The guide (§8) says a persisted `Validated` action not yet started should be revalidated on
  reopen. This implementation instead rejects it as `interrupted` (see ADR 0004's
  `RunStateTransitions.normaliseInterrupted` rule table) and lets the model re-request the action in
  a later turn. This keeps `Session.open()`/reopen side-effect free — it never itself re-runs policy
  or re-attempts execution — at the cost of one extra model turn to re-propose the action.

## Deferred

The following are explicitly out of scope for milestone 1 and are not implied by anything above:

- Sequential batch mode (multiple actions per turn).
- Parallel tool execution.
- A coalescing/backpressure-managing `EventSink` implementation shipped by the core.
- A browser (Karma) JS test runner — JS testing is Node-only for now.
- Wasm target.
- A llama.cpp / native local-model adapter spike — no Android NDK is available on the feasibility
  machine, so this could not be evaluated in milestone 1.
- A remote HTTP model adapter implementation.
- A durable (non-in-memory) `SessionStore` reference implementation.
- A Swift consumption facade.
- An evaluation corpus for product-level acceptance testing.

### Known follow-ups (not deferred features, but open loose ends)

- `canonicalString()`'s fallback (when a tool does not supply `Tool.operationKey`) does not
  normalise numbers (`1e3` != `1000`), which can under-count idempotency-key matches for tools
  whose callers vary numeric formatting; a tool that needs this can supply its own `operationKey`
  (ADR 0004) instead of waiting on a core fix.
