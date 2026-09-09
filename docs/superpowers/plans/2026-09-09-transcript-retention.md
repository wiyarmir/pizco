# Transcript Retention Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Bound `SessionState.transcript` to `SessionConfig.maxTranscriptMessages` (soft bound: cap plus protected unresolved calls) through one pure transition applied at every compare-and-set, with a `droppedMessages` counter, without changing the session format version.

**Architecture:** A pure function `RunStateTransitions.retainTranscript(state, cap)` partitions the transcript into call/result groups using the same nearest-preceding-owner pairing rule reopen normalisation uses, protects groups with an unanswered action, drops unprotected groups oldest-first, and increments the counter on the state being written. `TurnEngine`'s persist helpers, `loadNormalisedSessionState`, and `Session.reconcile` all route through it. No new modules; no format bump.

**Tech Stack:** Kotlin 2.4.10 KMP, kotlinx.serialization, Arrow (existing), kotlin-test, kotlinx-coroutines-test, existing `pizco-testing` fixtures (`ScriptedModelAdapter`, `FaultInjectingSessionStore`, `BarrierStore`, `echoTool`).

**Spec:** `docs/superpowers/specs/2026-09-09-transcript-retention-design.md` (binding). Read it first; the acceptance criteria there are the definition of done.

## Global Constraints

- Only `pizco-core` and `pizco-testing` change. `examples/shared-domain` and `evaluation` must keep compiling and passing untouched (their tests already drive `Session`; a green `:evaluation:test` after Task 2 is required evidence).
- `AGENTS.md` rules apply: no blocking locks; diagnose, do not work around; docs describe the current design; conventional commits; no AI attribution trailers; never publish a command that was not run.
- `SESSION_FORMAT_VERSION` stays 1. `droppedMessages` is a defaulted field.
- The pairing rule used for protection is the nearest-preceding-owner rule already implemented in `RunStateTransitions.pairOrphanedAssistantToolCalls`; if that function's rule differs from the spec's description, stop and report before implementing (retention must not introduce a second definition of pairing).
- Verification after Task 1: `./gradlew ktfmtCheck :pizco-core:jvmTest`. After Task 2 and 3: `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test jsNodeTest`.
- Tests assert persisted state (via the store) and pairing invariants, not only `RunResult`s.

---

## File structure

```
pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/
  session/SessionState.kt          + droppedMessages: Int = 0
  runtime/Session.kt               + SessionConfig.maxTranscriptMessages (require >= 4); reconcile applies retention
  runtime/RunStateTransitions.kt   + retainTranscript(state, cap); loadNormalisedSessionState(cap)
  runtime/TurnEngine.kt            persist helpers route through one wrapper
  session/ContextSelector.kt       KDoc: selectors see retained history
pizco-core/src/commonTest/kotlin/es/wiyarmir/pizco/
  runtime/RunStateTransitionsTest.kt   + retention unit tests
  session/SessionStateTest.kt          + format-1 decode with counter defaulting to 0
pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/
  TranscriptRetentionTest.kt           new: engine-level acceptance tests
docs/decisions/0002-core-execution-contract.md, docs/decisions/rulings.md, README.md, docs/roadmap.md
```

---

### Task 1: Pure transition, config field, counter, unit tests

**Files:**
- Modify: `session/SessionState.kt` (add `val droppedMessages: Int = 0` after `lastRun`), `runtime/Session.kt` (`SessionConfig.maxTranscriptMessages: Int = 200` + `init { require(maxTranscriptMessages >= 4) { "maxTranscriptMessages must be at least 4" } }`), `runtime/RunStateTransitions.kt`, `session/ContextSelector.kt` (KDoc only).
- Test: `runtime/RunStateTransitionsTest.kt`, `session/SessionStateTest.kt`.

