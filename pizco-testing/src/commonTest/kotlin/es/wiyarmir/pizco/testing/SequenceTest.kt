package es.wiyarmir.pizco.testing

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.BudgetLimit
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.policy.AllowAllPolicy
import es.wiyarmir.pizco.policy.ExecutionPolicy
import es.wiyarmir.pizco.policy.PolicyContext
import es.wiyarmir.pizco.policy.PolicyDecision
import es.wiyarmir.pizco.policy.ValidatedAction
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.ReconcileFailure
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.RunOutcome
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.RunState
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.TestTimeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Regression tests for PR #1 findings F1, F2, F6, F7: operation identity independent of model call
 * ids, and unresolved-write replay barriers surviving cancellation/abort until reconciled.
 */
class SequenceTest {

  private fun config(
    adapter: ScriptedModelAdapter,
    tool: RecordingTool<EchoInput, EchoOutput>,
    store: SessionStore = InMemorySessionStore(),
  ): SessionConfig =
    SessionConfig(
      adapter = adapter,
      tools = ToolRegistry.build { add(tool) },
      instructions = "be nice",
      policy = AllowAllPolicy,
      store = store,
    )

  // ---- F1: cancellation before the Completed result is persisted --------------------------

  @Test
  fun cancellationBeforeResultCommitPreservesWriteRecovery() = runTest {
    withTimeout(30.seconds) {
      val delegate = InMemorySessionStore()
      val faultStore = BarrierStore(delegate)
      // Arrives (and suspends) on the CAS whose new state would move w1's record to Completed -
      // simulating a cancellation/crash landing after the tool call returned but before its
      // result was durably persisted (the delegate is never called with that state).
      val commitBarrier = faultStore.beforePersist { state ->
        (state.activeRun?.actions ?: emptyList()).any {
          it.actionId.value == "w1" && it.status is ActionStatus.Completed
        }
      }
      val tool = echoTool(kind = ToolKind.WRITE)
      val adapter =
        ScriptedModelAdapter(
          listOf(
            ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
            ScriptedModelAdapter.text("done"),
          )
        )
      val sessionId = SessionId("f1")
      val session = Session(sessionId, config(adapter, tool, faultStore))

      // Run inside a child job: cancelling it at the barrier cancels this job (and only this
      // job), so it need not be caught explicitly here.
      val job = launch { session.send("hi") }
      commitBarrier.arrived.await()
      job.cancel()
      commitBarrier.release()
      job.join()

      // Reopen on the delegate (the durable store): the run is still paused for recovery, so a
      // plain send() must fail closed rather than silently resuming.
      val reopened = Session(sessionId, config(ScriptedModelAdapter(emptyList()), tool, delegate))
      val sendResult = reopened.send("again")
      val failed = assertIs<RunResult.Failed>(sendResult)
      assertEquals("invalid_resume", failed.failure.code)

      assertEquals(RunPhase.RECOVERY_REQUIRED, reopened.snapshots.value!!.state.activeRun?.phase)
      assertEquals(1, tool.invocationCount, "the tool must not run again after the crash")

      // Abort the recovery: the unresolved-write barrier lands in completedActions.
      val w1Key =
        reopened.snapshots.value!!
          .state
          .activeRun!!
          .actions
          .single { it.actionId.value == "w1" }
          .key
      assertIs<RunResult.Failed>(reopened.recover(w1Key, RecoveryResolution.Abort))
      assertEquals(null, reopened.snapshots.value!!.state.activeRun)

      // A later run whose adapter makes the identical WRITE request (fresh action id) must be
      // refused - not silently replayed - by the dedupe barrier: the request is actually made
      // (the adapter's script is fully consumed), but the tool itself must not run again.
      val secondAdapter =
        ScriptedModelAdapter(
          listOf(
            ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w2"),
            ScriptedModelAdapter.text("done"),
          )
        )
      val blockedSession = Session(sessionId, config(secondAdapter, tool, delegate))
      val blockedResult = blockedSession.send("again")
      assertIs<RunResult.Completed>(blockedResult)
      assertEquals(1, tool.invocationCount, "the write must not replay while unresolved")
      val rejected =
        blockedSession.snapshots.value!!
          .state
          .transcript
          .filterIsInstance<Message.ToolResult>()
          .single { it.actionId.value == "w2" }
          .outcome
      val blockedFailure = assertIs<ToolOutcome.Failure>(rejected)
      assertEquals(ErrorCodes.UNRESOLVED_WRITE, blockedFailure.code)
    }
  }

  // ---- F2: recover(Abort) keeps the barrier; reconcile lifts it ----------------------------

