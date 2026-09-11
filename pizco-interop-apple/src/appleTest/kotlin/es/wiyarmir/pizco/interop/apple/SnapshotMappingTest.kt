package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.BudgetUsage as CoreBudgetUsage
import es.wiyarmir.pizco.budget.Budgets as CoreBudgets
import es.wiyarmir.pizco.runtime.SessionSnapshot as CoreSessionSnapshot
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.PendingConfirmation as CorePendingConfirmation
import es.wiyarmir.pizco.session.RunOutcome as CoreRunOutcome
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.RunState
import es.wiyarmir.pizco.session.RunSummary
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.tool.ToolKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private val args = buildJsonObject { put("city", JsonPrimitive("Bilbao")) }

private fun action(key: String, status: ActionStatus) =
  ActionRecord(
    actionId = ActionId("id-$key"),
    key = ActionKey(key),
    toolName = "book_flight",
    toolVersion = 3,
    kind = ToolKind.WRITE,
    arguments = args,
    idempotencyKey = "idem-$key",
    status = status,
  )

private val state =
  SessionState(
    sessionId = SessionId("session-1"),
    modelId = "scripted-1",
    transcript =
      listOf(Message.User("hi"), Message.Assistant("hello"), Message.User("book a flight")),
    cumulativeUsage = CoreBudgetUsage(turns = 4, toolCalls = 5, repairs = 1, elapsedMillis = 900),
    activeRun =
      RunState(
        runId = RunId("run-active"),
        phase = RunPhase.AWAITING_CONFIRMATION,
        budgets = CoreBudgets(),
        usage = CoreBudgetUsage(turns = 1),
        turn = 1,
        actions = listOf(action("key-active-uncertain", ActionStatus.Uncertain("in flight"))),
        pendingConfirmation =
          CorePendingConfirmation(
            actionId = ActionId("id-pending"),
            actionKey = ActionKey("key-pending"),
            toolName = "book_flight",
            toolVersion = 3,
            arguments = args,
            prompt = "book it?",
            createdAtMillis = 10,
            expiresAtMillis = 20,
          ),
      ),
    completedActions =
      listOf(
        action("key-started", ActionStatus.Started),
        action("key-uncertain", ActionStatus.Uncertain("cancelled during execution")),
        action("key-completed", ActionStatus.Completed(ToolOutcome.Success(JsonPrimitive(1)))),
        action("key-validated", ActionStatus.Validated),
        action(
          "key-rejected",
          ActionStatus.Rejected(ErrorCodes.DENIED_BY_USER, "rejected by user"),
        ),
      ),
    lastRun =
      RunSummary(
        runId = RunId("run-last"),
        outcome = CoreRunOutcome.FAILED,
        failureCode = "model_error",
        message = "boom",
        usage = CoreBudgetUsage(turns = 2, toolCalls = 1, repairs = 0, elapsedMillis = 42),
        finishedAtMillis = 5_000,
      ),
    droppedMessages = 7,
  )

class SnapshotMappingTest {

  private val snapshot = CoreSessionSnapshot(SessionId("session-1"), 12L, state).toFacade()

  @Test
  fun scalarsAreCarriedOver() {
    assertEquals("session-1", snapshot.sessionId)
    assertEquals(12L, snapshot.revision)
    assertEquals("scripted-1", snapshot.modelId)
    assertEquals(3, snapshot.transcriptSize)
    assertEquals(7, snapshot.droppedMessages)
    assertEquals(4, snapshot.cumulativeUsage.turns)
    assertEquals(5, snapshot.cumulativeUsage.toolCalls)
    assertEquals(1, snapshot.cumulativeUsage.repairs)
    assertEquals(900, snapshot.cumulativeUsage.elapsedMillis)
  }

  @Test
  fun onlyStartedAndUncertainActionsAreUnresolved() {
    assertEquals(
      listOf("key-active-uncertain", "key-started", "key-uncertain"),
      snapshot.unresolvedActions.map { it.actionKey },
    )
    assertEquals(
      listOf("uncertain", "started", "uncertain"),
      snapshot.unresolvedActions.map { it.status },
    )

    val started = snapshot.unresolvedActions[1]
    assertEquals("id-key-started", started.actionId)
    assertEquals("book_flight", started.toolName)
    assertEquals(3, started.toolVersion)
    assertEquals("""{"city":"Bilbao"}""", started.argumentsJson)
    assertEquals("idem-key-started", started.idempotencyKey)
  }

  @Test
  fun theActiveRunsBarrierIsUnresolvedButNotReconcileAddressable() {
    // A RECOVERY_REQUIRED run is left unarchived by core, so its Uncertain record lives in
    // activeRun.actions; Session.reconcile searches completedActions alone.
    val recovering =
      CoreSessionSnapshot(
          SessionId("session-3"),
          4L,
          SessionState(
            sessionId = SessionId("session-3"),
            modelId = "scripted-1",
            activeRun =
              RunState(
                runId = RunId("run-recovering"),
                phase = RunPhase.RECOVERY_REQUIRED,
                budgets = CoreBudgets(),
                usage = CoreBudgetUsage(turns = 1),
                turn = 1,
                actions =
                  listOf(action("key-in-flight", ActionStatus.Uncertain("cancelled mid-write"))),
                recoveryActionKey = ActionKey("key-in-flight"),
              ),
            completedActions =
              listOf(
                action("key-historical", ActionStatus.Started),
                action(
                  "key-done",
                  ActionStatus.Completed(ToolOutcome.Success(JsonPrimitive(1))),
                ),
              ),
          ),
        )
        .toFacade()

    assertEquals(2, recovering.unresolvedActions.size, "got ${recovering.unresolvedActions}")
    assertEquals(
      listOf("key-in-flight", "key-historical"),
      recovering.unresolvedActions.map { it.actionKey },
    )
    assertEquals(listOf(false, true), recovering.unresolvedActions.map { it.reconcileAddressable })
  }

  @Test
  fun pendingConfirmationComesFromTheActiveRun() {
    val pending = snapshot.pendingConfirmation!!
    assertEquals("id-pending", pending.actionId)
    assertEquals("key-pending", pending.actionKey)
    assertEquals("book it?", pending.prompt)
    assertEquals(10, pending.createdAtEpochMillis)
    assertEquals(20, pending.expiresAtEpochMillis)
  }

  @Test
  fun lastRunIsFlattened() {
    val lastRun = snapshot.lastRun!!
    assertEquals("run-last", lastRun.runId)
    assertEquals("FAILED", lastRun.outcome)
    assertEquals("model_error", lastRun.failureCode)
    assertEquals("boom", lastRun.message)
    assertEquals(2, lastRun.usage.turns)
    assertEquals(42, lastRun.usage.elapsedMillis)
    assertEquals(5_000, lastRun.finishedAtEpochMillis)
  }

  @Test
  fun stateJsonDecodesBackToAnEqualCoreState() {
    assertEquals(
      state,
      PizcoJson.decodeFromString(SessionState.serializer(), snapshot.stateJson),
    )
  }

  @Test
  fun anEmptySessionHasNoPendingConfirmationLastRunOrUnresolvedActions() {
    val empty =
      CoreSessionSnapshot(
          SessionId("session-2"),
          1L,
          SessionState(sessionId = SessionId("session-2"), modelId = "scripted-1"),
        )
        .toFacade()

    assertNull(empty.pendingConfirmation)
    assertNull(empty.lastRun)
    assertEquals(emptyList(), empty.unresolvedActions)
    assertEquals(0, empty.transcriptSize)
  }
}