**Produces (exact):**
```kotlin
// RunStateTransitions (internal object)
/** One transcript group: a User, or an Assistant with the ToolResults assigned to it, or an ownerless ToolResult. */
internal data class TranscriptGroup(val messages: List<Message>, val protected: Boolean)

internal fun transcriptGroups(transcript: List<Message>): List<TranscriptGroup>

/**
 * Drops unprotected groups oldest-first while transcript.size > cap. Returns the same instance when
 * nothing is dropped. droppedMessages is incremented by the number of messages removed.
 */
internal fun retainTranscript(state: SessionState, cap: Int): SessionState
```

**Rules:**
- `transcriptGroups`: walk the transcript in order. `User` → group of one. `Assistant` → opens a group; a subsequent `ToolResult` is assigned to the nearest preceding *open* `Assistant` group whose `actions` contain its `actionId` **and** which has not yet received a result for that `actionId`; if none, it is an ownerless group of one. A group is *open* until every one of its actions has a result or a later `User`/`Assistant` message appears (matching the engine's one-action-per-turn shape while staying correct for sequential batches). `protected = assistant.actions.any { it.id !in resultsAssignedToThisGroup }`.
- `retainTranscript`: `if (transcript.size <= cap) return state`; build groups; iterate from the oldest, removing unprotected groups until the retained size is `<= cap` or none remain; rebuild `transcript` preserving order of the kept groups; `copy(transcript = kept, droppedMessages = state.droppedMessages + removedCount)`; if `removedCount == 0` return `state` (same instance).
- `ContextSelector` KDoc: "Receives the retained transcript (see `SessionConfig.maxTranscriptMessages`); a selector bounds model context, retention bounds storage."

**Tests (`RunStateTransitionsTest`, exact names):**
- `groupsPairResultsToNearestOpenOwner`: `[User, A1(actions x), TR x, A2(actions x), TR x]` → three groups `[User]`, `[A1, TR x]`, `[A2, TR x]`; none protected.
- `repeatedProviderIdDoesNotResolveLaterCall`: `[User, A1(actions x), TR x, User, A2(actions x)]` → `[A2]` protected, `[A1, TR x]` not. `retainTranscript(cap = 2)` removes the oldest unprotected groups until size ≤ 2: first `User` (size 4), then `[A1, TR x]` (size 2), then stops. Assert retained `== [User#2, A2]` and `droppedMessages == 3`.
- `protectedContentMayExceedCap`: `[A1(actions x), A1b(actions y)]`-style transcript of three unanswered assistant calls with `cap = 4`, plus six resolved groups before them → all resolved groups dropped, three protected remain; if protected content alone is `> cap`, `transcript.size > cap` and the function still returns (no exception).
- `belowCapIsIdentity`: same instance returned, counter unchanged.
- `retentionIsIdempotent`: applying twice equals applying once.
- `ownerlessToolResultIsItsOwnGroup`: `[TR z, User]` with `cap = 1` → `TR z` dropped first.
- `SessionStateTest.decodesFormatOneWithoutDroppedMessages`: decode a hand-written format-1 JSON `SessionState` (copy an existing fixture from the test file or `InMemorySessionStoreTest`) lacking `droppedMessages` → `0`; encode → the field is omitted when 0 (`encodeDefaults = false`) so old readers are unaffected.
- `SessionConfig` minimum: `assertFailsWith<IllegalArgumentException> { SessionConfig(..., maxTranscriptMessages = 3) }` (put it in `RunStateTransitionsTest` or a new `SessionConfigTest`).

- [ ] Commit: `feat(core): transcript retention transition, droppedMessages counter, maxTranscriptMessages`

---

### Task 2: One commit point in the engine, reopen, reconcile; acceptance tests

**Files:**
- Modify: `runtime/TurnEngine.kt`, `runtime/RunStateTransitions.kt` (`loadNormalisedSessionState`), `runtime/Session.kt` (`open()`, `reconcile()` call sites).
- Test: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/TranscriptRetentionTest.kt` (new).

**Rules:**
- `TurnEngine`: add `private fun retained(transform: (SessionState) -> SessionState): (SessionState) -> SessionState = { s -> RunStateTransitions.retainTranscript(transform(s), config.maxTranscriptMessages) }` and use it in every helper that computes `newState = transform(tracked.value)` — the four sites at (approximately) lines 1562, 1605, 1675, 1809 of the current file (`persistRaw`, the `cleanupDeadline`-bounded persist, the cancellation-safe best-effort persist, and the final-result persist). Grep for `transform(tracked.value)` and `compareAndSet(sessionId, tracked.revision` afterwards: every CAS in the engine must go through `retained`.
- `loadNormalisedSessionState(store, sessionId, modelId, epochClock, maxTranscriptMessages: Int)`: `val normalised = retainTranscript(normaliseReopenedState(loaded.value, now), maxTranscriptMessages)`; persist if `normalised != loaded.value` (existing logic). Update the three callers (`Session.open`, `Session.reconcile`, engine entry `loadTracked`).
- `Session.reconcile`: `val newState = retainTranscript(state.copy(...), config.maxTranscriptMessages)` before its CAS.
- Do not touch `normaliseInterrupted`/pairing logic. If retention needs a different pairing rule than `pairOrphanedAssistantToolCalls`, stop and report.

**Tests (`TranscriptRetentionTest`, `runTest`, exact names; helpers: `config(adapter, tool, store, cap)` with `maxTranscriptMessages = cap`; an assertion helper `assertPaired(transcript)`: every `Assistant` action either has a `ToolResult` assigned by `transcriptGroups` or its group is protected; `persisted(store, id)` loads the state via the store):**
1. `longSingleRunStaysWithinCap`: scripted 30 READ `echo` calls then `text("done")`, `cap = 12`, `maxToolCalls = 40`, `maxTurns = 40` → `Completed`; persisted `transcript.size <= 12`; `assertPaired`; `droppedMessages == expected` (compute from the message count: 1 user + 30×2 + 1 final = 62 → 50 dropped); the tool ran 30 times.
2. `multipleUserTurnsTrimAcrossRuns`: five `send`s each with one call + text, `cap = 6` → after the fifth, `transcript.size <= 6`, `assertPaired`, counter matches.
3. `reopenWithSmallerCapTrimsAndPersists`: build a session with `cap = 200` and 40 messages; new `Session` over the same store with `cap = 8`; `open()` → snapshot and persisted state have `transcript.size <= 8`, counter incremented, `assertPaired`; a following `send` works.
4. `pendingConfirmationIsProtected`: WRITE tool with `RequireConfirmation` policy, preceding history of 10 messages, `cap = 4` → `AwaitingConfirmation`; persisted transcript keeps the assistant call group (unanswered) and may exceed the cap only by that group; `resume(Approve)` completes; `assertPaired`.
5. `uncertainWriteIsProtectedUntilResolved`: WRITE tool raising `ToolFailure.Uncertain`, history before it, `cap = 4` → `RecoveryRequired`; the assistant call group is retained; after `recover(key, DidNotHappen(...))` and completion the group is answered and becomes droppable on the next trim; `assertPaired` at each step.
6. `cancellationPreservesPairing`: `BarrierTool`/`Hang`-style cancellation mid-tool with `cap = 4` and prior history → after `job.cancel()`, persisted transcript satisfies `assertPaired` (interrupted result paired by normalisation, then trimmable); reopen also satisfies it.
7. `failedCasThenRetryCountsOnce`: `FaultInjectingSessionStore` with `failBeforeWrite` on the CAS that would first trim (find the index by running once without the fault and reading `writes`); the run ends `Failed(store_error)`; reopen with a fresh `Session` → the trim happens once; `droppedMessages` equals the value from an identical run without the fault.
8. `lostAckThenReloadCountsOnce`: same with `failAfterWrite` (the CAS succeeded, ack lost) → reopen; `droppedMessages` equals the no-fault value; no double increment.
9. `noPersistedStateExceedsCapExceptByProtection`: wrap the store with `BarrierStore`/`FaultInjectingSessionStore.history` and assert for every persisted state in `history`: `transcript.size <= cap + protectedMessages(state)`.
10. `repeatedProviderIdAcrossRunsKeepsLaterCallProtected`: run A completes a call with id `x`; run B pauses at confirmation with id `x`, `cap = 4` → B's group protected, A's dropped; `resume(Approve(keyB))` completes.
11. `evaluationSuiteUnaffected`: not a test here — run `./gradlew :evaluation:test` and record the result in the report (the default cap of 200 must not change any scenario outcome).

- [ ] Commit: `feat(core): apply transcript retention at every persist, on reopen and reconcile`

---

### Task 3: Docs, rulings, roadmap truth-up

**Files:** `docs/decisions/0002-core-execution-contract.md`, `docs/decisions/rulings.md`, `README.md`, `docs/roadmap.md`.

**Rules:**
- ADR 0002: remove the deferred bullet about the transcript cap; add a section "Transcript retention" describing groups, group-owned protection, soft bound (`cap` + protected content, `transcript.size` is the truth), `droppedMessages`, reopen with the current configuration, `completedActions` explicitly not bounded and why, and the scope of the performance claim (transcript storage and its serialisation only). One-line note: "Shipped after milestone 2 as its own change (R-50, R-57)."
- Rulings: append R-57 (design summary + the group-owned pairing rule and the lost-ack counter criterion as tested behaviours), set R-20 status to `superseded by R-57`, R-50 status to `implemented`.
- README: configuration table row `maxTranscriptMessages` (default 200, minimum 4, soft bound wording) and one sentence under the context-selection text that selectors see retained history.
- Roadmap: rows 1.2 and 1.3 → "done (PR #1, 540a87e)"; row 2 → "done (PR #2, 0618e3a)"; under "Milestone 2 follow-ups" mark transcript bounding done (PR #5) and add: "`completedActions` retention: committed dedupe history may expire (permits eventual re-execution of an old operation); unresolved-write barriers (`Started`/`Uncertain`) must never expire (replay of an unknown-outcome write); needs its own ruling on retention windows."
- Every command in docs must have been run.

- [ ] Commit: `docs: transcript retention (ADR 0002, R-57), roadmap statuses`
- [ ] Final: full matrix + `:evaluation:test` green; refresh the PR #5 body (implementation summary, test names, per-target counts from XML reports); `gh pr ready 5`. No PR replies.

## Findings log (fill during execution)

| Task | Observation | Decision |
|---|---|---|
| Task 1 | Existing reopen pairing (`pairOrphanedAssistantToolCalls`) used a transcript-wide `ToolResult` id set plus `distinctBy { it.id }`, so an earlier result resolved a later call reusing the same provider id - disagreeing with the spec's repeated-id fixture. | Shared `transcriptGroups` partition now drives both retention and reopen pairing; spec step 2 corrected to say the pairing rule changed in this PR. |
| Task 2 | `finish()`'s final-result CAS computes its state from `normaliseInterrupted`/`archive` directly, not from a `(SessionState) -> SessionState` transform. | `retained` is a single value-form function (`retained(state)`); the persist helpers call `retained(transform(tracked.value))`, so the cap is read in exactly one place. The transform overload that existed briefly was removed in the final fix wave. |
| Task 2 | `Session.reconcile` never touches the transcript, so its retention only ever fires when the cap was lowered since the last write. | Applied anyway, per the spec's "every write goes through the transition"; the added comment says why it is a no-op on the common path. |
| Task 2 | For the failed-CAS/lost-ack pair, the trimming CAS is deliberately the *first* write of the second turn (the user-message append), reached by sizing turn one to exactly fill the cap. | `failBeforeWrite` then leaves the durable store at a clean turn boundary, so the retry replays the identical turn and the final counter is directly comparable with the no-fault run; `failAfterWrite` leaves the trimmed state durable and reopen must not re-count it. Index computed from the probe run's `history`, never hard-coded. |
| Final review | `pairOrphanedAssistantToolCalls` computed orphans per group but appended the fabricated results at the transcript tail, so an orphan with later turns behind it (an `Uncertain` WRITE abandoned by `recover(Abort)`, then resolved by `reconcile()`) gained an *ownerless* result: the owner stayed unanswered, its group protected forever, and every later normalisation appended another result. | Pairing rebuilds the transcript from `transcriptGroups`, emitting each group's messages followed by that group's own fabricated results; output is unchanged for an orphan at the tail. Covered by `RunStateTransitionsTest.pairingInsertsResultsIntoTheirOwnGroupAndIsIdempotent` and `TranscriptRetentionTest.reconciledHistoricalWriteIsPairedOnceAndBecomesDroppable`. `retainTranscript`'s rebuild now filters the original list by dropped indices so kept messages keep their original order too. |
| Task 3 | The README has no configuration table, so the planned `maxTranscriptMessages` table row had nowhere to land. | The entry lives in the "Stateful sessions" feature bullet with the same soft-bound wording; the spec's Documentation section records the deviation. |
| Final review | The engine test for a reconciled historical write cannot assert "count stays 1 for two more turns" and "the group is dropped under a small cap" in one session: once unprotected, a small cap drops the group and the count goes to 0. | History is built under `cap = 200` for the count-stays-1 phase; a separate `cap = 4` session over the same store asserts the drop. |
| Final review | State persisted by the pre-fix engine (tail-appended fabricated results) can hold an ownerless result interleaved inside a group; the new pairing rebuild moves it to the group tail and may add a second, in-group result for that id (the ownerless one is unprotected and droppable). Post-fix engines never produce that shape. | Pre-release, no persisted sessions exist outside tests; recorded here rather than adding a migration. Closing the `open` flag on the ownerless branch of `indexedTranscriptGroups` would remove the possibility entirely and is left for its own change. |
| Final review | Group-local orphan detection was correct, but `resultFor` still looked records up by `actionId` alone and treated a single `Completed` record as the orphan's outcome: an archived run's success for id `x` was handed to a *new* call reusing `x` that crashed in `GENERATING` before any `ActionRecord` existed - even for a different tool. The model was told an operation succeeded that never executed. | A `Completed` record answers an orphan only when its `(actionId, toolName, arguments)` triple matches the call and it is not already accounted for by an earlier occurrence of that triple answered within its own group; otherwise the call gets `interrupted`. Occurrence counting reuses one partition helper in `TranscriptGroups.kt` (`answeredActions`/`unansweredActions`). With several spare records the most recent orphan takes the most recent record, and each reuse is accounted for so no record answers two calls. Covered by `RunStateTransitionsTest.reviewNewOrphanMustNotInheritHistoricalSuccess`, `newOrphanWithSameToolDifferentArgumentsIsInterrupted`, `newOrphanWithSameTripleAfterAPairedOccurrenceIsInterrupted`, `soleOccurrenceWithMatchingRecordReusesItsOutcome`, `twoOrphansSameTripleOneRecordReuseOnce`; the reconciled-historical-write case keeps its own regression in `TranscriptRetentionTest`. |
| Final review | Re-review of the association rule: (a) the tie-break must run earliest-first — the record is created when its call is dispatched, so with one spare record and two identical-triple orphans the *earlier* call owns it and the later one most plausibly never ran; (b) the pre-fix `singleOrNull` safeguard ("two records for one id → interrupted") had been lost. Reviewer also noted a residual interaction: once retention trims an answered occurrence, that occurrence no longer accounts for its record, so a later recordless orphan with an identical triple could still inherit it. | Orphans resolve earliest-first and take the *oldest* unaccounted record; more than one unaccounted candidate for the orphan being resolved is ambiguous and stays `interrupted`. Covered by `twoOrphansSameTripleOneRecordReuseOnce`, `twoUnaccountedRecordsForOneOrphanIsAmbiguousAndInterrupted` and `answeredOccurrenceConsumesTheOldestRecord`. The trimmed-occurrence interaction is deferred to the maintainer: either never reuse historical records for orphans (let dedupe surface the committed outcome on retry) or add a record-side consumption marker. |
