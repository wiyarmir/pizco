package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.BudgetLimit
import es.wiyarmir.pizco.budget.BudgetUsage as CoreBudgetUsage
import es.wiyarmir.pizco.runtime.ConfirmationDecision as CoreConfirmationDecision
import es.wiyarmir.pizco.runtime.ReconcileFailure
import es.wiyarmir.pizco.runtime.RecoveryResolution as CoreRecoveryResolution
import es.wiyarmir.pizco.runtime.RunFailure as CoreRunFailure
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.PendingConfirmation as CorePendingConfirmation
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import es.wiyarmir.pizco.tool.ToolKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The ten nullable properties of [RunOutcome]: `runId`, `text`, `question`, `pendingConfirmation`,
 * `exhaustedLimit`, `failure`, `recovery`, `usage`, `hostCallbackFailure`, `sinkDetached`. Kotlin
 * has no reflection on Native, so the count is pinned here and asserted by `setFields covers every
 * nullable property of RunOutcome`: a field added to [RunOutcome] without a line in [setFields]
 * fails that test.
 */
private const val NULLABLE_FIELD_COUNT = 10

/** The nullable fields of [RunOutcome], so a test can assert the whole shape and not one field. */
private fun RunOutcome.setFields(): Set<String> = buildSet {
  if (runId != null) add("runId")
  if (text != null) add("text")
  if (question != null) add("question")
  if (pendingConfirmation != null) add("pendingConfirmation")
  if (exhaustedLimit != null) add("exhaustedLimit")
  if (failure != null) add("failure")
  if (recovery != null) add("recovery")
  if (usage != null) add("usage")
  if (hostCallbackFailure != null) add("hostCallbackFailure")
  if (sinkDetached != null) add("sinkDetached")
}

private val usage = CoreBudgetUsage(turns = 2, toolCalls = 3, repairs = 1, elapsedMillis = 1_234)

private val arguments = buildJsonObject { put("city", JsonPrimitive("Bilbao")) }

private fun record(status: ActionStatus, key: String = "key-1") =
  ActionRecord(
    actionId = ActionId("action-1"),
    key = ActionKey(key),
    toolName = "book_flight",
    toolVersion = 3,
    kind = ToolKind.WRITE,
    arguments = arguments,
    idempotencyKey = "idem-1",
    status = status,
    committed = false,
  )

class RunOutcomeMappingTest {

  @Test
  fun setFieldsCoversEveryNullablePropertyOfRunOutcome() {
    val everythingSet =
      RunOutcome(
        kind = RunOutcomeKind.FAILED,
        runId = "run",
        text = "text",
        question = "question",
        pendingConfirmation = PendingConfirmation("a", "k", "t", 1, "{}", "prompt", 0, null),
        exhaustedLimit = "TURNS",
        failure = RunFailure("code", "message"),
        recovery = RecoveryRequest("a", "k", "t", 1, "{}", "idem"),
        usage = BudgetUsage(0, 0, 0, 0),
        hostCallbackFailure = "host",
        sinkDetached = "sink",
        lateCompletions = 0,
      )

    assertEquals(
      NULLABLE_FIELD_COUNT,
      everythingSet.setFields().size,
      "got ${everythingSet.setFields()}",
    )
  }

  @Test
  fun completedCarriesTextAndUsage() {
    val outcome = RunResult.Completed(RunId("run-1"), "done", usage).toOutcome()

    assertEquals(RunOutcomeKind.COMPLETED, outcome.kind)
    assertEquals(setOf("runId", "text", "usage"), outcome.setFields())
    assertEquals("run-1", outcome.runId)
    assertEquals("done", outcome.text)
    assertEquals(2, outcome.usage?.turns)
    assertEquals(3, outcome.usage?.toolCalls)
    assertEquals(1, outcome.usage?.repairs)
    assertEquals(1_234, outcome.usage?.elapsedMillis)
    assertEquals(0, outcome.lateCompletions)
  }

  @Test
  fun awaitingInputCarriesQuestion() {
    val outcome = RunResult.AwaitingInput(RunId("run-2"), "which date?", usage).toOutcome()

    assertEquals(RunOutcomeKind.AWAITING_INPUT, outcome.kind)
    assertEquals(setOf("runId", "question", "usage"), outcome.setFields())
    assertEquals("which date?", outcome.question)
  }

