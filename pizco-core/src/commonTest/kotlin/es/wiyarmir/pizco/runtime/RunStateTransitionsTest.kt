package es.wiyarmir.pizco.runtime

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.RetryHint
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.PendingConfirmation
import es.wiyarmir.pizco.session.RunOutcome
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.RunState
import es.wiyarmir.pizco.session.RunSummary
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.TranscriptGroup
import es.wiyarmir.pizco.session.transcriptGroups
import es.wiyarmir.pizco.tool.ToolKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class RunStateTransitionsTest {

  private val sessionId = SessionId("s1")
  private val runId = RunId("r1")
  private val args: JsonObject = buildJsonObject {
    put("x", kotlinx.serialization.json.JsonPrimitive(1))
  }
  private val otherArgs: JsonObject = buildJsonObject {
    put("x", kotlinx.serialization.json.JsonPrimitive(2))
  }

  private fun action(
    id: String,
    kind: ToolKind,
    status: ActionStatus,
    toolName: String = "tool",
    committed: Boolean = false,
    key: ActionKey = ActionKey("key-$id"),
  ): ActionRecord =
    ActionRecord(
      actionId = ActionId(id),
      key = key,
      toolName = toolName,
      toolVersion = 1,
      kind = kind,
      arguments = args,
      idempotencyKey = "$toolName@1:{}",
      status = status,
      committed = committed,
    )

  private fun run(
    phase: RunPhase,
    actions: List<ActionRecord> = emptyList(),
    recoveryActionKey: ActionKey? = null,
    pendingConfirmation: PendingConfirmation? = null,
  ): RunState =
    RunState(
      runId = runId,
      phase = phase,
      budgets = Budgets(),
      usage = BudgetUsage(turns = 1),
      turn = 1,
      actions = actions,
      recoveryActionKey = recoveryActionKey,
      pendingConfirmation = pendingConfirmation,
    )

  private fun state(activeRun: RunState?): SessionState =
    SessionState(sessionId = sessionId, modelId = "model", activeRun = activeRun)

  private fun assistantCall(id: String, toolName: String = "tool"): Message.Assistant =
    Message.Assistant("calling", listOf(ActionRequest(ActionId(id), toolName, args)))

  private fun assistantCallWith(
    id: String,
    toolName: String,
    arguments: JsonObject,
  ): Message.Assistant =
    Message.Assistant("calling", listOf(ActionRequest(ActionId(id), toolName, arguments)))

  private fun completedRecord(
    id: String,
    toolName: String,
    arguments: JsonObject,
    outcome: ToolOutcome,
    key: String = "key-$id",
  ): ActionRecord =
    ActionRecord(
      actionId = ActionId(id),
      key = ActionKey(key),
      toolName = toolName,
      toolVersion = 1,
      kind = ToolKind.WRITE,
      arguments = arguments,
      idempotencyKey = "$toolName@1:{}",
      status = ActionStatus.Completed(outcome),
      committed = true,
    )

  private fun toolResult(id: String, toolName: String = "tool"): Message.ToolResult =
    Message.ToolResult(ActionId(id), toolName, ToolOutcome.Success(buildJsonObject {}))

  private fun stateWith(transcript: List<Message>, dropped: Int = 0): SessionState =
    SessionState(
      sessionId = sessionId,
      modelId = "model",
      transcript = transcript,
      droppedMessages = dropped,
    )

  // ---- normaliseInterrupted --------------------------------------------------------------

  @Test
  fun executingStartedWriteBecomesUncertainAndRecoveryRequiredWithRunKept() {
    val started = action("a1", ToolKind.WRITE, ActionStatus.Started)
    val original = state(run(RunPhase.EXECUTING, actions = listOf(started)))

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    val run = result.activeRun!!
    assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
    assertEquals(ActionKey("key-a1"), run.recoveryActionKey)
    val status = assertIs<ActionStatus.Uncertain>(run.actions.single().status)
    assertEquals("interrupted", status.message)
    // No transcript feedback for a WRITE - the barrier itself is the record.
    assertEquals(emptyList(), result.transcript)
  }

  @Test
  fun executingStartedWriteRecoveryCheckpointUsesTheLiveUsageWhenProvided() {
    val started = action("a1", ToolKind.WRITE, ActionStatus.Started)
    val original = state(run(RunPhase.EXECUTING, actions = listOf(started)))
    val liveUsage = BudgetUsage(turns = 1, toolCalls = 1, elapsedMillis = 42)

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted", liveUsage)

    assertEquals(liveUsage, result.activeRun!!.usage)
  }

  @Test
  fun executingStartedWriteRecoveryCheckpointKeepsThePersistedUsageWhenUsageIsNull() {
    val started = action("a1", ToolKind.WRITE, ActionStatus.Started)
    val original = state(run(RunPhase.EXECUTING, actions = listOf(started)))

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    assertEquals(original.activeRun!!.usage, result.activeRun!!.usage)
  }

  @Test
  fun executingStartedReadBecomesRejectedWithAnInterruptedToolResult() {
    val started = action("a1", ToolKind.READ, ActionStatus.Started, toolName = "reader")
    val original = state(run(RunPhase.EXECUTING, actions = listOf(started)))

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    val run = result.activeRun!!
    assertNull(run.recoveryActionKey)
    assertEquals(RunPhase.EXECUTING, run.phase) // phase itself only changes for WRITE
    val status = assertIs<ActionStatus.Rejected>(run.actions.single().status)
    assertEquals(ErrorCodes.INTERRUPTED, status.code)
    assertEquals("interrupted", status.message)

    val toolResult = assertIs<Message.ToolResult>(result.transcript.single())
    assertEquals(ActionId("a1"), toolResult.actionId)
    assertEquals("reader", toolResult.toolName)
    val outcome = assertIs<ToolOutcome.Failure>(toolResult.outcome)
    assertEquals(ErrorCodes.INTERRUPTED, outcome.code)
    assertEquals("interrupted", outcome.message)
    assertEquals(RetryHint.LATER, outcome.retry)
  }

  @Test
  fun validatingValidatedBecomesRejectedWithAnInterruptedToolResult() {
    val validated = action("a1", ToolKind.WRITE, ActionStatus.Validated, toolName = "writer")
    val original = state(run(RunPhase.VALIDATING, actions = listOf(validated)))

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    val run = result.activeRun!!
    val status = assertIs<ActionStatus.Rejected>(run.actions.single().status)
    assertEquals(ErrorCodes.INTERRUPTED, status.code)
    val toolResult = assertIs<Message.ToolResult>(result.transcript.single())
    assertEquals(ActionId("a1"), toolResult.actionId)
    assertIs<ToolOutcome.Failure>(toolResult.outcome)
  }

  @Test
  fun generatingIsDiscardedUnchangedByNormalisation() {
    val original = state(run(RunPhase.GENERATING))

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    assertSame(original, result)
  }

  // ---- orphan tool-call pairing -----------------------------------------------------------

  @Test
  fun checkpointedWriteGetsNoFabricatedToolResultForItsOwnAssistantCall() {
    val started = action("a1", ToolKind.WRITE, ActionStatus.Started)
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = listOf(assistantCall("a1")),
        activeRun = run(RunPhase.EXECUTING, actions = listOf(started)),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    val run = result.activeRun!!
    assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
    assertIs<ActionStatus.Uncertain>(run.actions.single().status)
    assertEquals(
      emptyList(),
      result.transcript.filterIsInstance<Message.ToolResult>(),
      "the checkpointed WRITE's barrier is the record itself - recover()/reconcile() writes the " +
        "paired result, never normaliseInterrupted",
    )
  }

  @Test
  fun historicalUnresolvedWriteInCompletedActionsGetsNoFabricatedToolResult() {
    // A barrier left behind by an earlier recover(Abort): archived in completedActions, still
    // Uncertain, with its assistant call still sitting unpaired in the transcript. A later,
    // unrelated normalisation (here: a plain GENERATING run with no in-flight action of its own)
    // must not fabricate a result for it - only recover()/reconcile() may resolve it.
    val historicalUncertain = action("w1", ToolKind.WRITE, ActionStatus.Uncertain("timeout"))
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = listOf(assistantCall("w1")),
        activeRun = run(RunPhase.GENERATING),
        completedActions = listOf(historicalUncertain),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    assertEquals(
      emptyList(),
      result.transcript.filterIsInstance<Message.ToolResult>(),
      "a historical unresolved WRITE must not gain a fabricated ToolResult from an unrelated " +
        "normalisation",
    )
  }

  @Test
  fun reconciledWriteInCompletedActionsIsPairedWithItsOwnOutcomeNotAFabricatedInterruption() {
    // reconcile() resolves the record to Completed but deliberately never touches the transcript
    // (per ADR 0004) - a later, unrelated normalisation must pair the still-orphaned assistant call
    // with the record's own outcome, not a fabricated "interrupted" failure.
    val out = buildJsonObject { put("ok", kotlinx.serialization.json.JsonPrimitive(true)) }
    val reconciled =
      action(
        "w1",
        ToolKind.WRITE,
        ActionStatus.Completed(ToolOutcome.Success(out)),
        committed = true,
      )
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = listOf(assistantCall("w1")),
        activeRun = run(RunPhase.GENERATING),
        completedActions = listOf(reconciled),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    val toolResults = result.transcript.filterIsInstance<Message.ToolResult>()
    assertEquals(1, toolResults.size)
    val toolResult = toolResults.single()
    assertEquals(ActionId("w1"), toolResult.actionId)
    assertEquals(ToolOutcome.Success(out), toolResult.outcome)
  }

  @Test
  fun anUnresolvedRecordSharingAnActionIdWithAnotherRunsCompletedRecordStillBlocksPairing() {
    // Two different runs can reuse the same provider actionId ("call-0"). Both records sit in
    // completedActions, deliberately ordered Uncertain-then-Completed:
    // pairOrphanedAssistantToolCalls
    // concatenates activeRun.actions + completedActions, so with the pre-fix "last write wins"
    // associateBy, the *Completed* record (last in this list) would win the id->record lookup and
    // get wrongly treated as resolved. Grouping by actionId must still see the Uncertain one and
    // treat "call-0" as unresolved - never pair the orphan with the other run's Completed outcome.
    val historicalUncertain =
      action("call-0", ToolKind.WRITE, ActionStatus.Uncertain("timeout"), key = ActionKey("k1"))
    val outcome = ToolOutcome.Success(buildJsonObject {})
    val historicalCompleted =
      action(
        "call-0",
        ToolKind.WRITE,
        ActionStatus.Completed(outcome),
        committed = true,
        key = ActionKey("k2"),
      )
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = listOf(assistantCall("call-0")),
        activeRun = run(RunPhase.GENERATING),
        completedActions = listOf(historicalUncertain, historicalCompleted),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    assertEquals(
      emptyList(),
      result.transcript.filterIsInstance<Message.ToolResult>(),
      "the still-unresolved historical barrier must win over the other run's Completed record",
    )
  }

  @Test
  fun anUnresolvedActiveRunRecordSharingAnActionIdWithAHistoricalCompletedRecordStillBlocksPairing() {
    // Same hazard as above, but with the Uncertain record in the *active* run's own actions and
    // the Completed one in completedActions - again ordered so the pre-fix "last write wins"
    // associateBy would pick the Completed record (completedActions is concatenated after
    // activeRun.actions).
    val activeUncertain =
      action("call-0", ToolKind.WRITE, ActionStatus.Uncertain("timeout"), key = ActionKey("k1"))
    val outcome = ToolOutcome.Success(buildJsonObject {})
    val historicalCompleted =
      action(
        "call-0",
        ToolKind.WRITE,
        ActionStatus.Completed(outcome),
        committed = true,
        key = ActionKey("k2"),
      )
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = listOf(assistantCall("call-0")),
        activeRun = run(RunPhase.GENERATING, actions = listOf(activeUncertain)),
        completedActions = listOf(historicalCompleted),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    assertEquals(
      emptyList(),
      result.transcript.filterIsInstance<Message.ToolResult>(),
      "the still-unresolved active-run barrier must win over the historical Completed record",
    )
  }

  @Test
  fun trueOrphanInGeneratingGetsExactlyOnePairedResultEvenAcrossRepeatedNormalisation() {
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = listOf(assistantCall("a1", toolName = "reader")),
        activeRun = run(RunPhase.GENERATING),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")
    val toolResults = result.transcript.filterIsInstance<Message.ToolResult>()
    assertEquals(1, toolResults.size)
    assertEquals(ActionId("a1"), toolResults.single().actionId)

    // Idempotent: normalising the already-normalised state appends nothing more.
    val again = RunStateTransitions.normaliseInterrupted(result, "interrupted")
    assertEquals(result.transcript, again.transcript)
  }

  @Test
  fun reviewNewOrphanMustNotInheritHistoricalSuccess() {
    // Archived run A completed "x"/echo/argsA and its group is already paired. Run B persisted a
    // new assistant call reusing id "x" for a *different* tool and crashed in GENERATING before any
    // ActionRecord existed. A's record must never answer B's call.
    val success = ToolOutcome.Success(buildJsonObject {})
    val transcript =
      listOf(
        Message.User("first"),
        assistantCallWith("x", "echo", args),
        toolResult("x", "echo"),
        Message.User("second"),
        assistantCallWith("x", "other", args),
      )
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = transcript,
        activeRun = run(RunPhase.GENERATING),
        completedActions = listOf(completedRecord("x", "echo", args, success)),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    assertEquals(transcript, result.transcript.take(transcript.size), "the first pair is untouched")
    val paired = assertIs<Message.ToolResult>(result.transcript.drop(transcript.size).single())
    assertEquals(ActionId("x"), paired.actionId)
    assertEquals("other", paired.toolName)
    assertEquals(ErrorCodes.INTERRUPTED, assertIs<ToolOutcome.Failure>(paired.outcome).code)
  }

  @Test
  fun newOrphanWithSameToolDifferentArgumentsIsInterrupted() {
    val success = ToolOutcome.Success(buildJsonObject {})
    val transcript =
      listOf(
        Message.User("first"),
        assistantCallWith("x", "echo", args),
        toolResult("x", "echo"),
        Message.User("second"),
        assistantCallWith("x", "echo", otherArgs),
      )
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = transcript,
        activeRun = run(RunPhase.GENERATING),
        completedActions = listOf(completedRecord("x", "echo", args, success)),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    val paired = assertIs<Message.ToolResult>(result.transcript.drop(transcript.size).single())
    assertEquals(ErrorCodes.INTERRUPTED, assertIs<ToolOutcome.Failure>(paired.outcome).code)
  }

  @Test
  fun newOrphanWithSameTripleAfterAPairedOccurrenceIsInterrupted() {
    // Same triple this time, but the single record is already accounted for by the earlier,
    // answered occurrence - the new call never executed.
    val success = ToolOutcome.Success(buildJsonObject {})
    val transcript =
      listOf(
        Message.User("first"),
        assistantCallWith("x", "echo", args),
        toolResult("x", "echo"),
        Message.User("second"),
        assistantCallWith("x", "echo", args),
      )
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = transcript,
        activeRun = run(RunPhase.GENERATING),
        completedActions = listOf(completedRecord("x", "echo", args, success)),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    val paired = assertIs<Message.ToolResult>(result.transcript.drop(transcript.size).single())
    assertEquals(ErrorCodes.INTERRUPTED, assertIs<ToolOutcome.Failure>(paired.outcome).code)
  }

  @Test
  fun soleOccurrenceWithMatchingRecordReusesItsOutcome() {
    // The reconciled-historical-write shape at the pure level: one occurrence of the triple, one
    // matching Completed record, nothing answered - the real outcome is known and must be reused.
    val out = buildJsonObject { put("ok", kotlinx.serialization.json.JsonPrimitive(true)) }
    val success = ToolOutcome.Success(out)
    val transcript = listOf(Message.User("first"), assistantCallWith("x", "echo", args))
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = transcript,
        activeRun = run(RunPhase.GENERATING),
        completedActions = listOf(completedRecord("x", "echo", args, success)),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    val paired = assertIs<Message.ToolResult>(result.transcript.drop(transcript.size).single())
    assertEquals(success, paired.outcome)
  }

  @Test
  fun twoOrphansSameTripleOneRecordReuseOnce() {
    // Two unanswered occurrences of one triple, a single spare record: the *earlier* orphan takes
    // it. The record was created when its call was dispatched, so it belongs to the earlier
    // occurrence; the later call most plausibly never ran and stays interrupted.
    val out = buildJsonObject { put("ok", kotlinx.serialization.json.JsonPrimitive(true)) }
    val success = ToolOutcome.Success(out)
    val transcript =
      listOf(
        assistantCallWith("x", "echo", args),
        Message.User("second"),
        assistantCallWith("x", "echo", args),
      )
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = transcript,
        activeRun = run(RunPhase.GENERATING),
        completedActions = listOf(completedRecord("x", "echo", args, success)),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    assertEquals(5, result.transcript.size)
    val first = assertIs<Message.ToolResult>(result.transcript[1])
    assertEquals(success, first.outcome)
    val second = assertIs<Message.ToolResult>(result.transcript[4])
    assertEquals(ErrorCodes.INTERRUPTED, assertIs<ToolOutcome.Failure>(second.outcome).code)
  }

  @Test
  fun twoUnaccountedRecordsForOneOrphanIsAmbiguousAndInterrupted() {
    // Two archived runs each left a Completed record for this triple and neither is accounted for
    // by an answered occurrence: either could be the source, so the orphan is interrupted rather
    // than handed a guess.
    val transcript = listOf(Message.User("first"), assistantCallWith("x", "echo", args))
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = transcript,
        activeRun = run(RunPhase.GENERATING),
        completedActions =
          listOf(
            completedRecord("x", "echo", args, ToolOutcome.Success(buildJsonObject {}), key = "k1"),
            completedRecord("x", "echo", args, ToolOutcome.Success(buildJsonObject {}), key = "k2"),
          ),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    val paired = assertIs<Message.ToolResult>(result.transcript.drop(transcript.size).single())
    assertEquals(ErrorCodes.INTERRUPTED, assertIs<ToolOutcome.Failure>(paired.outcome).code)
  }

  @Test
  fun answeredOccurrenceConsumesTheOldestRecord() {
    // Occurrences consume records in creation order: the answered first call owns the older record,
    // so the orphaned second call takes the newer one (and only that one is unaccounted, so it is
    // unambiguous).
    val older = ToolOutcome.Success(buildJsonObject { put("n", JsonPrimitive("first")) })
    val newer = ToolOutcome.Success(buildJsonObject { put("n", JsonPrimitive("second")) })
    val transcript =
      listOf(
        Message.User("first"),
        assistantCallWith("x", "echo", args),
        toolResult("x", "echo"),
        Message.User("second"),
        assistantCallWith("x", "echo", args),
      )
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = transcript,
        activeRun = run(RunPhase.GENERATING),
        completedActions =
          listOf(
            completedRecord("x", "echo", args, older, key = "k1"),
            completedRecord("x", "echo", args, newer, key = "k2"),
          ),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    val paired = assertIs<Message.ToolResult>(result.transcript.drop(transcript.size).single())
    assertEquals(newer, paired.outcome)
  }

  @Test
  fun pausedPhasesAreLeftUntouchedByNormalisation() {
    val awaitingConfirmation =
      state(
        run(
          RunPhase.AWAITING_CONFIRMATION,
          actions = listOf(action("a1", ToolKind.WRITE, ActionStatus.AwaitingConfirmation)),
        )
      )
    val recoveryRequired =
      state(
        run(
          RunPhase.RECOVERY_REQUIRED,
          actions = listOf(action("a1", ToolKind.WRITE, ActionStatus.Uncertain("timeout"))),
          recoveryActionKey = ActionKey("key-a1"),
        )
      )

    assertSame(
      awaitingConfirmation,
      RunStateTransitions.normaliseInterrupted(awaitingConfirmation, "x"),
    )
    assertSame(recoveryRequired, RunStateTransitions.normaliseInterrupted(recoveryRequired, "x"))
  }

  @Test
  fun noActiveRunIsUnchangedByNormalisation() {
    val original = state(null)
    assertSame(original, RunStateTransitions.normaliseInterrupted(original, "x"))
  }

  @Test
  fun executingWithNoStartedRecordIsUnchangedByNormalisation() {
    // e.g. every action in the run already reached a terminal status; EXECUTING is stale.
    val original =
      state(
        run(
          RunPhase.EXECUTING,
          actions = listOf(action("a1", ToolKind.READ, ActionStatus.Rejected("x", "y"))),
        )
      )
    assertSame(original, RunStateTransitions.normaliseInterrupted(original, "x"))
  }

  @Test
  fun validatingWithNoValidatedRecordIsUnchangedByNormalisation() {
    val original =
      state(
        run(
          RunPhase.VALIDATING,
          actions = listOf(action("a1", ToolKind.READ, ActionStatus.Rejected("x", "y"))),
        )
      )
    assertSame(original, RunStateTransitions.normaliseInterrupted(original, "x"))
  }

  @Test
  fun completedAndStoppedPhasesAreLeftUntouchedByNormalisation() {
    val completed = state(run(RunPhase.COMPLETED))
    val stopped = state(run(RunPhase.STOPPED))
    assertSame(completed, RunStateTransitions.normaliseInterrupted(completed, "x"))
    assertSame(stopped, RunStateTransitions.normaliseInterrupted(stopped, "x"))
  }

  // ---- archive ----------------------------------------------------------------------------

  @Test
  fun archiveMovesActionsSumsTheSummaryUsageAndWritesLastRun() {
    val completed =
      action(
        "a1",
        ToolKind.WRITE,
        ActionStatus.Completed(ToolOutcome.Success(buildJsonObject {})),
      )
    // The run's own last-persisted usage (turns=1, toolCalls=0) deliberately differs from the
    // summary's live usage below: archive must add the summary's usage, not this stale value -
    // this is what F1's "Important" review addendum fixed (elapsed time/repairs recorded after
    // the run's last mid-run persist must not be lost).
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        activeRun = run(RunPhase.GENERATING, actions = listOf(completed)),
        cumulativeUsage = BudgetUsage(turns = 2, toolCalls = 1),
        completedActions = listOf(action("prior", ToolKind.READ, ActionStatus.Cancelled)),
      )
    val summary =
      RunSummary(
        runId = runId,
        outcome = RunOutcome.COMPLETED,
        usage = BudgetUsage(turns = 1, toolCalls = 1, repairs = 1, elapsedMillis = 500),
        finishedAtMillis = 42L,
      )

    val result = RunStateTransitions.archive(original, summary)

    assertNull(result.activeRun)
    assertEquals(listOf("prior", "a1"), result.completedActions.map { it.actionId.value })
    assertEquals(
      BudgetUsage(turns = 3, toolCalls = 2, repairs = 1, elapsedMillis = 500),
      result.cumulativeUsage,
    )
    assertSame(summary, result.lastRun)
  }

  @Test
  fun archiveWithNoActiveRunOnlyWritesLastRun() {
    val original = state(null)
    val summary =
      RunSummary(
        runId = runId,
        outcome = RunOutcome.FAILED,
        usage = BudgetUsage(),
        finishedAtMillis = 1L,
      )

    val result = RunStateTransitions.archive(original, summary)

    assertSame(original.completedActions, result.completedActions)
    assertSame(summary, result.lastRun)
  }

  @Test
  fun archivePreconditionRejectsAnUnresolvedStartedAction() {
    val started = action("a1", ToolKind.WRITE, ActionStatus.Started)
    val original = state(run(RunPhase.EXECUTING, actions = listOf(started)))
    val summary =
      RunSummary(
        runId = runId,
        outcome = RunOutcome.FAILED,
        usage = BudgetUsage(),
        finishedAtMillis = 1L,
      )

    assertFailsWith<IllegalArgumentException> { RunStateTransitions.archive(original, summary) }
  }

  // ---- dedupeDecision -----------------------------------------------------------------------

  @Test
  fun dedupeDecisionReusesAMatchingCommittedCompletedRecord() {
    val outcome = ToolOutcome.Success(buildJsonObject {})
    val existing =
      action(
        "a1",
        ToolKind.WRITE,
        ActionStatus.Completed(outcome),
        toolName = "writer",
        committed = true,
      )
    val decision =
      RunStateTransitions.dedupeDecision(
        listOf(existing),
        existing.idempotencyKey,
        ActionKey("key-a2"),
      )

    val reuse = assertIs<DedupeDecision.Reuse>(decision)
    assertEquals(outcome, reuse.outcome)
    assertEquals(ActionId("a1"), reuse.originalActionId)
  }

  @Test
  fun dedupeDecisionExecutesWhenNoMatchingRecordExists() {
    val decision =
      RunStateTransitions.dedupeDecision(emptyList(), "writer@1:{}", ActionKey("key-a1"))
    assertEquals(DedupeDecision.Execute, decision)
  }

  @Test
  fun dedupeDecisionExcludesTheCurrentActionsOwnValidatedRecord() {
    val ownRecord = action("a1", ToolKind.WRITE, ActionStatus.Validated, toolName = "writer")
    val decision =
      RunStateTransitions.dedupeDecision(
        listOf(ownRecord),
        ownRecord.idempotencyKey,
        ownRecord.key,
      )
    assertEquals(DedupeDecision.Execute, decision)
  }

  @Test
  fun dedupeDecisionDoesNotExcludeAHistoricalRecordSharingTheCurrentActionKey() {
    // G1: a reused model call id (or, before this record even exists, a coincidentally reused
    // durable key value) must not bypass cross-run dedupe - only the current action's own
    // Validated record (in the active run), identified by its own runtime-owned key, is excluded,
    // never a historical record by provider call id alone.
    val outcome = ToolOutcome.Success(buildJsonObject {})
    val historical =
      action(
        "call-0",
        ToolKind.WRITE,
        ActionStatus.Completed(outcome),
        toolName = "writer",
        committed = true,
      )
    val decision =
      RunStateTransitions.dedupeDecision(
        listOf(historical),
        historical.idempotencyKey,
        ActionKey("a-different-key-for-the-current-attempt"),
      )
    val reuse = assertIs<DedupeDecision.Reuse>(decision)
    assertEquals(outcome, reuse.outcome)
  }

  @Test
  fun dedupeDecisionIgnoresNonCommittedCompletedRecordsWithTheSameKey() {
    // F6: a Completed(Failure) left by e.g. recover(DidNotHappen) must not be a permanent barrier.
    val notCommitted =
      action(
        "a1",
        ToolKind.WRITE,
        ActionStatus.Completed(ToolOutcome.Failure("tool_error", "nope", RetryHint.LATER)),
        toolName = "writer",
        committed = false,
      )
    val decision =
      RunStateTransitions.dedupeDecision(
        listOf(notCommitted),
        notCommitted.idempotencyKey,
        ActionKey("key-a2"),
      )
    assertEquals(DedupeDecision.Execute, decision)
  }

  @Test
  fun dedupeDecisionIgnoresRejectedAndCancelledRecordsWithTheSameKey() {
    val rejected =
      action("a1", ToolKind.WRITE, ActionStatus.Rejected("denied", "no"), toolName = "writer")
    val cancelled = action("a2", ToolKind.WRITE, ActionStatus.Cancelled, toolName = "writer")
    val decision =
      RunStateTransitions.dedupeDecision(
        listOf(rejected, cancelled),
        rejected.idempotencyKey,
        ActionKey("key-a3"),
      )
    assertEquals(DedupeDecision.Execute, decision)
  }

  @Test
  fun dedupeDecisionBlocksOnAStartedRecord() {
    val started = action("a1", ToolKind.WRITE, ActionStatus.Started, toolName = "writer")
    val decision =
      RunStateTransitions.dedupeDecision(
        listOf(started),
        started.idempotencyKey,
        ActionKey("key-a2"),
      )
    val blocked = assertIs<DedupeDecision.Blocked>(decision)
    assertSame(started, blocked.record)
  }

  @Test
  fun dedupeDecisionBlocksOnAnUncertainRecordEvenAfterTheOwningRunWasArchived() {
    // F2: recover(Abort) archives the Uncertain record unchanged - it must still block replay.
    val uncertain =
      action("a1", ToolKind.WRITE, ActionStatus.Uncertain("timeout"), toolName = "writer")
    val decision =
      RunStateTransitions.dedupeDecision(
        listOf(uncertain), // as if now sitting in completedActions
        uncertain.idempotencyKey,
        ActionKey("key-a2"),
      )
    val blocked = assertIs<DedupeDecision.Blocked>(decision)
    assertSame(uncertain, blocked.record)
  }

  // ---- transcriptGroups / retainTranscript -----------------------------------------------

  @Test
  fun groupsPairResultsToNearestOpenOwner() {
    val transcript =
      listOf(
        Message.User("hi"),
        assistantCall("x"),
        toolResult("x"),
        assistantCall("x"),
        toolResult("x"),
      )

    val groups = transcriptGroups(transcript)

    assertEquals(
      listOf(
        TranscriptGroup(listOf(transcript[0]), protected = false),
        TranscriptGroup(listOf(transcript[1], transcript[2]), protected = false),
        TranscriptGroup(listOf(transcript[3], transcript[4]), protected = false),
      ),
      groups,
    )
  }

  @Test
  fun repeatedProviderIdDoesNotResolveLaterCall() {
    val transcript =
      listOf(
        Message.User("first"),
        assistantCall("x"),
        toolResult("x"),
        Message.User("second"),
        assistantCall("x"),
      )

    val groups = transcriptGroups(transcript)
    assertEquals(
      listOf(
        TranscriptGroup(listOf(transcript[0]), protected = false),
        TranscriptGroup(listOf(transcript[1], transcript[2]), protected = false),
        TranscriptGroup(listOf(transcript[3]), protected = false),
        TranscriptGroup(listOf(transcript[4]), protected = true),
      ),
      groups,
    )

    val retained = RunStateTransitions.retainTranscript(stateWith(transcript), cap = 2)

    assertEquals(listOf(transcript[3], transcript[4]), retained.transcript)
    assertEquals(3, retained.droppedMessages)
  }

  @Test
  fun protectedContentMayExceedCap() {
    val resolved = (1..6).flatMap { listOf(assistantCall("r$it"), toolResult("r$it")) }
    val unanswered = listOf(assistantCall("p1"), assistantCall("p2"), assistantCall("p3"))
    val transcript = resolved + unanswered

    val retained = RunStateTransitions.retainTranscript(stateWith(transcript), cap = 4)

    assertEquals(unanswered, retained.transcript)
    assertEquals(12, retained.droppedMessages)

    // Protected content alone above the cap: it stays, over the cap, and no exception is thrown.
    val tight = RunStateTransitions.retainTranscript(stateWith(transcript), cap = 2)
    assertEquals(unanswered, tight.transcript)
    assertTrue(tight.transcript.size > 2)
  }

  @Test
  fun belowCapIsIdentity() {
    val original = stateWith(listOf(Message.User("hi"), assistantCall("x"), toolResult("x")), 7)

    val retained = RunStateTransitions.retainTranscript(original, cap = 3)

    assertSame(original, retained)
    assertEquals(7, retained.droppedMessages)
  }

  @Test
  fun retentionIsIdempotent() {
    val transcript =
      listOf(
        Message.User("first"),
        assistantCall("a"),
        toolResult("a"),
        Message.User("second"),
        assistantCall("b"),
        toolResult("b"),
      )
    val original = stateWith(transcript)

    val once = RunStateTransitions.retainTranscript(original, cap = 3)
    val twice = RunStateTransitions.retainTranscript(once, cap = 3)

    assertNotSame(original, once)
    assertEquals(once, twice)
    assertSame(once, twice)
  }

  @Test
  fun ownerlessToolResultIsItsOwnGroup() {
    val transcript = listOf(toolResult("z"), Message.User("hi"))

    assertEquals(
      listOf(
        TranscriptGroup(listOf(transcript[0]), protected = false),
        TranscriptGroup(listOf(transcript[1]), protected = false),
      ),
      transcriptGroups(transcript),
    )

    val retained = RunStateTransitions.retainTranscript(stateWith(transcript), cap = 1)

    assertEquals(listOf(transcript[1]), retained.transcript)
    assertEquals(1, retained.droppedMessages)
  }

  @Test
  fun reopenPairsLaterRepeatedIdCallIndependently() {
    // The earlier group's result must not make the later call with the same provider id look
    // resolved: reopen normalisation and retention share one definition of pairing.
    val transcript =
      listOf(
        Message.User("first"),
        assistantCall("x"),
        toolResult("x"),
        Message.User("second"),
        assistantCall("x"),
      )
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = transcript,
        activeRun = run(RunPhase.GENERATING),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    assertEquals(transcript, result.transcript.take(transcript.size))
    val appended = result.transcript.drop(transcript.size)
    val paired = assertIs<Message.ToolResult>(appended.single())
    assertEquals(ActionId("x"), paired.actionId)
    val failure = assertIs<ToolOutcome.Failure>(paired.outcome)
    assertEquals(ErrorCodes.INTERRUPTED, failure.code)
  }

  @Test
  fun reopenLeavesALaterRepeatedIdCallWithAnUnresolvedRecordUnpaired() {
    val transcript =
      listOf(
        Message.User("first"),
        assistantCall("x"),
        toolResult("x"),
        Message.User("second"),
        assistantCall("x"),
      )
    val started = action("x", ToolKind.WRITE, ActionStatus.Started)
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = transcript,
        activeRun = run(RunPhase.GENERATING, actions = listOf(started)),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    assertEquals(transcript, result.transcript)
  }

  @Test
  fun pairingInsertsResultsIntoTheirOwnGroupAndIsIdempotent() {
    // The fabricated result belongs *inside* the orphan's own group, not at the transcript tail:
    // appended after the group closed it would be an ownerless group, leaving the owner unanswered
    // (protected forever) and gaining another fabricated result on every later normalisation.
    val transcript = listOf(assistantCall("x"), Message.User("next"), assistantCall("y"))
    val original =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript = transcript,
        activeRun = run(RunPhase.GENERATING),
      )

    val result = RunStateTransitions.normaliseInterrupted(original, "interrupted")

    assertEquals(5, result.transcript.size)
    assertEquals(transcript[0], result.transcript[0])
    val firstPaired = assertIs<Message.ToolResult>(result.transcript[1])
    assertEquals(ActionId("x"), firstPaired.actionId)
    assertEquals(ErrorCodes.INTERRUPTED, assertIs<ToolOutcome.Failure>(firstPaired.outcome).code)
    assertEquals(transcript[1], result.transcript[2])
    assertEquals(transcript[2], result.transcript[3])
    val secondPaired = assertIs<Message.ToolResult>(result.transcript[4])
    assertEquals(ActionId("y"), secondPaired.actionId)
    assertEquals(ErrorCodes.INTERRUPTED, assertIs<ToolOutcome.Failure>(secondPaired.outcome).code)

    // Nothing is left unanswered, so no group is protected and no result is ownerless.
    val groups = transcriptGroups(result.transcript)
    assertTrue(
      groups.none { it.protected },
      "no group may stay protected once every call is paired",
    )
    assertTrue(
      groups.none { it.messages.first() is Message.ToolResult },
      "a fabricated result must never land as an ownerless group",
    )

    // Idempotent: normalising the paired transcript again changes nothing.
    val again = RunStateTransitions.normaliseInterrupted(result, "interrupted")
    assertEquals(result.transcript, again.transcript)
  }

  @Test
  fun retentionSkipsProtectedGroupToDropLaterUnprotectedOnes() {
    val transcript =
      listOf(
        Message.User("u1"),
        assistantCall("p"),
        Message.User("u2"),
        assistantCall("q"),
        toolResult("q"),
        Message.User("u3"),
        assistantCall("r"),
        toolResult("r"),
      )

    val retained = RunStateTransitions.retainTranscript(stateWith(transcript), cap = 3)

    // The protected [A(p)] group is skipped; unprotected groups are removed oldest-first from both
    // sides of it until the cap is met.
    assertEquals(listOf(transcript[1], transcript[6], transcript[7]), retained.transcript)
    assertEquals(5, retained.droppedMessages)
    assertTrue(retained.transcript.size <= 3 + 1)
  }
}
