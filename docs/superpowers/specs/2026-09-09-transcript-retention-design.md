# Transcript retention

Status: approved design · 2026-09-09. Closes R-20 as re-scheduled by R-50 (own PR between M2 and
M2.1). Companions: [ADR 0002](../../decisions/0002-core-execution-contract.md) (execution
contract, reopen normalisation), [implementation guide](../../implementation-guide.md) §8 ("Bound
transcript growth separately from per-turn context").

## Goal

Bound `SessionState.transcript` so a long-lived session's transcript storage, and the
serialisation work attributable to it, stop growing with the number of turns, without ever
breaking the assistant-call / tool-result pairing that reopen normalisation and model context
depend on.

## Scope of the claim

This bounds the transcript only. `SessionState.completedActions` still grows with the number of
actions, so total state size and per-write serialisation can still grow; R-20's quadratic behaviour
is reduced, not eliminated. `completedActions` retention is a separate future policy (see
"Deferred").

## Decisions taken with the maintainer (2026-09-09)

| Decision | Choice |
|---|---|
| Unit of trimming | Tool-call/result groups, not whole user turns: a `User` message is a group of one; an `Assistant` message forms a group with the `ToolResult`s that answer its actions; an `Assistant` without actions is a group of one. |
| Protection | A group is protected while any of its assistant actions has no `ToolResult` **assigned to that group** (an unresolved call: awaiting confirmation, started, uncertain, or not yet answered). Provider action ids repeat across runs, so a result that belongs to an earlier group never resolves a later call with the same id. Nothing else is protected. |
| When protected content prevents meeting the cap | Trimming removes unprotected groups oldest-first, skipping protected ones; if the transcript still exceeds the cap once no unprotected group remains, it stays over the cap. The bound is therefore `cap` plus protected content, and `transcript.size` is the observable truth; no hard bound is claimed. |
| Counter | `SessionState.droppedMessages: Int = 0`, incremented by the number of messages removed; no model-visible marker. |
| Where the cap lives | `SessionConfig.maxTranscriptMessages: Int = 200`; `require(maxTranscriptMessages >= 4)` (one user message, one assistant call, one result, one final answer). Not tied to any context selector window: selectors operate on retained history, whatever their own bound. |
| Reopen | Reopen (`Session.open()` and every engine entry point that loads state) applies the current configuration's cap, including when it is lower than the one that wrote the state, and persists the trimmed state. |
| `completedActions` | Out of scope. A future retention policy must treat committed dedupe history (expiry permits eventual re-execution of an old operation) separately from unresolved-write barriers (`Started`/`Uncertain`; dropping one permits replay of a write whose outcome is unknown). |

## Design

### Pure transition

`RunStateTransitions.retainTranscript(state: SessionState, cap: Int): SessionState`:

1. Partition `state.transcript` into groups in order. A `ToolResult` belongs to the nearest
   preceding `Assistant` group whose `actions` contain its `actionId`; a `ToolResult` with no such
   owner is its own group. Ownerless results are defensive: the engine does not produce them now
   that orphan pairing inserts every fabricated result inside its owner's own group.
2. A group is protected iff one of its `Assistant` actions has no `ToolResult` among the results
   assigned to that group in step 1. Reopen normalisation (`pairOrphanedAssistantToolCalls`) is
   changed in this PR to use this same partition; it previously matched results by a
   transcript-wide id set, which let an earlier result resolve a later repeated provider id. There
   is one definition of pairing. Pairing also *inserts* into the partition rather than appending at
   the transcript tail: a fabricated result for an orphan that is no longer the last message would
   otherwise be an ownerless group, leaving its owner unanswered and re-paired on every later
   normalisation.
3. While `size > cap`: remove the oldest unprotected group; stop when none remains. The kept
   messages are emitted in their original transcript order (dropped indices are filtered out of the
   original list), so a defensive ownerless result never moves.
4. Return `state.copy(transcript = retained, droppedMessages = state.droppedMessages + removed)`;
   return `state` unchanged (same instance) when nothing was removed.

The function is deterministic and idempotent for a given input; the counter is part of the state
being written, so a compare-and-set retry that recomputes from the loaded base state counts each
dropped message exactly once.

### One commit point

Every write of `SessionState` goes through the transition before the compare-and-set:

- `TurnEngine`: all persist helpers (`persistRaw`, the cleanup-bounded variant, the
  cancellation-safe variant, and the final-result persist) apply `retainTranscript(transform(s),
  cap)` instead of `transform(s)`. One private wrapper, no duplicated logic.
- `loadNormalisedSessionState` (shared by `Session.open()` and the engine entry points) applies the
  transition after reopen normalisation and persists when either changed the state.
- `Session.reconcile` applies it before its compare-and-set.

Pairing is preserved on every path because protection is decided from the transcript itself, not
from engine memory: an interrupted call is paired by normalisation first, then trimmed like any
other resolved group; an unresolved call keeps its group. Per R-58 an orphan is always paired with
an `interrupted` result — never an outcome read off an `ActionRecord` — because a trimmed occurrence
can no longer prove which call a record belongs to; a model retry gets the committed outcome through
operation-key dedupe.

### Model context

`ContextSelector.select(transcript, budgets)` receives the retained transcript. `TailContextSelector`
is unchanged. Its KDoc and the README state that selectors see retained history only.

### Persistence format

`droppedMessages` is a defaulted field; format-1 state without it decodes with `0`. No
`SESSION_FORMAT_VERSION` change.

## Acceptance criteria

- Trimming happens through the one shared transition before persistence at every CAS site; a test
  asserts no persisted state ever exceeds the cap except by protected content.
- Call/result pairing preserved through cancellation, persistence failure, and reopen: after each,
  every `Assistant` action in the retained transcript either has its `ToolResult` or is unresolved
  and protected.
- Long single run (many tool calls in one `send`) trims within the run; multiple user turns trim
  across runs; reopening with a smaller cap trims on `open()` and persists.
- Existing format-1 state decodes with `droppedMessages == 0`.
- Dropped messages are counted once across persistence retries (a failed CAS followed by a retry
  from the reloaded state yields the same counter as a single success).
- Unresolved calls (pending confirmation, uncertain WRITE) survive a cap smaller than the
  surrounding content; the transcript may exceed the cap in that case and the test asserts both.
- Repeated provider ids: a fixture with an earlier complete group and a later unanswered group that
  share an action id classifies the later group as protected and the earlier one as droppable.
- Lost acknowledgement: a successful CAS whose acknowledgement is lost, followed by a reload, does
  not increment the persisted counter again for messages already removed (the other side of the
  failed-CAS retry case).

## Documentation

- ADR 0002: replace the "transcript cap lands later" deferred bullet with a "Transcript retention"
  section stating the current rule (groups, protection, soft bound, counter, reopen with current
  config, scope of the performance claim). One-line historical note that it shipped after M2.
- Rulings: R-57 records this design; R-20 → `superseded by R-57`; R-50 → `implemented`.
- README: `maxTranscriptMessages` in the configuration table with the soft-bound wording. The
  README has no configuration table, so the entry lives in the "Stateful sessions" feature bullet
  instead, with the same soft-bound wording.
- Roadmap: 1.2, 1.3 and 2 rows read "done (PR #1, 540a87e)" / "done (PR #2, 0618e3a)"; add a
  follow-up row for `completedActions` retention with the committed-history vs barrier distinction.

## Deferred

`completedActions` retention (see decision table). Automatic compaction or summarisation of dropped
content. A store-owned archive of dropped messages.