  @Test
  fun awaitingConfirmationCarriesThePendingConfirmation() {
    val pending =
      CorePendingConfirmation(
        actionId = ActionId("action-1"),
        actionKey = ActionKey("key-1"),
        toolName = "book_flight",
        toolVersion = 3,
        arguments = arguments,
        prompt = "book it?",
        createdAtMillis = 1_000,
        expiresAtMillis = 2_000,
      )

    val outcome = RunResult.AwaitingConfirmation(RunId("run-3"), pending, usage).toOutcome()

    assertEquals(RunOutcomeKind.AWAITING_CONFIRMATION, outcome.kind)
    assertEquals(setOf("runId", "pendingConfirmation", "usage"), outcome.setFields())
    val facade = outcome.pendingConfirmation!!
    assertEquals("action-1", facade.actionId)
    assertEquals("key-1", facade.actionKey)
    assertEquals("book_flight", facade.toolName)
    assertEquals(3, facade.toolVersion)
    assertEquals("""{"city":"Bilbao"}""", facade.argumentsJson)
    assertEquals("book it?", facade.prompt)
    assertEquals(1_000, facade.createdAtEpochMillis)
    assertEquals(2_000, facade.expiresAtEpochMillis)
  }

  @Test
  fun pendingConfirmationWithoutExpiryKeepsANullExpiry() {
    val pending =
      CorePendingConfirmation(
        actionId = ActionId("action-1"),
        actionKey = ActionKey("key-1"),
        toolName = "book_flight",
        toolVersion = 3,
        arguments = arguments,
        prompt = "book it?",
        createdAtMillis = 1_000,
        expiresAtMillis = null,
      )

    val outcome = RunResult.AwaitingConfirmation(RunId("run-3"), pending, usage).toOutcome()

    assertNull(outcome.pendingConfirmation?.expiresAtEpochMillis)
  }

  @Test
  fun exhaustedCarriesTheLimitName() {
    for (limit in BudgetLimit.entries) {
      val outcome = RunResult.Exhausted(RunId("run-4"), limit, usage).toOutcome()

      assertEquals(RunOutcomeKind.EXHAUSTED, outcome.kind)
      assertEquals(setOf("runId", "exhaustedLimit", "usage"), outcome.setFields())
      assertEquals(limit.name, outcome.exhaustedLimit)
    }
  }

  @Test
  fun failedCarriesCodeAndMessageButNotTheCause() {
    val failure = CoreRunFailure("model_error", "boom", IllegalStateException("cause"))

    val outcome = RunResult.Failed(RunId("run-5"), failure, usage).toOutcome()

    assertEquals(RunOutcomeKind.FAILED, outcome.kind)
    assertEquals(setOf("runId", "failure", "usage"), outcome.setFields())
    assertEquals("model_error", outcome.failure?.code)
    assertEquals("boom", outcome.failure?.message)
  }

  @Test
  fun recoveryRequiredCarriesTheActionIdentifiers() {
    val outcome =
      RunResult.RecoveryRequired(
          RunId("run-6"),
          record(ActionStatus.Uncertain("cancelled during execution")),
          usage,
        )
        .toOutcome()

    assertEquals(RunOutcomeKind.RECOVERY_REQUIRED, outcome.kind)
    assertEquals(setOf("runId", "recovery", "usage"), outcome.setFields())
    val recovery = outcome.recovery!!
    assertEquals("action-1", recovery.actionId)
    assertEquals("key-1", recovery.actionKey)
    assertEquals("book_flight", recovery.toolName)
    assertEquals(3, recovery.toolVersion)
    assertEquals("""{"city":"Bilbao"}""", recovery.argumentsJson)
    assertEquals("idem-1", recovery.idempotencyKey)
  }

  @Test
  fun busyCarriesTheRunIdOnly() {
    val outcome = RunResult.Busy(RunId("run-7")).toOutcome()

    assertEquals(RunOutcomeKind.BUSY, outcome.kind)
    assertEquals(setOf("runId"), outcome.setFields())
    assertEquals("run-7", outcome.runId)
  }

  @Test
  fun storeFailuresMapToDistinctKinds() {
    val conflict =
      StoreFailure.Conflict(Versioned(7L, SessionState(sessionId = SessionId("s"), modelId = "m")))
        .toStoreError()
    assertEquals(StoreErrorKind.CONFLICT, conflict.kind)
    assertEquals(7L, conflict.currentRevision)

    val conflictWithoutCurrent = StoreFailure.Conflict(null).toStoreError()
    assertEquals(StoreErrorKind.CONFLICT, conflictWithoutCurrent.kind)
    assertNull(conflictWithoutCurrent.currentRevision)

    val incompatible = StoreFailure.IncompatibleFormat(found = 2, expected = 1).toStoreError()
    assertEquals(StoreErrorKind.INCOMPATIBLE_FORMAT, incompatible.kind)
    assertTrue(incompatible.message.contains("2"), incompatible.message)
    assertNull(incompatible.currentRevision)

    val io = StoreFailure.Io("disk on fire").toStoreError()
    assertEquals(StoreErrorKind.IO, io.kind)
    assertEquals("disk on fire", io.message)
    assertNull(io.currentRevision)
  }