  @Test
  fun abortDoesNotAuthorizeReplayOfUnresolvedWrite() = runTest {
    val tool =
      echoTool(kind = ToolKind.WRITE) { _, _ -> raise(ToolFailure.Uncertain("network timeout")) }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val store = InMemorySessionStore()
    val sessionId = SessionId("f2")
    val session = Session(sessionId, config(adapter, tool, store))

    val recoveryRequired = assertIs<RunResult.RecoveryRequired>(session.send("hi"))
    assertIs<RunResult.Failed>(
      session.recover(recoveryRequired.action.key, RecoveryResolution.Abort)
    )
    assertEquals(null, session.snapshots.value!!.state.activeRun)

    // Same WRITE arguments, new run, new action id: must be blocked, not replayed.
    val secondAdapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val blockedSession = Session(sessionId, config(secondAdapter, tool, store))
    val blockedResult = blockedSession.send("again")
    assertIs<RunResult.Completed>(blockedResult)
    assertEquals(1, tool.invocationCount, "the write must not replay while unresolved")
    val rejected =
      blockedSession.snapshots.value!!
        .state
        .transcript
        .filterIsInstance<Message.ToolResult>()
        .single { it.actionId.value == "w2" }
        .outcome
    val failure = assertIs<ToolOutcome.Failure>(rejected)
    assertEquals(ErrorCodes.UNRESOLVED_WRITE, failure.code)

    // w1's own barrier is still unresolved (Uncertain in completedActions): finishing this whole
    // second run - a plain Completed run, unrelated to w1 - must not fabricate a ToolResult for
    // w1's still-orphaned assistant call. Only recover()/reconcile() may ever pair it.
    assertTrue(
      blockedSession.snapshots.value!!
        .state
        .transcript
        .filterIsInstance<Message.ToolResult>()
        .none { it.actionId.value == "w1" },
      "w1 must never gain a ToolResult while its barrier remains unresolved",
    )

    // Reconcile the barrier away: the same request can now execute.
    val reconciled =
      blockedSession.reconcile(
        recoveryRequired.action.key,
        RecoveryResolution.DidNotHappen("verified: nothing committed"),
      )
    assertIs<arrow.core.Either.Right<*>>(reconciled)

    val thirdAdapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w3"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val finalSession = Session(sessionId, config(thirdAdapter, tool, store))
    val finalResult = assertIs<RunResult.RecoveryRequired>(finalSession.send("again"))
    assertEquals(2, tool.invocationCount, "reconciling DidNotHappen must allow the write to retry")

    // Close out w3's own (unrelated) pause so a later run can complete normally and give
    // normaliseInterrupted a chance to sweep the whole transcript.
    assertIs<RunResult.Failed>(
      finalSession.recover(finalResult.action.key, RecoveryResolution.Abort)
    )

    val fourthAdapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("all done")))
    val fourthSession = Session(sessionId, config(fourthAdapter, tool, store))
    assertIs<RunResult.Completed>(fourthSession.send("wrap up"))

    // w1's barrier is now resolved (reconcile(DidNotHappen) above): once a run actually completes
    // and normaliseInterrupted sweeps the transcript, w1's long-orphaned assistant call is paired -
    // always with an `interrupted` result, never with the record's outcome (R-58): the runtime does
    // not infer an orphan's outcome from an ActionRecord, and a model retry reaches the committed
    // outcome through operation-key dedupe instead.
    val w1Results =
      fourthSession.snapshots.value!!
        .state
        .transcript
        .filterIsInstance<Message.ToolResult>()
        .filter { it.actionId.value == "w1" }
    assertEquals(1, w1Results.size, "w1 must gain exactly one ToolResult")
    val w1Outcome = assertIs<ToolOutcome.Failure>(w1Results.single().outcome)
    assertEquals(ErrorCodes.INTERRUPTED, w1Outcome.code)
  }

  // ---- F6: an unresolved write resolved as DidNotHappen (not committed) can be retried -----

  @Test
  fun verifiedNotCommittedWriteCanBeRetried() = runTest {
    var calls = 0
    val tool =
      echoTool(kind = ToolKind.WRITE) { input, _ ->
        calls++
        if (calls == 1) raise(ToolFailure.Uncertain("network timeout")) else EchoOutput(input.text)
      }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val session = Session(SessionId("f6"), config(adapter, tool))

    val recovery = assertIs<RunResult.RecoveryRequired>(session.send("hi"))
    val result =
      session.recover(
        recovery.action.key,
        RecoveryResolution.DidNotHappen("verified: nothing committed"),
      )

    assertIs<RunResult.Completed>(result)
    assertEquals(2, tool.invocationCount, "a non-committed write must be retried, not deduped")
  }

  // ---- F7: dedupe must ignore reused model call ids across runs ---------------------------

  @Test
  fun reusedActionIdInLaterRunCannotBypassWriteDedupe() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE)
    val store = InMemorySessionStore()
    val sessionId = SessionId("f7")

    val firstAdapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("same"), id = "call-0"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val firstSession = Session(sessionId, config(firstAdapter, tool, store))
    assertIs<RunResult.Completed>(firstSession.send("hi"))
    assertEquals(1, tool.invocationCount)

    // A later run whose adapter also emits "call-0" for the identical WRITE arguments (provider
    // id reuse) must still be deduped - dedupe must not exclude a historical record merely
    // because it shares an action id with the current one.
    val secondAdapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("same"), id = "call-0"),
          ScriptedModelAdapter.text("done again"),
        )
      )
    val secondSession = Session(sessionId, config(secondAdapter, tool, store))
    val result = secondSession.send("again")

    assertIs<RunResult.Completed>(result)
    assertEquals(1, tool.invocationCount, "reused call-id must not bypass cross-run dedupe")
  }

  // ---- G1: a runtime-owned ActionKey scopes approvals to the run that issued them ----------

  @Test
  fun approvalCannotCrossRunsWhenProviderReusesId() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE)
    val policy =
      object : ExecutionPolicy {
        override suspend fun decide(
          action: ValidatedAction,
          context: PolicyContext,
        ): PolicyDecision = PolicyDecision.RequireConfirmation("confirm?")
      }
    val store = InMemorySessionStore()
    val sessionId = SessionId("g1")

    // Run A: call-0 with arguments A - approved and completes.
    val adapterA =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("A"), id = "call-0"),
          ScriptedModelAdapter.text("done A"),
        )
      )
    val sessionA = Session(sessionId, config(adapterA, tool, store).copy(policy = policy))
    val awaitingA = assertIs<RunResult.AwaitingConfirmation>(sessionA.send("hi"))
    val keyA = awaitingA.pending.actionKey
    val completedA = sessionA.resume(ConfirmationDecision.Approve(keyA))
    assertIs<RunResult.Completed>(completedA)
    assertEquals(1, tool.invocationCount)

    // Run B: the provider reuses call-0 for a distinct operation, arguments B.
    val adapterB =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("B"), id = "call-0"),
          ScriptedModelAdapter.text("done B"),
        )
      )
    val sessionB = Session(sessionId, config(adapterB, tool, store).copy(policy = policy))
    val awaitingB = assertIs<RunResult.AwaitingConfirmation>(sessionB.send("again"))
    assertEquals("call-0", awaitingB.pending.actionId.value)
    val keyB = awaitingB.pending.actionKey

    // Redelivering A's stale approval must not approve B: A's key no longer matches B's pending
    // confirmation, even though both share the provider call id "call-0".
    val stale = sessionB.resume(ConfirmationDecision.Approve(keyA))
    val failed = assertIs<RunResult.Failed>(stale)
    assertEquals(FailureCodes.INVALID_RESUME, failed.failure.code)
    assertEquals(1, tool.invocationCount, "B must not execute from a decision targeting A")
    assertEquals(
      RunPhase.AWAITING_CONFIRMATION,
      sessionB.snapshots.value!!.state.activeRun!!.phase,
      "B must still be pending",
    )

    // B's own key approves it.
    val completedB = sessionB.resume(ConfirmationDecision.Approve(keyB))
    assertIs<RunResult.Completed>(completedB)
    assertEquals(2, tool.invocationCount)
  }

  // ---- G2: reconcile touches exactly the matching durable record, never a lookalike -------

  @Test
  fun reconcilingOneHistoricalIdDoesNotOverwriteAnotherOperation() = runTest {
    val tool =
      echoTool(kind = ToolKind.WRITE) { _, _ -> raise(ToolFailure.Uncertain("network timeout")) }
    val store = InMemorySessionStore()
    val sessionId = SessionId("g2")

    // Run A: call-0 with arguments A, left Uncertain via recover(Abort).
    val adapterA =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("A"), id = "call-0"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sessionA = Session(sessionId, config(adapterA, tool, store))
    val recoveryA = assertIs<RunResult.RecoveryRequired>(sessionA.send("hi"))
    assertIs<RunResult.Failed>(sessionA.recover(recoveryA.action.key, RecoveryResolution.Abort))

    // Run B: the provider reuses call-0 for a distinct operation, arguments B, also left
    // Uncertain via recover(Abort).
    val adapterB =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("B"), id = "call-0"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sessionB = Session(sessionId, config(adapterB, tool, store))
    val recoveryB = assertIs<RunResult.RecoveryRequired>(sessionB.send("again"))
    assertIs<RunResult.Failed>(sessionB.recover(recoveryB.action.key, RecoveryResolution.Abort))

    val beforeReconcile = either { store.load(sessionId) }.getOrNull()!!.value
    val recordBBefore = beforeReconcile.completedActions.single { it.key == recoveryB.action.key }

    val reconciled =
      sessionB.reconcile(recoveryA.action.key, RecoveryResolution.DidNotHappen("verified: A"))
    assertIs<arrow.core.Either.Right<*>>(reconciled)

    val afterReconcile = either { store.load(sessionId) }.getOrNull()!!.value
    val recordA = afterReconcile.completedActions.single { it.key == recoveryA.action.key }
    assertIs<ActionStatus.Completed>(recordA.status)

    val recordBAfter = afterReconcile.completedActions.single { it.key == recoveryB.action.key }
    assertEquals(recordBBefore, recordBAfter, "B's record must be untouched by reconciling A")
    assertIs<ActionStatus.Uncertain>(recordBAfter.status)

    // B's own barrier is still unresolved: a fresh request with B's arguments is still Blocked.
    val thirdAdapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("B"), id = "call-2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val thirdSession = Session(sessionId, config(thirdAdapter, tool, store))
    val blockedResult = thirdSession.send("try B again")
    assertIs<RunResult.Completed>(blockedResult)
    val rejected =
      thirdSession.snapshots.value!!
        .state
        .transcript
        .filterIsInstance<Message.ToolResult>()
        .single { it.actionId.value == "call-2" }
        .outcome
    val failure = assertIs<ToolOutcome.Failure>(rejected)
    assertEquals(ErrorCodes.UNRESOLVED_WRITE, failure.code)
  }

  // ---- recover()/reconcile() key mismatch cases --------------------------------------------

  @Test
  fun recoverWithWrongKeyFailsInvalidResumeAndLeavesTheCheckpointUntouched() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> raise(ToolFailure.Uncertain("timeout")) }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val session = Session(SessionId("g1-wrong-key"), config(adapter, tool))
    val recovery = assertIs<RunResult.RecoveryRequired>(session.send("hi"))

    val wrong = session.recover(ActionKey("not-the-key"), RecoveryResolution.Abort)

    val failed = assertIs<RunResult.Failed>(wrong)
    assertEquals(FailureCodes.INVALID_RESUME, failed.failure.code)
    assertEquals(RunPhase.RECOVERY_REQUIRED, session.snapshots.value!!.state.activeRun!!.phase)

    val result = session.recover(recovery.action.key, RecoveryResolution.Abort)
    assertIs<RunResult.Failed>(result)
    assertEquals(FailureCodes.RECOVERY_ABORTED, result.failure.code)
  }

  @Test
  fun reconcileWithWrongKeyFailsNotFound() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> raise(ToolFailure.Uncertain("timeout")) }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val store = InMemorySessionStore()
    val sessionId = SessionId("g2-wrong-key")
    val session = Session(sessionId, config(adapter, tool, store))
    val recovery = assertIs<RunResult.RecoveryRequired>(session.send("hi"))
    assertIs<RunResult.Failed>(session.recover(recovery.action.key, RecoveryResolution.Abort))

    val result =
      session.reconcile(ActionKey("not-the-key"), RecoveryResolution.DidNotHappen("nope"))

    assertEquals(ReconcileFailure.NotFound, result.leftOrNull())
  }

  // ---- operationKey coverage: a WRITE tool's own identity, in both directions -------------

  @Test
  fun operationKeyGroupsDifferentArgumentsIntoOneLogicalOperation() = runTest {
    // The tool's operationKey ignores `attempt` entirely - two requests with different arguments
    // (different attempt numbers) are still the same logical operation.
    val tool = attemptTool(operationKeyFn = { it.text })
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("attempt", attemptArgs("w", attempt = 1), id = "a1"),
          ScriptedModelAdapter.call("attempt", attemptArgs("w", attempt = 2), id = "a2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val session =
      Session(
        SessionId("operation-key-groups"),
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build { add(tool) },
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = InMemorySessionStore(),
        ),
      )
    val recorder = EventRecorder()

    val result = session.send("hi", recorder)

    assertIs<RunResult.Completed>(result)
    assertEquals(
      1,
      tool.invocationCount,
      "same operationKey despite different arguments must dedupe to one invocation",
    )
    assertTrue(
      recorder.ofType<RunEvent.ActionDeduplicated>().any { it.actionId == ActionId("a2") },
      "the second call must be reported as deduplicated",
    )
  }

  @Test
  fun operationKeyDistinguishesIdenticalArgumentsAsSeparateOperations() = runTest {
    // The tool derives its key from a per-call attempt counter it maintains itself (independent
    // of the decoded input) - even byte-identical arguments across two calls are two distinct
    // operations, because the tool has opted out of the canonical-arguments default.
    var attempt = 0
    val tool = attemptTool(operationKeyFn = { "attempt-${attempt++}" })
    val args = attemptArgs("w", attempt = 1)
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("attempt", args, id = "a1"),
          ScriptedModelAdapter.call("attempt", args, id = "a2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val session =
      Session(
        SessionId("operation-key-distinguishes"),
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build { add(tool) },
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = InMemorySessionStore(),
        ),
      )

    val result = session.send("hi")

    assertIs<RunResult.Completed>(result)
    assertEquals(
      2,
      tool.invocationCount,
      "distinct operationKeys for identical arguments must not be deduped",
    )
  }

  // ---- oversized WRITE result after a successful call is still committed ------------------

  @Test
  fun oversizedResultAfterSuccessfulWriteIsCommitted() = runTest {
    val bigOutput = "x".repeat(10_000)
    val tool = echoTool(kind = ToolKind.WRITE) { input, _ -> EchoOutput(bigOutput + input.text) }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val store = InMemorySessionStore()
    val sessionId = SessionId("committed-oversized")
    val session =
      Session(
        sessionId,
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build { add(tool) },
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = store,
          budgets = es.wiyarmir.pizco.budget.Budgets(maxToolResultBytes = 100),
        ),
      )

    assertIs<RunResult.Completed>(session.send("hi"))
    val record =
      session.snapshots.value!!.state.transcript.filterIsInstance<Message.ToolResult>().single {
        it.actionId.value == "w1"
      }
    assertIs<ToolOutcome.Failure>(record.outcome).also {
      assertEquals(ErrorCodes.RESULT_TOO_LARGE, it.code)
    }
    val actionRecord =
      session.snapshots.value!!.state.completedActions.single { it.actionId.value == "w1" }
    assertEquals(true, actionRecord.committed)

    val secondAdapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w2"),
          ScriptedModelAdapter.text("done again"),
        )
      )
    val secondSession =
      Session(
        sessionId,
        SessionConfig(
          adapter = secondAdapter,
          tools = ToolRegistry.build { add(tool) },
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = store,
          budgets = es.wiyarmir.pizco.budget.Budgets(maxToolResultBytes = 100),
        ),
      )
    val secondResult = secondSession.send("again")
    assertIs<RunResult.Completed>(secondResult)
    assertEquals(1, tool.invocationCount, "a committed oversized-result record must be reused")
  }

  // ---- F3: a decision must carry the id of the action it targets ---------------------------

  @Test
  fun duplicateApprovalDoesNotApproveNextAction() = runTest {
    val tool = echoTool()
    val policy =
      object : ExecutionPolicy {
        override suspend fun decide(
          action: ValidatedAction,
          context: PolicyContext,
        ): PolicyDecision = PolicyDecision.RequireConfirmation("confirm?")
      }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("a"), id = "action-a"),
          ScriptedModelAdapter.call("echo", echoArgs("b"), id = "action-b"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val session = Session(SessionId("f3"), config(adapter, tool).copy(policy = policy))

    val firstPending = assertIs<RunResult.AwaitingConfirmation>(session.send("hi"))
    assertEquals("action-a", firstPending.pending.actionId.value)

    val secondPending =
      assertIs<RunResult.AwaitingConfirmation>(
        session.resume(ConfirmationDecision.Approve(firstPending.pending.actionKey))
      )
    assertEquals("action-b", secondPending.pending.actionId.value)
    assertEquals(1, tool.invocationCount, "only action A must have executed so far")

    // A stale/duplicate approval of the already-executed action A must not approve the now-pending
    // action B.
    val duplicate =
      assertIs<RunResult.Failed>(
        session.resume(ConfirmationDecision.Approve(firstPending.pending.actionKey))
      )
    assertEquals(FailureCodes.INVALID_RESUME, duplicate.failure.code)
    assertEquals(1, tool.invocationCount, "B must not execute from a decision targeting A")
    val stillPending = session.snapshots.value!!.state.activeRun!!.pendingConfirmation
    assertEquals("action-b", stillPending!!.actionId.value, "B must still be pending")

    val result = session.resume(ConfirmationDecision.Approve(secondPending.pending.actionKey))
    assertIs<RunResult.Completed>(result)
    assertEquals(2, tool.invocationCount)
  }

  // ---- Task 4 (F4/F5, R-32/R-35): wall deadline enforced during suspension; boundary rechecks --

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun deadlineInterruptsCooperativelySuspendingAdapter() = runTest {
    // testScheduler.timeSource (rather than a real wall clock, or a frozen TestTimeSource that
    // never reflects the virtual time runTest actually advances) makes the budgeted 10ms
    // deterministic and keeps the tracked elapsed usage consistent with the coroutine deadline
    // that actually fires it - both are driven by the same virtual clock.
    val adapter = ScriptedModelAdapter(listOf(ScriptedStep.Hang))
    val session =
      Session(
        SessionId("deadline-hang"),
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build {},
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = InMemorySessionStore(),
          budgets = Budgets(wallDeadline = 10.milliseconds),
          timeSource = testScheduler.timeSource,
        ),
      )

    // No outer withTimeout wraps this call: the runtime's own deadline enforcement must interrupt
    // the cooperatively-suspending (never-completing) adapter on its own, driven by runTest's
    // virtual clock.
    val result = session.send("hi")

    val exhausted = assertIs<RunResult.Exhausted>(result)
    assertEquals(BudgetLimit.WALL_DEADLINE, exhausted.limit)
    assertNull(session.snapshots.value!!.state.activeRun)
    assertEquals(1, adapter.requests.size, "the deadline must not let the adapter be re-entered")
    assertNotNull(
      adapter.requests.single().limits.deadline,
      "the request must carry the wall deadline as its own generation limit",
    )

    // The run lock was released: a subsequent call is not rejected as Busy.
    assertTrue(session.send("again") !is RunResult.Busy)
  }

  @OptIn(ExperimentalTime::class)
  @Test
  fun exhaustedDeadlinePreventsToolOnResume() = runTest {
    // Frozen deliberately (not testScheduler.timeSource): the policy below jumps the clock by a
    // specific 61s during decide() to simulate real wall-clock time passing while the host was
    // deciding on resume, independent of how much virtual coroutine time this test itself takes.
    val timeSource = TestTimeSource()
    var decideCalls = 0
    val policy =
      object : ExecutionPolicy {
        override suspend fun decide(
          action: ValidatedAction,
          context: PolicyContext,
        ): PolicyDecision {
          decideCalls++
          return if (decideCalls == 1) {
            PolicyDecision.RequireConfirmation("confirm?")
          } else {
            // Simulates wall-clock time passing while the host was deciding on resume: the
            // budget must be rechecked at the dispatch boundary, not trusted from validation time.
            timeSource += 61.seconds
            PolicyDecision.Allow
          }
        }
      }
    val tool = echoTool()
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val session =
      Session(
        SessionId("resume-deadline"),
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build { add(tool) },
          instructions = "be nice",
          policy = policy,
          store = InMemorySessionStore(),
          timeSource = timeSource,
        ),
      )

    val pending = assertIs<RunResult.AwaitingConfirmation>(session.send("hi"))
    val result = session.resume(ConfirmationDecision.Approve(pending.pending.actionKey))

    val exhausted = assertIs<RunResult.Exhausted>(result)
    assertEquals(BudgetLimit.WALL_DEADLINE, exhausted.limit)
    assertEquals(
      0,
      tool.invocationCount,
      "the tool must never dispatch once the deadline has passed",
    )
  }

  @Test
  fun resumeUsesThePersistedRunBudgetsNotTheConfig() = runTest {
    var decideCalls = 0
    val tool = echoTool()
    val policy =
      object : ExecutionPolicy {
        override suspend fun decide(
          action: ValidatedAction,
          context: PolicyContext,
        ): PolicyDecision {
          decideCalls++
          // Only the first action needs a pause to resume from; the second must reach the
          // dispatch-boundary budget recheck instead of pausing again.
          return if (decideCalls == 1) PolicyDecision.RequireConfirmation("confirm?")
          else PolicyDecision.Allow
        }
      }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"),
          ScriptedModelAdapter.call("echo", echoArgs("y"), id = "a2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val store = InMemorySessionStore()
    val sessionId = SessionId("resume-persisted-budgets")
    val session =
      Session(
        sessionId,
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build { add(tool) },
          instructions = "be nice",
          policy = policy,
          store = store,
          budgets = Budgets(maxToolCalls = 1),
        ),
      )

    val pending = assertIs<RunResult.AwaitingConfirmation>(session.send("hi"))

    // A fresh Session over the same store, constructed with a much larger config budget: resume
    // must use the persisted run's budgets (maxToolCalls = 1), not this session's config.
    val resumedSession =
      Session(
        sessionId,
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build { add(tool) },
          instructions = "be nice",
          policy = policy,
          store = store,
          budgets = Budgets(maxToolCalls = 100),
        ),
      )

    val result = resumedSession.resume(ConfirmationDecision.Approve(pending.pending.actionKey))

    val exhausted = assertIs<RunResult.Exhausted>(result)
    assertEquals(BudgetLimit.TOOL_CALLS, exhausted.limit)
    assertEquals(1, tool.invocationCount, "the approved action must have executed once")
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun deadlineDuringWriteToolLeavesRecoveryRequired() = runTest {
    // See deadlineInterruptsCooperativelySuspendingAdapter: testScheduler.timeSource removes the
    // real-wall-clock dependency from the budgeted 10ms and keeps the tracked usage consistent
    // with the coroutine deadline that fires it.
    val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> awaitCancellation() }
    val adapter =
      ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1")))
    val session =
      Session(
        SessionId("write-deadline"),
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build { add(tool) },
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = InMemorySessionStore(),
          budgets = Budgets(wallDeadline = 10.milliseconds),
          timeSource = testScheduler.timeSource,
        ),
      )

    // The barrier (RECOVERY_REQUIRED) beats exhaustion: a WRITE whose commit status is unknown
    // when the deadline fires must never be reported as a bare Exhausted.
    val result = session.send("hi")

    val recovery = assertIs<RunResult.RecoveryRequired>(result)
    val status = assertIs<ActionStatus.Uncertain>(recovery.action.status)
    // With a live (testScheduler-driven) clock, remaining wall is already zero by the time this
    // branch runs, so its checkpoint is written by persistCheckpoint under cleanupDeadline (not
    // the ordinary remainingWall()-bounded persistAction, which would never even start the CAS -
    // see persistRaw) - this is the exact G4/R-44 scenario, and the branch's own specific message
    // now survives to the durable checkpoint instead of persistFinalOrFail's generic fallback.
    assertEquals("deadline exceeded during execution", status.message)
    val run = session.snapshots.value!!.state.activeRun!!
    assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
    assertEquals(recovery.action.key, run.recoveryActionKey)
    assertTrue(
      recovery.usage.elapsedMillis >= 10,
      "the reported usage must reflect live elapsed time",
    )
    assertTrue(
      run.usage.elapsedMillis >= 10,
      "the persisted checkpoint usage must not lag behind it",
    )
  }

  // ---- G4/R-44: the recovery checkpoint persists the live tracker usage, not the last-persisted
  // (pre-execution) RunState.usage - otherwise a later recover() would restore spent budget ------

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun writeTimeoutPersistsElapsedBudgetForRecovery() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> awaitCancellation() }
    val adapter =
      ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1")))
    val store = InMemorySessionStore()
    val sessionId = SessionId("write-timeout-checkpoint-usage")
    val config =
      SessionConfig(
        adapter = adapter,
        tools = ToolRegistry.build { add(tool) },
        instructions = "be nice",
        policy = AllowAllPolicy,
        store = store,
        budgets = Budgets(wallDeadline = 10.milliseconds),
        timeSource = testScheduler.timeSource,
      )
    val session = Session(sessionId, config)

    val result = session.send("hi")

    val recovery = assertIs<RunResult.RecoveryRequired>(result)
    assertTrue(recovery.usage.elapsedMillis >= 10)
    val persistedRun = either { store.load(sessionId) }.getOrNull()!!.value.activeRun!!
    assertTrue(
      persistedRun.usage.elapsedMillis >= 10,
      "the persisted checkpoint must not understate the live elapsed time",
    )
    assertEquals(1, tool.invocationCount)

    // Recover on a fresh Session over the same store, same (already-exhausted) budget: the spent
    // time must not be restored - the very next model turn is exhausted, with no further model
    // request and no further tool invocation.
    val output = buildJsonObject { put("echoed", "w") }
    val freshAdapter = ScriptedModelAdapter(emptyList())
    val freshSession = Session(sessionId, config.copy(adapter = freshAdapter))
    val recovered = freshSession.recover(recovery.action.key, RecoveryResolution.Succeeded(output))

    val exhausted = assertIs<RunResult.Exhausted>(recovered)
    assertEquals(BudgetLimit.WALL_DEADLINE, exhausted.limit)
    assertEquals(1, tool.invocationCount, "the spent time must not be restored, letting it re-run")
    assertTrue(
      freshAdapter.requests.isEmpty(),
      "no model request once the budget is spent - the deadline must fire before generation",
    )

    // R-46: the verified success must not be lost just because the budget that triggered the
    // recovery barrier is (by construction) already exhausted by the time recover() resolves it -
    // completeRecovery must persist the resolution through the cleanupDeadline-bounded checkpoint
    // path, independent of remainingWall().
    val archived =
      either { store.load(sessionId) }
        .getOrNull()!!
        .value
        .completedActions
        .single { it.actionId.value == "w1" }
    val status = assertIs<ActionStatus.Completed>(archived.status)
    assertEquals(ToolOutcome.Success(output), status.outcome)
    assertTrue(archived.committed)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun writeTimeoutDidNotHappenResolutionIsPersistedDespiteExhaustedBudget() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> awaitCancellation() }
    val adapter =
      ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1")))
    val store = InMemorySessionStore()
    val sessionId = SessionId("write-timeout-did-not-happen")
    val config =
      SessionConfig(
        adapter = adapter,
        tools = ToolRegistry.build { add(tool) },
        instructions = "be nice",
        policy = AllowAllPolicy,
        store = store,
        budgets = Budgets(wallDeadline = 10.milliseconds),
        timeSource = testScheduler.timeSource,
      )
    val session = Session(sessionId, config)

    val result = session.send("hi")
    val recovery = assertIs<RunResult.RecoveryRequired>(result)

    // Recover with an exhausted budget (same session/store, same spent budget): the DidNotHappen
    // resolution must still be persisted (not committed, so the operation is retryable), even
    // though it does not restore any spent time.
    val freshAdapter = ScriptedModelAdapter(emptyList())
    val freshSession = Session(sessionId, config.copy(adapter = freshAdapter))
    val recovered =
      freshSession.recover(recovery.action.key, RecoveryResolution.DidNotHappen("verified"))

    val exhausted = assertIs<RunResult.Exhausted>(recovered)
    assertEquals(BudgetLimit.WALL_DEADLINE, exhausted.limit)

    val archived =
      either { store.load(sessionId) }
        .getOrNull()!!
        .value
        .completedActions
        .single { it.actionId.value == "w1" }
    val status = assertIs<ActionStatus.Completed>(archived.status)
    val outcome = assertIs<ToolOutcome.Failure>(status.outcome)
    assertEquals(ErrorCodes.TOOL_ERROR, outcome.code)
    assertFalse(archived.committed, "DidNotHappen must not commit - the operation is retryable")

    // A fresh run (fresh budget) requesting the same operation must actually execute it again -
    // proving the operation is retryable, not blocked by the archived (uncommitted) record.
    val retryAdapter =
      ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w2")))
    val retryTool = echoTool(kind = ToolKind.WRITE) { i, _ -> EchoOutput(i.text) }
    val retrySession =
      Session(
        sessionId,
        config.copy(
          adapter = retryAdapter,
          tools = ToolRegistry.build { add(retryTool) },
          budgets = Budgets(),
        ),
      )

    retrySession.send("hi again")

    assertEquals(1, retryTool.invocationCount, "the retried WRITE must actually execute")
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun recoverWhoseCheckpointCasHangsLeavesTheBarrierIntact() = runTest {
    // completeRecovery's own cleanupDeadline-bounded checkpoint CAS can itself time out (a hung
    // store): the barrier must stay intact - recover() returns RecoveryRequired again rather than
    // falling through to a later Exhausted turn that would (via persistFinalOrFail's
    // already-paused handling) archive the still-Uncertain record.
    val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> awaitCancellation() }
    val adapter =
      ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1")))
    val delegate = InMemorySessionStore()
    var hangNextWrite = false
    val store =
      object : SessionStore {
        context(_: Raise<StoreFailure>)
        override suspend fun load(id: SessionId) = delegate.load(id)

        context(_: Raise<StoreFailure>)
        override suspend fun compareAndSet(
          id: SessionId,
          expectedRevision: Long?,
          state: SessionState,
        ): Long {
          if (hangNextWrite) awaitCancellation()
          return delegate.compareAndSet(id, expectedRevision, state)
        }
      }
    val sessionId = SessionId("recover-checkpoint-cas-hangs")
    val config =
      SessionConfig(
        adapter = adapter,
        tools = ToolRegistry.build { add(tool) },
        instructions = "be nice",
        policy = AllowAllPolicy,
        store = store,
        budgets = Budgets(wallDeadline = 10.milliseconds, cleanupDeadline = 20.milliseconds),
        timeSource = testScheduler.timeSource,
      )
    val session = Session(sessionId, config)

    val recovery = assertIs<RunResult.RecoveryRequired>(session.send("hi"))

    val output = buildJsonObject { put("echoed", "w") }
    val freshAdapter = ScriptedModelAdapter(emptyList())
    val freshSession = Session(sessionId, config.copy(adapter = freshAdapter))
    hangNextWrite = true

    val recovered = freshSession.recover(recovery.action.key, RecoveryResolution.Succeeded(output))

    val stillRequired = assertIs<RunResult.RecoveryRequired>(recovered)
    assertEquals(recovery.action.key, stillRequired.action.key)
    assertIs<ActionStatus.Uncertain>(stillRequired.action.status)

    val persistedRun = either { delegate.load(sessionId) }.getOrNull()!!.value.activeRun!!
    assertEquals(RunPhase.RECOVERY_REQUIRED, persistedRun.phase)
    assertEquals(recovery.action.key, persistedRun.recoveryActionKey)
  }

  // ---- R-46 (resume side): a confirmation Reject/expiry/Deny must persist even with the wall
  // budget already exhausted, exactly like a recovery resolution. The PolicyDecision.Deny branch
  // on Approve's resume-time recheck goes through the same rejectResumeAction as ConfirmationDeci-
  // sion.Reject, so one test covers both routes.

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun rejectOnResumeIsPersistedDespiteExhaustedBudget() = runTest {
    val policy =
      object : ExecutionPolicy {
        override suspend fun decide(
          action: ValidatedAction,
          context: PolicyContext,
        ): PolicyDecision = PolicyDecision.RequireConfirmation("confirm?")
      }
    val tool = echoTool()
    val adapter =
      ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1")))
    val store = InMemorySessionStore()
    val sessionId = SessionId("reject-on-resume-exhausted-budget")
    val config =
      SessionConfig(
        adapter = adapter,
        tools = ToolRegistry.build { add(tool) },
        instructions = "be nice",
        policy = policy,
        store = store,
        budgets = Budgets(wallDeadline = 10.milliseconds),
        timeSource = testScheduler.timeSource,
      )
    val session = Session(sessionId, config)

    val pending = assertIs<RunResult.AwaitingConfirmation>(session.send("hi"))

    // BudgetTracker deliberately excludes pause duration from wall budget (a per-run tracker is
    // rebuilt from the persisted run.usage on every resume()/recover(), never from wall-clock time
    // that passed while paused - see ADR 0004's "Deadline semantics"), so advancing this test's
    // virtual clock between send() and resume() would not reproduce "remaining wall already zero
    // at resume-entry" the way it does for writeTimeoutPersistsElapsedBudgetForRecovery (there,
    // the *same* send() call's own tracker lives through the deadline firing). Patching the
    // persisted usage directly is the faithful way to set up that precondition here: it is
    // exactly the state a run reaching this pause after several budget-consuming turns would have
    // left behind.
    val loaded = either { store.load(sessionId) }.getOrNull()!!
    val exhaustedState =
      loaded.value.copy(
        activeRun =
          loaded.value.activeRun!!.copy(
            usage = loaded.value.activeRun!!.usage.copy(elapsedMillis = 20)
          )
      )
    either { store.compareAndSet(sessionId, loaded.revision, exhaustedState) }.getOrNull()!!

    val freshAdapter = ScriptedModelAdapter(emptyList())
    val freshSession = Session(sessionId, config.copy(adapter = freshAdapter))
    val result =
      freshSession.resume(ConfirmationDecision.Reject(pending.pending.actionKey, "no thanks"))

    val exhausted = assertIs<RunResult.Exhausted>(result)
    assertEquals(BudgetLimit.WALL_DEADLINE, exhausted.limit)
    assertEquals(0, tool.invocationCount, "a rejected action must never dispatch")

    val archived = either { store.load(sessionId) }.getOrNull()!!.value
    val record = archived.completedActions.single { it.actionId.value == "a1" }
    val status = assertIs<ActionStatus.Rejected>(record.status)
    assertEquals(ErrorCodes.DENIED_BY_USER, status.code)
    assertEquals("no thanks", status.message)
    val toolResult =
      archived.transcript.filterIsInstance<Message.ToolResult>().single {
        it.actionId.value == "a1"
      }
    assertIs<ToolOutcome.Failure>(toolResult.outcome)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun rejectOnResumeWhoseCheckpointCasHangsLeavesThePauseIntact() = runTest {
    // Mirrors recoverWhoseCheckpointCasHangsLeavesTheBarrierIntact: rejectResumeAction's own
    // cleanupDeadline-bounded checkpoint CAS can itself time out (a hung store); the pause must
    // stay intact - resume() returns AwaitingConfirmation again rather than falling through to a
    // later Exhausted that would (via persistFinalOrFail's terminal archival) fabricate a Rejected
    // record from a pause the host never actually got to durably reject.
    val policy =
      object : ExecutionPolicy {
        override suspend fun decide(
          action: ValidatedAction,
          context: PolicyContext,
        ): PolicyDecision = PolicyDecision.RequireConfirmation("confirm?")
      }
    val tool = echoTool()
    val adapter =
      ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1")))
    val delegate = InMemorySessionStore()
    var hangNextWrite = false
    val store =
      object : SessionStore {
        context(_: Raise<StoreFailure>)
        override suspend fun load(id: SessionId) = delegate.load(id)

        context(_: Raise<StoreFailure>)
        override suspend fun compareAndSet(
          id: SessionId,
          expectedRevision: Long?,
          state: SessionState,
        ): Long {
          if (hangNextWrite) awaitCancellation()
          return delegate.compareAndSet(id, expectedRevision, state)
        }
      }
    val sessionId = SessionId("reject-checkpoint-cas-hangs")
    val config =
      SessionConfig(
        adapter = adapter,
        tools = ToolRegistry.build { add(tool) },
        instructions = "be nice",
        policy = policy,
        store = store,
        budgets = Budgets(wallDeadline = 10.milliseconds, cleanupDeadline = 20.milliseconds),
        timeSource = testScheduler.timeSource,
      )
    val session = Session(sessionId, config)

    val pending = assertIs<RunResult.AwaitingConfirmation>(session.send("hi"))

    val freshAdapter = ScriptedModelAdapter(emptyList())
    val freshSession = Session(sessionId, config.copy(adapter = freshAdapter))
    hangNextWrite = true

    val result =
      freshSession.resume(ConfirmationDecision.Reject(pending.pending.actionKey, "no thanks"))

    val stillAwaiting = assertIs<RunResult.AwaitingConfirmation>(result)
    assertEquals(pending.pending.actionKey, stillAwaiting.pending.actionKey)

    val persistedRun = either { delegate.load(sessionId) }.getOrNull()!!.value.activeRun!!
    assertEquals(RunPhase.AWAITING_CONFIRMATION, persistedRun.phase)
    assertEquals(0, tool.invocationCount)
  }

  // ---- R-46 (Approve side): a run in AWAITING_CONFIRMATION reaching a terminal archival (e.g.
  // Approve's resume-time recheck hitting Exhausted before the action ever dispatches) must not
  // archive the record still AwaitingConfirmation with no paired ToolResult - persistFinalOrFail
  // must convert it to Rejected(INTERRUPTED) with a paired transcript result first (R-41).

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun approveWithExhaustedBudgetRecordsInterruptedRejectionAndPairsTranscript() = runTest {
    val policy =
      object : ExecutionPolicy {
        override suspend fun decide(
          action: ValidatedAction,
          context: PolicyContext,
        ): PolicyDecision = PolicyDecision.RequireConfirmation("confirm?")
      }
    val tool = echoTool()
    val adapter =
      ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1")))
    val store = InMemorySessionStore()
    val sessionId = SessionId("approve-exhausted-budget")
    val config =
      SessionConfig(
        adapter = adapter,
        tools = ToolRegistry.build { add(tool) },
        instructions = "be nice",
        policy = policy,
        store = store,
        budgets = Budgets(wallDeadline = 10.milliseconds),
        timeSource = testScheduler.timeSource,
      )
    val session = Session(sessionId, config)

    val pending = assertIs<RunResult.AwaitingConfirmation>(session.send("hi"))

    // See rejectOnResumeIsPersistedDespiteExhaustedBudget for why the persisted usage is patched
    // directly rather than advancing the virtual clock between calls.
    val loaded = either { store.load(sessionId) }.getOrNull()!!
    val exhaustedState =
      loaded.value.copy(
        activeRun =
          loaded.value.activeRun!!.copy(
            usage = loaded.value.activeRun!!.usage.copy(elapsedMillis = 20)
          )
      )
    either { store.compareAndSet(sessionId, loaded.revision, exhaustedState) }.getOrNull()!!

    val freshAdapter = ScriptedModelAdapter(emptyList())
    val freshSession = Session(sessionId, config.copy(adapter = freshAdapter))
    val result = freshSession.resume(ConfirmationDecision.Approve(pending.pending.actionKey))

    val exhausted = assertIs<RunResult.Exhausted>(result)
    assertEquals(BudgetLimit.WALL_DEADLINE, exhausted.limit)
    assertEquals(0, tool.invocationCount, "the approved action must never dispatch")

    val archived = either { store.load(sessionId) }.getOrNull()!!.value
    val record = archived.completedActions.single { it.actionId.value == "a1" }
    val status = assertIs<ActionStatus.Rejected>(record.status)
    assertEquals(ErrorCodes.INTERRUPTED, status.code)
    val toolResults =
      archived.transcript.filterIsInstance<Message.ToolResult>().filter {
        it.actionId.value == "a1"
      }
    assertEquals(1, toolResults.size, "exactly one paired ToolResult for the action")
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun cancellationCheckpointPersistsLiveUsage() = runTest {
    withTimeout(30.seconds) {
      // The tool itself takes 25ms (virtual) and then returns successfully - the cancellation
      // below lands *after* the tool call returns, at the CAS that would persist its Completed
      // record (the F1 shape, mirrored from cancellationAfterWriteToolReturnsDoesNotRewrite-
      // TheCompletedRecord), so it is caught by send()'s own CancellationException handler
      // (stopOnCancellation), not executeAction's own tool-call try/catch - with the run still
      // EXECUTING (a Started record, not yet Completed) at the moment normaliseInterrupted runs.
      val tool =
        echoTool(kind = ToolKind.WRITE) { input, _ ->
          delay(25.milliseconds)
          EchoOutput(input.text)
        }
      val adapter =
        ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1")))
      val sessionId = SessionId("cancellation-checkpoint-usage")
      val delegate = InMemorySessionStore()
      val store = BarrierStore(delegate)
      val barrier = store.beforePersist { state ->
        (state.activeRun?.actions ?: emptyList()).any {
          it.actionId.value == "w1" && it.status is ActionStatus.Completed
        }
      }
      val session =
        Session(
          sessionId,
          SessionConfig(
            adapter = adapter,
            tools = ToolRegistry.build { add(tool) },
            instructions = "be nice",
            policy = AllowAllPolicy,
            store = store,
            timeSource = testScheduler.timeSource,
          ),
        )

      val job = launch { session.send("hi") }
      barrier.arrived.await()
      job.cancel()
      barrier.release()
      job.join()

      assertTrue(job.isCancelled)
      val persisted = either { delegate.load(sessionId) }.getOrNull()!!.value
      val run = persisted.activeRun!!
      assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
      val w1 = run.actions.single { it.actionId.value == "w1" }
      assertIs<ActionStatus.Uncertain>(w1.status)
      assertEquals(w1.key, run.recoveryActionKey)
      // The checkpoint's persisted usage must reflect the tool's own 25ms, not the Started-time
      // usage that was last persisted before the tool ran.
      assertTrue(run.usage.elapsedMillis >= 25)
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun hostFailureCheckpointPersistsLiveUsage() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE)
    val adapter =
      ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1")))
    val sessionId = SessionId("host-failure-checkpoint-usage")
    val store = InMemorySessionStore()
    // Delays 25ms (virtual) right after the WRITE's Started record is persisted (phase EXECUTING,
    // usage captured at that point) but before throwing - discriminating this from a pre-fix
    // checkpoint, which would carry that earlier, lower Started-time usage instead of the live
    // usage at the moment hostFailure()'s own normaliseInterrupted call actually runs.
    val throwingSink = EventSink { event ->
      if (event is RunEvent.ActionStarted) {
        delay(25.milliseconds)
        throw IllegalStateException("sink boom")
      }
    }
    val session =
      Session(
        sessionId,
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build { add(tool) },
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = store,
          timeSource = testScheduler.timeSource,
        ),
      )

    val result = session.send("hi", throwingSink)

    val failed = assertIs<RunResult.Failed>(result)
    assertEquals(FailureCodes.HOST_ERROR, failed.failure.code)
    // hostFailure() always returns a terminal Failed, even when it left the run checkpointed
    // rather than archived - so the live state (not the returned result) is what shows the
    // checkpoint.
    val run = session.snapshots.value!!.state.activeRun!!
    assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
    val w1 = run.actions.single { it.actionId.value == "w1" }
    assertIs<ActionStatus.Uncertain>(w1.status)
    assertEquals(w1.key, run.recoveryActionKey)
    // The checkpoint's persisted usage must reflect the 25ms delay inside the sink, not the
    // Started-time usage that was last persisted before the sink ran.
    assertTrue(run.usage.elapsedMillis >= 25)
    assertEquals(failed.usage, run.usage)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun cleanupPersistIsBounded() = runTest {
    val delegate = InMemorySessionStore()
    var hangNextWrite = false
    val store =
      object : SessionStore {
        context(_: Raise<StoreFailure>)
        override suspend fun load(id: SessionId) = delegate.load(id)

        context(_: Raise<StoreFailure>)
        override suspend fun compareAndSet(
          id: SessionId,
          expectedRevision: Long?,
          state: SessionState,
        ): Long {
          if (hangNextWrite) awaitCancellation()
          return delegate.compareAndSet(id, expectedRevision, state)
        }
      }
    val adapter = ScriptedModelAdapter(listOf(ScriptedStep.Hang))
    val session =
      Session(
        SessionId("cleanup-bounded"),
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build {},
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = store,
          budgets = Budgets(cleanupDeadline = 50.milliseconds),
        ),
      )

    val job = launch { session.send("hi") }
    // Let the run reach the (indefinitely) suspending adapter before the store starts hanging on
    // its next write - that next write is exactly the cancellation-path cleanup CAS.
    runCurrent()
    hangNextWrite = true

    // If persistBestEffort were not itself bounded by cleanupDeadline, this would hang forever
    // (the store's cancellation-path CAS never returns and NonCancellable would otherwise block
    // cancellation from ever completing).
    job.cancelAndJoin()

    assertTrue(job.isCancelled)
  }

  // ---- Session.reconcile guard rows ---------------------------------------------------------

  @Test
  fun reconcileOnAnActionInsideAPausedActiveRunIsNotUnresolved() = runTest {
    val policy =
      object : ExecutionPolicy {
        override suspend fun decide(
          action: ValidatedAction,
          context: PolicyContext,
        ): PolicyDecision = PolicyDecision.RequireConfirmation("confirm?")
      }
    val tool = echoTool()
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val session =
      Session(SessionId("reconcile-active-run"), config(adapter, tool).copy(policy = policy))

    val awaiting = assertIs<RunResult.AwaitingConfirmation>(session.send("hi"))

    val result =
      session.reconcile(
        awaiting.pending.actionKey,
        RecoveryResolution.DidNotHappen("verified: nothing"),
      )

    val failure = assertIs<arrow.core.Either.Left<ReconcileFailure>>(result)
    assertIs<ReconcileFailure.NotUnresolved>(failure.value)
  }

  @Test
  fun reconcileOnACompletedReadRecordIsNotUnresolved() = runTest {
    val tool = echoTool(kind = ToolKind.READ)
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val session = Session(SessionId("reconcile-read"), config(adapter, tool))

    assertIs<RunResult.Completed>(session.send("hi"))
    val recordKey =
      session.snapshots.value!!.state.completedActions.single { it.actionId.value == "a1" }.key

    val result = session.reconcile(recordKey, RecoveryResolution.DidNotHappen("verified: nothing"))

    val failure = assertIs<arrow.core.Either.Left<ReconcileFailure>>(result)
    assertIs<ReconcileFailure.NotUnresolved>(failure.value)
  }

  private class HangingLoadStore : SessionStore {
    context(_: Raise<StoreFailure>)
    override suspend fun load(id: SessionId): Versioned<SessionState>? = awaitCancellation()

    context(_: Raise<StoreFailure>)
    override suspend fun compareAndSet(
      id: SessionId,
      expectedRevision: Long?,
      state: SessionState,
    ): Long = awaitCancellation()
  }

  @Test
  fun reconcileOnAStoreHangingOnLoadFailsWithinWallDeadlineAndReleasesTheLock() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE)
    val session =
      Session(
        SessionId("reconcile-hanging-load"),
        SessionConfig(
          adapter = ScriptedModelAdapter(emptyList()),
          tools = ToolRegistry.build { add(tool) },
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = HangingLoadStore(),
          budgets = Budgets(wallDeadline = 10.milliseconds),
        ),
      )

    val result = session.reconcile(ActionKey("w1"), RecoveryResolution.DidNotHappen("verified"))

    val failure = assertIs<arrow.core.Either.Left<ReconcileFailure>>(result)
    val store = assertIs<ReconcileFailure.Store>(failure.value)
    assertIs<StoreFailure.Io>(store.failure)

    // The lock was released despite the hanging load: a subsequent call on the same session is
    // not rejected Busy (it still fails on the same hanging store, but not with Busy).
    assertTrue(session.send("hi") !is RunResult.Busy)
  }

  // ---- Task 6: remaining Layer-1 rows (testing-strategy.md, R-40/R-41) ---------------------

  /**
   * Delegates every CAS for real (the write durably commits), then - on the first CAS whose new
   * state carries [targetActionId]'s record as [ActionStatus.Completed] - simulates the
   * acknowledgement of that already-committed write never reaching the caller: either a typed
   * [StoreFailure.Io] (raised) or [throwInstead] a plain thrown exception.
   */
  private class AckLossAfterCommitStore(
    private val delegate: SessionStore,
    private val targetActionId: String,
    private val throwInstead: Boolean,
  ) : SessionStore {
    private var triggered = false

    context(_: Raise<StoreFailure>)
    override suspend fun load(id: SessionId) = delegate.load(id)

    context(_: Raise<StoreFailure>)
    override suspend fun compareAndSet(
      id: SessionId,
      expectedRevision: Long?,
      state: SessionState,
    ): Long {
      val revision = delegate.compareAndSet(id, expectedRevision, state)
      val record =
        (state.activeRun?.actions ?: emptyList()).firstOrNull {
          it.actionId.value == targetActionId
        }
      if (!triggered && record?.status is ActionStatus.Completed) {
        triggered = true
        if (throwInstead) throw RuntimeException("simulated lost acknowledgement")
        raise(StoreFailure.Io("simulated lost acknowledgement"))
      }
      return revision
    }
  }

  private suspend fun loseAcknowledgementAfterCommit(
    delegate: InMemorySessionStore,
    ackLossStore: SessionStore,
    throwInstead: Boolean,
  ) {
    val tool = echoTool(kind = ToolKind.WRITE)
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sessionId = SessionId("lost-ack-${if (throwInstead) "thrown" else "typed"}")
    val session = Session(sessionId, config(adapter, tool, ackLossStore))

    // The engine believes this send failed (it never saw an acknowledged persist for the
    // Completed record) - but the delegate actually committed it durably underneath.
    val firstResult = session.send("hi")
    val failed = assertIs<RunResult.Failed>(firstResult)
    assertEquals(
      if (throwInstead) FailureCodes.HOST_ERROR else FailureCodes.STORE_ERROR,
      failed.failure.code,
    )
    assertEquals(1, tool.invocationCount)

    // Reopening on the delegate (the durable store, bypassing the ack-losing wrapper) must
    // discover the already-committed result rather than repeating the write.
    val secondAdapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w2"),
          ScriptedModelAdapter.text("done again"),
        )
      )
    val reopened = Session(sessionId, config(secondAdapter, tool, delegate))
    val secondResult = reopened.send("again")
    assertIs<RunResult.Completed>(secondResult)
    assertEquals(1, tool.invocationCount, "the durably committed write must not run a second time")
  }

  @Test
  fun loseAcknowledgementAfterCommitThenReopenDiscoversDurableResult() = runTest {
    withTimeout(30.seconds) {
      // Uses BarrierStore.afterPersist to make "drop the ack after the delegate committed"
      // explicit and test-controlled: the barrier only fires - and is only released - once the
      // underlying delegate has durably committed w1's Completed record, so the ack-dropping
      // wrapper's own check (below the barrier's `release()`) always runs strictly after that
      // real commit, not merely "usually, because the code happens to be sequential".
      val delegate = InMemorySessionStore()
      val barrierStore = BarrierStore(delegate)
      val committed = barrierStore.afterPersist { state ->
        (state.activeRun?.actions ?: emptyList()).any {
          it.actionId.value == "w1" && it.status is ActionStatus.Completed
        }
      }
      val ackLossStore = AckLossAfterCommitStore(barrierStore, "w1", throwInstead = false)

      val job = async {
        loseAcknowledgementAfterCommit(delegate, ackLossStore, throwInstead = false)
      }
      committed.arrived.await()
      committed.release()
      job.await()
    }
  }

  @Test
  fun loseAcknowledgementAfterCommitViaThrownExceptionThenReopenDiscoversDurableResult() = runTest {
    val delegate = InMemorySessionStore()
    val ackLossStore = AckLossAfterCommitStore(delegate, "w1", throwInstead = true)
    loseAcknowledgementAfterCommit(delegate, ackLossStore, throwInstead = true)
  }

  @Test
  fun cancelWhileCompletedResultIsObservedPreservesRecordedCompletion() = runTest {
    withTimeout(30.seconds) {
      val tool = echoTool(kind = ToolKind.WRITE)
      val adapter =
        ScriptedModelAdapter(
          listOf(
            ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
            ScriptedModelAdapter.text("done"),
          )
        )
      val sessionId = SessionId("cancel-observing-completion")
      val store = InMemorySessionStore()
      // Arrives (and suspends) right as the terminal RunFinished(Completed) event is being
      // delivered - reproducing a cancellation landing while that completed result is observed.
      val sink = BarrierSink()
      val barrier = sink.beforeEvent {
        it is RunEvent.RunFinished && it.result is RunResult.Completed
      }
      val session = Session(sessionId, config(adapter, tool, store))

      val job = launch { session.send("hi", sink) }
      barrier.arrived.await()
      job.cancel()
      barrier.release()
      job.join()

      assertTrue(job.isCancelled)
      val persisted = session.snapshots.value!!.state
      assertNull(persisted.activeRun)
      assertEquals(RunOutcome.COMPLETED, persisted.lastRun?.outcome)
      assertEquals(1, tool.invocationCount)

      // A later run must reuse the already-committed write rather than repeating it.
      val secondAdapter =
        ScriptedModelAdapter(
          listOf(
            ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w2"),
            ScriptedModelAdapter.text("done again"),
          )
        )
      val secondSession = Session(sessionId, config(secondAdapter, tool, store))
      val secondResult = secondSession.send("again")
      assertIs<RunResult.Completed>(secondResult)
      assertEquals(1, tool.invocationCount, "the committed write must be reused, not repeated")
    }
  }

  @Test
  fun policyOrDomainRevisionChangeDuringConfirmationIsRecheckedBeforeMutation() = runTest {
    // Models the application's domain-revision token: `decide` re-reads it on resume (the engine
    // already re-runs `decide` for a confirmed action - this policy makes that recheck meaningful
    // by comparing against the revision captured when confirmation was first requested).
    var applicationStateVersion = 1
    var confirmedAtVersion: Int? = null
    val policy =
      object : ExecutionPolicy {
        override suspend fun decide(
          action: ValidatedAction,
          context: PolicyContext,
        ): PolicyDecision =
          when {
            confirmedAtVersion == null -> {
              confirmedAtVersion = applicationStateVersion
              PolicyDecision.RequireConfirmation("confirm?")
            }
            applicationStateVersion == confirmedAtVersion -> PolicyDecision.Allow
            else -> PolicyDecision.Deny("domain revision changed since confirmation was requested")
          }
      }
    val tool = echoTool()
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val session =
      Session(SessionId("policy-revision-recheck"), config(adapter, tool).copy(policy = policy))

    val pending = assertIs<RunResult.AwaitingConfirmation>(session.send("hi"))
    // Simulates the domain state changing while the confirmation was pending.
    applicationStateVersion++

    val result = session.resume(ConfirmationDecision.Approve(pending.pending.actionKey))

    assertIs<RunResult.Completed>(result)
    assertEquals(
      0,
      tool.invocationCount,
      "the tool must never dispatch once the domain revision changed",
    )
    val rejected =
      session.snapshots.value!!
        .state
        .transcript
        .filterIsInstance<Message.ToolResult>()
        .single { it.actionId.value == "a1" }
        .outcome
    val failure = assertIs<ToolOutcome.Failure>(rejected)
    assertEquals(ErrorCodes.DENIED, failure.code)
  }

  @Test
  fun reopenAfterInterruptedToolExecutionYieldsValidModelContext() = runTest {
    withTimeout(30.seconds) {
      val tool = echoTool(kind = ToolKind.READ)
      val barrierTool = BarrierTool(tool)
      val store = InMemorySessionStore()
      val sessionId = SessionId("reopen-interrupted")
      val adapter =
        ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1")))
      val session =
        Session(
          sessionId,
          SessionConfig(
            adapter = adapter,
            tools = ToolRegistry.build { add(barrierTool) },
            instructions = "be nice",
            policy = AllowAllPolicy,
            store = store,
          ),
        )

      val job = launch { session.send("hi") }
      barrierTool.beforeExecute.arrived.await()
      job.cancel()
      barrierTool.beforeExecute.release()
      job.join()

      // Reopening must yield a request whose context has no unresolved protocol pairing errors:
      // every assistant tool call has a matching ToolResult (R-41's paired "interrupted" result).
      var checkedRequest = false
      val secondAdapter =
        ScriptedModelAdapter(
          listOf(
            ScriptedStep.Dynamic { request ->
              val calledActionIds =
                request.messages
                  .filterIsInstance<Message.Assistant>()
                  .flatMap { it.actions }
                  .map { it.id }
              val resultActionIds =
                request.messages.filterIsInstance<Message.ToolResult>().map { it.actionId }
              assertTrue(
                calledActionIds.all { it in resultActionIds },
                "every assistant tool call must have a paired ToolResult in the reopened context",
              )
              checkedRequest = true
              ScriptedModelAdapter.text("done")
            }
          )
        )
      val reopened = Session(sessionId, config(secondAdapter, tool, store))
      val result = reopened.send("again")

      assertIs<RunResult.Completed>(result)
      assertTrue(
        checkedRequest,
        "the scripted dynamic step must have run and inspected the request",
      )
    }
  }

  @Test
  fun throwingEpochClockDuringCancellationCleanupDoesNotMaskCancellation() = runTest {
    withTimeout(30.seconds) {
      val tool = echoTool(kind = ToolKind.READ)
      val barrierTool = BarrierTool(tool)
      val store = InMemorySessionStore()
      val sessionId = SessionId("throwing-epoch-clock")
      val adapter =
        ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1")))
      // Succeeds on the initial loadTracked() call (deliberately outside any guard - see
      // TurnEngine.send's own comment), then throws only from the cancellation-path cleanup
      // transform inside persistBestEffort, which must swallow it as best-effort.
      var epochClockCalls = 0
      val session =
        Session(
          sessionId,
          SessionConfig(
            adapter = adapter,
            tools = ToolRegistry.build { add(barrierTool) },
            instructions = "be nice",
            policy = AllowAllPolicy,
            store = store,
            epochClock =
              EpochClock {
                epochClockCalls++
                if (epochClockCalls == 1) 0L else throw RuntimeException("clock exploded")
              },
          ),
        )

      val job = launch { session.send("hi") }
      barrierTool.beforeExecute.arrived.await()
      job.cancel()
      barrierTool.beforeExecute.release()
      job.join()

      assertTrue(
        job.isCancelled,
        "cancellation must not be masked by a throwing epochClock during cleanup",
      )
    }
  }

  @Test
  fun twoCallersOnTheSameStoredSessionRespectOwnership() = runTest {
    withTimeout(30.seconds) {
      val delegate = InMemorySessionStore()
      val storeA = BarrierStore(delegate)
      // The very first write that establishes an active run for this session - A's own opening
      // write - is the one gated; B's later writes to the same session (via the plain delegate)
      // never touch this barrier at all, so they proceed unobstructed.
      val firstRunEstablished = storeA.beforePersist { it.activeRun != null }

      val sessionId = SessionId("shared-ownership")
      val toolA = echoTool()
      // A tool call is scripted so "zero invocations" is a meaningful assertion (not vacuous
      // because A never had one to begin with) - A must never even reach generation, since its
      // opening write is the one held at the barrier.
      val adapterA =
        ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("a"), id = "a1")))
      val sessionA = Session(sessionId, config(adapterA, toolA, storeA))

      val deferredA = async { sessionA.send("from A") }
      firstRunEstablished.arrived.await()

      // Session B completes an entire run against the same stored session while A is paused mid
      // its own first (stale-revision) write.
      val toolB = echoTool()
      val adapterB = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("b done")))
      val sessionB = Session(sessionId, config(adapterB, toolB, delegate))
      val resultB = sessionB.send("from B")
      assertIs<RunResult.Completed>(resultB)

      firstRunEstablished.release()
      val resultA = deferredA.await()

      // A's stale-revision CAS loses the race: CAS alone must not be mistaken for execution
      // exclusion. A must not have executed any tool, nor even reached generation (the adapter
      // must never have been called), before discovering the conflict.
      val failedA = assertIs<RunResult.Failed>(resultA)
      assertEquals(FailureCodes.STORE_CONFLICT, failedA.failure.code)
      assertEquals(0, toolA.invocationCount, "A must not execute any tool before the conflict")
      assertTrue(adapterA.requests.isEmpty(), "A must never reach generation before the conflict")
    }
  }

  // ---- Task 7: startRun folds a stale dangling run through normaliseInterrupted + archive ----

  /** Fails the first `compareAndSet` call only (simulating a lost normalising CAS race). */
  private class ConflictOnceStore(private val delegate: SessionStore) : SessionStore {
    private var conflicted = false

    context(_: Raise<StoreFailure>)
    override suspend fun load(id: SessionId) = delegate.load(id)

    context(_: Raise<StoreFailure>)
    override suspend fun compareAndSet(
      id: SessionId,
      expectedRevision: Long?,
      state: SessionState,
    ): Long {
      if (!conflicted) {
        conflicted = true
        raise(StoreFailure.Conflict(null))
      }
      return delegate.compareAndSet(id, expectedRevision, state)
    }
  }

  @Test
  fun staleRunSupersededByNewRunIsArchivedEvenWhenTheNormalisingCASLosesTheRace() = runTest {
    val delegate = InMemorySessionStore()
    val sessionId = SessionId("stale-run-superseded")
    val staleRunId = RunId("stale")
    val staleActionId = ActionId("stale-a1")
    val staleAction =
      ActionRecord(
        actionId = staleActionId,
        key = ActionKey("stale-key-a1"),
        toolName = "echo",
        toolVersion = 1,
        kind = ToolKind.READ,
        arguments = echoArgs("x"),
        idempotencyKey = "echo@1:${echoArgs("x")}",
        status = ActionStatus.Started,
      )
    val staleRun =
      RunState(
        runId = staleRunId,
        phase = RunPhase.EXECUTING,
        budgets = Budgets(),
        usage = BudgetUsage(turns = 1, toolCalls = 1),
        turn = 1,
        actions = listOf(staleAction),
      )
    val initialState =
      SessionState(
        sessionId = sessionId,
        modelId = "model",
        transcript =
          listOf(
            Message.Assistant(
              "calling",
              listOf(ActionRequest(staleActionId, "echo", echoArgs("x"))),
            )
          ),
        activeRun = staleRun,
      )
    either { delegate.compareAndSet(sessionId, null, initialState) }

    // loadNormalisedSessionState's own normalising CAS is the very first CAS this session ever
    // attempts - simulating it losing a race means loadTracked() returns the original,
    // un-normalised dangling run unchanged (per loadNormalisedSessionState's own documented
    // fallback): startRun must still fold it, not silently discard or replace it.
    val store = ConflictOnceStore(delegate)
    val tool = echoTool(kind = ToolKind.READ)
    lateinit var session: Session
    var checkedMidRun = false
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedStep.Dynamic {
            // The stale run must already be archived by the time the new run starts
            // generating - well before this new run itself finishes.
            val state = session.snapshots.value!!.state
            assertEquals(RunOutcome.CANCELLED, state.lastRun?.outcome)
            assertTrue(
              state.completedActions.any { it.actionId == staleActionId },
              "the stale action must already be archived before the new run starts generating",
            )
            checkedMidRun = true
            ScriptedModelAdapter.text("done")
          }
        )
      )
    session =
      Session(
        sessionId,
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build { add(tool) },
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = store,
        ),
      )

    val result = session.send("new message")

    assertIs<RunResult.Completed>(result)
    assertTrue(checkedMidRun, "the dynamic step must have run and inspected mid-run state")
    val finalState = session.snapshots.value!!.state
    val pairedRecord = finalState.completedActions.firstOrNull { it.actionId == staleActionId }
    assertNotNull(pairedRecord, "the stale action must be archived into completedActions")
    assertIs<ActionStatus.Rejected>(pairedRecord.status)
    val pairedResult =
      finalState.transcript.filterIsInstance<Message.ToolResult>().firstOrNull {
        it.actionId == staleActionId
      }
    assertNotNull(pairedResult, "the stale assistant call must have a paired ToolResult")
    val outcome = assertIs<ToolOutcome.Failure>(pairedResult.outcome)
    assertEquals(ErrorCodes.INTERRUPTED, outcome.code)
  }

  // ---- Task 8: an orphaned tool call in the GENERATING window must still be paired -----------

  @Test
  fun cancelDuringAssistantMessageEmissionLeavesNoOrphanToolCall() = runTest {
    withTimeout(30.seconds) {
      val tool = echoTool(kind = ToolKind.READ)
      val store = InMemorySessionStore()
      val sessionId = SessionId("cancel-during-assistant-message")
      val adapter =
        ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1")))
      // Cancellation arrives right as the assistant message (carrying the tool call) is emitted -
      // still RunPhase.GENERATING, before prepareAction has created any ActionRecord for "a1" at
      // all: the orphaned assistant tool call must still get a paired interrupted ToolResult.
      val sink = BarrierSink()
      val barrier = sink.beforeEvent { it is RunEvent.AssistantMessage }
      val session =
        Session(
          sessionId,
          SessionConfig(
            adapter = adapter,
            tools = ToolRegistry.build { add(tool) },
            instructions = "be nice",
            policy = AllowAllPolicy,
            store = store,
          ),
        )

      val job = launch { session.send("hi", sink) }
      barrier.arrived.await()
      job.cancel()
      barrier.release()
      job.join()

      assertNull(session.snapshots.value!!.state.activeRun)
      assertEquals(RunOutcome.CANCELLED, session.snapshots.value!!.state.lastRun?.outcome)

      // Reopening must yield a request whose context has no unresolved protocol pairing errors:
      // every assistant tool call has a matching ToolResult (reuses the pairing assertion from
      // reopenAfterInterruptedToolExecutionYieldsValidModelContext).
      var checkedRequest = false
      val secondAdapter =
        ScriptedModelAdapter(
          listOf(
            ScriptedStep.Dynamic { request ->
              val calledActionIds =
                request.messages
                  .filterIsInstance<Message.Assistant>()
                  .flatMap { it.actions }
                  .map { it.id }
              val resultActionIds =
                request.messages.filterIsInstance<Message.ToolResult>().map { it.actionId }
              assertTrue(
                calledActionIds.all { it in resultActionIds },
                "every assistant tool call must have a paired ToolResult in the reopened context",
              )
              checkedRequest = true
              ScriptedModelAdapter.text("done")
            }
          )
        )
      val reopened = Session(sessionId, config(secondAdapter, tool, store))
      val result = reopened.send("again")

      assertIs<RunResult.Completed>(result)
      assertTrue(
        checkedRequest,
        "the scripted dynamic step must have run and inspected the request",
      )
    }
  }
}