  @Test
  fun reconcileFailuresMapToDistinctKinds() {
    assertEquals(
      ReconcileOutcomeKind.NOT_FOUND,
      (ReconcileFailure.NotFound as ReconcileFailure).toReconcileOutcome().kind,
    )
    assertEquals(
      ReconcileOutcomeKind.NOT_UNRESOLVED,
      ReconcileFailure.NotUnresolved().toReconcileOutcome().kind,
    )
    assertEquals(
      ReconcileOutcomeKind.BUSY,
      (ReconcileFailure.Busy as ReconcileFailure).toReconcileOutcome().kind,
    )

    val store = ReconcileFailure.Store(StoreFailure.Io("disk on fire")).toReconcileOutcome()
    assertEquals(ReconcileOutcomeKind.STORE_IO, store.kind)
    assertEquals(StoreErrorKind.IO, store.error?.kind)
    assertNull(store.snapshot)
    assertNull(store.message)
  }

  @Test
  fun notUnresolvedCarriesCoreExplanationAsAMessage() {
    val outcome = ReconcileFailure.NotUnresolved("belongs to the active run").toReconcileOutcome()

    assertEquals(ReconcileOutcomeKind.NOT_UNRESOLVED, outcome.kind)
    assertEquals("belongs to the active run", outcome.message)
    assertNull(outcome.error)

    // The core default is carried through too, rather than dropped for a facade string.
    assertEquals(
      "action is not an unresolved WRITE barrier",
      ReconcileFailure.NotUnresolved().toReconcileOutcome().message,
    )
  }

  @Test
  fun budgetsRoundTripToCore() {
    val core =
      Budgets(
          maxTurns = 5,
          maxToolCalls = 6,
          maxRepairs = 2,
          wallDeadlineMillis = 30_000,
          maxArgumentBytes = 1_024,
          maxToolResultBytes = 2_048,
          maxOutputTokens = 512,
        )
        .toCore()

    assertEquals(5, core.maxTurns)
    assertEquals(6, core.maxToolCalls)
    assertEquals(2, core.maxRepairs)
    assertEquals(30_000.milliseconds, core.wallDeadline)
    assertEquals(1_024, core.maxArgumentBytes)
    assertEquals(2_048, core.maxToolResultBytes)
    assertEquals(512, core.maxOutputTokens)
  }

  /**
   * `0` is the boundary's spelling of core's own default, which is "no cap": a host that never
   * names a token bound must reach core with `null` and not with a zero-token generation (R-225).
   */
  @Test
  fun anUnsetOutputTokenBoundReachesCoreAsNoBound() {
    val core =
      Budgets(
          maxTurns = 5,
          maxToolCalls = 6,
          maxRepairs = 2,
          wallDeadlineMillis = 30_000,
          maxArgumentBytes = 1_024,
          maxToolResultBytes = 2_048,
        )
        .toCore()

    assertNull(core.maxOutputTokens)
  }

  @Test
  fun confirmationDecisionsMapToCore() {
    val approve = ConfirmationDecision(ConfirmationDecisionKind.APPROVE, "key-1", null).toCore()
    assertEquals(CoreConfirmationDecision.Approve(ActionKey("key-1")), approve)

    val reject = ConfirmationDecision(ConfirmationDecisionKind.REJECT, "key-1", "nope").toCore()
    assertEquals(CoreConfirmationDecision.Reject(ActionKey("key-1"), "nope"), reject)

    val rejectDefault =
      ConfirmationDecision(ConfirmationDecisionKind.REJECT, "key-1", null).toCore()
    assertEquals(CoreConfirmationDecision.Reject(ActionKey("key-1")), rejectDefault)
  }

  @Test
  fun recoveryResolutionsMapToCoreIncludingAbort() {
    val succeeded =
      RecoveryResolution(RecoveryResolutionKind.SUCCEEDED, """{"ok":true}""", null).toCore()
    assertTrue(succeeded is CoreRecoveryResolution.Succeeded)

    val didNotHappen =
      RecoveryResolution(RecoveryResolutionKind.DID_NOT_HAPPEN, null, "nothing committed").toCore()
    assertEquals(CoreRecoveryResolution.DidNotHappen("nothing committed"), didNotHappen)

    val abort = RecoveryResolution(RecoveryResolutionKind.ABORT, null, null).toCore()
    assertEquals(CoreRecoveryResolution.Abort, abort)
  }
}
