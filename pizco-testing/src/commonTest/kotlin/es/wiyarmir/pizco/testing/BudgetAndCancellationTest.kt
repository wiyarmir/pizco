package es.wiyarmir.pizco.testing

import arrow.core.raise.context.raise
import arrow.core.raise.either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.BudgetLimit
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.policy.AllowAllPolicy
import es.wiyarmir.pizco.policy.ExecutionPolicy
import es.wiyarmir.pizco.policy.PolicyContext
import es.wiyarmir.pizco.policy.PolicyDecision
import es.wiyarmir.pizco.policy.ValidatedAction
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.buildJsonObject

/**
 * Budgets, busy conflict and cancellation at every boundary: turn/tool-call/wall-deadline
 * exhaustion, concurrent-send rejection, and cancellation during generation and during READ/WRITE
 * tool execution never gets silently converted into feedback for the model.
 */
class BudgetAndCancellationTest {

  // ---- turn / tool-call / wall-deadline budgets ------------------------------------------

  @Test
  fun turnLimitExhaustsAfterEightTurnsWithEightToolCalls() = runTest {
    val tool = echoTool()
    val registry = ToolRegistry.build { add(tool) }
    val steps = (1..9).map { ScriptedModelAdapter.call("echo", echoArgs("x")) }
    val adapter = ScriptedModelAdapter(steps)
    val sessionId = SessionId("turns")
    val store = InMemorySessionStore()
    val session =
      Session(
        sessionId,
        SessionConfig(
          adapter = adapter,
          tools = registry,
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = store,
          budgets = Budgets(maxTurns = 8),
        ),
      )

    val result = session.send("hi")

    val exhausted = assertIs<RunResult.Exhausted>(result)
    assertEquals(BudgetLimit.TURNS, exhausted.limit)
    assertEquals(8, exhausted.usage.turns)
    assertEquals(8, exhausted.usage.toolCalls)
    assertEquals(8, adapter.requests.size)
    assertEquals(8, tool.invocationCount)

    val persisted = either { store.load(sessionId) }.getOrNull()!!.value
    assertEquals(8, persisted.cumulativeUsage.turns)
  }

  @Test
  fun toolCallLimitExhaustsAfterTwoInvocations() = runTest {
    val tool = echoTool()
    val registry = ToolRegistry.build { add(tool) }
    val steps = (1..3).map { ScriptedModelAdapter.call("echo", echoArgs("x")) }
    val adapter = ScriptedModelAdapter(steps)
    val session =
      Session(
        SessionId("tool-calls"),
        SessionConfig(
          adapter = adapter,
          tools = registry,
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = InMemorySessionStore(),
          budgets = Budgets(maxToolCalls = 2),
        ),
      )

    val result = session.send("hi")

    val exhausted = assertIs<RunResult.Exhausted>(result)
    assertEquals(BudgetLimit.TOOL_CALLS, exhausted.limit)
    assertEquals(2, tool.invocationCount)
    assertEquals(2, exhausted.usage.toolCalls)
    assertEquals(3, adapter.requests.size)
  }

  @OptIn(ExperimentalTime::class)
  @Test
  fun wallDeadlineExhaustsWithNoFurtherAdapterRequest() = runTest {
    val tool = echoTool()
    val registry = ToolRegistry.build { add(tool) }
    val timeSource = TestTimeSource()
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedStep.Dynamic { _ ->
            timeSource += 61.seconds
            ScriptedModelAdapter.call("echo", echoArgs("x"))
          }
        )
      )
    val session =
      Session(
        SessionId("wall"),
        SessionConfig(
          adapter = adapter,
          tools = registry,
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = InMemorySessionStore(),
          timeSource = timeSource,
        ),
      )

    val result = session.send("hi")

    val exhausted = assertIs<RunResult.Exhausted>(result)
    assertEquals(BudgetLimit.WALL_DEADLINE, exhausted.limit)
    assertEquals(1, adapter.requests.size)
    assertEquals(0, tool.invocationCount)
  }

  // ---- busy conflict ----------------------------------------------------------------------

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun concurrentSendWhileBusyReturnsBusyWithFirstRunId() = runTest {
    val adapter = ScriptedModelAdapter(listOf(ScriptedStep.Hang))
    val session =
      Session(
        SessionId("busy"),
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build {},
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = InMemorySessionStore(),
        ),
      )

    val job = launch { session.send("hi") }
    advanceUntilIdle()

    val firstRunId = session.snapshots.value?.state?.activeRun?.runId
    assertNotNull(firstRunId)
    val busy = assertIs<RunResult.Busy>(session.send("again"))
    assertEquals(firstRunId, busy.runId)

    job.cancelAndJoin()
  }

  // ---- cancellation during generation -------------------------------------------------------

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun cancellationDuringGenerationStopsTheRunAndCancelsTheAdapter() = runTest {
    val cancelled = CompletableDeferred<Unit>()
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedStep.Dynamic {
            try {
              awaitCancellation()
            } finally {
              cancelled.complete(Unit)
            }
          }
        )
      )
    val sessionId = SessionId("gen-cancel")
    val store = FaultInjectingSessionStore()
    val session =
      Session(
        sessionId,
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build {},
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = store,
        ),
      )

    var caught: Throwable? = null
    val job = launch {
      try {
        session.send("hi")
      } catch (e: CancellationException) {
        caught = e
        throw e
      }
    }
    advanceUntilIdle()
    job.cancelAndJoin()

    assertIs<CancellationException>(caught)
    assertTrue(cancelled.isCompleted)

    val persisted = either { store.load(sessionId) }.getOrNull()!!.value
    assertNull(persisted.activeRun)
    assertNull(store.history.last().activeRun)
  }

  // ---- cancellation during a READ tool: never becomes feedback -----------------------------

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun cancellationDuringReadToolNeverProducesFeedbackOrRecovery() = runTest {
    val tool = echoTool(kind = ToolKind.READ) { _, _ -> awaitCancellation() }
    val registry = ToolRegistry.build { add(tool) }
    val adapter =
      ScriptedModelAdapter(
        listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "action-1"))
      )
    val session =
      Session(
        SessionId("read-cancel-feedback"),
        SessionConfig(
          adapter = adapter,
          tools = registry,
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = InMemorySessionStore(),
        ),
      )

    val job = launch { session.send("hi") }
    advanceUntilIdle()
    job.cancelAndJoin()

    val snapshot = session.snapshots.value!!.state
    assertNull(snapshot.activeRun)
    val record = snapshot.completedActions.single { it.actionId.value == "action-1" }
    assertIs<ActionStatus.Cancelled>(record.status)
    assertTrue(
      snapshot.transcript.filterIsInstance<Message.ToolResult>().none {
        it.actionId.value == "action-1"
      }
    )
    assertEquals(1, adapter.requests.size)
  }

  // ---- cancellation during a WRITE tool: recovery checkpoint, subsequent send blocked -------

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun cancellationDuringWriteToolLeavesRecoveryRequiredAndBlocksSend() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> awaitCancellation() }
    val registry = ToolRegistry.build { add(tool) }
    val adapter =
      ScriptedModelAdapter(
        listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "action-1"))
      )
    val session =
      Session(
        SessionId("write-cancel-resume"),
        SessionConfig(
          adapter = adapter,
          tools = registry,
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = InMemorySessionStore(),
        ),
      )

    val job = launch { session.send("hi") }
    advanceUntilIdle()
    job.cancelAndJoin()

    val snapshot = session.snapshots.value!!.state
    val run = snapshot.activeRun!!
    assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
    assertEquals("action-1", run.recoveryActionId?.value)
    assertIs<ActionStatus.Uncertain>(run.actions.single { it.actionId.value == "action-1" }.status)

    val result = session.send("again")
    val failed = assertIs<RunResult.Failed>(result)
    assertEquals(FailureCodes.INVALID_RESUME, failed.failure.code)
  }

  // ---- cancellation arriving right after a WRITE tool returns must not rewrite the record ----

  /**
   * Requests cancellation of [job] and then [yield]s - a cooperative-cancellation checkpoint that
   * is guaranteed to throw [CancellationException] once the request lands - the moment the
   * `ActionCompleted` event fires for the given action. `ActionCompleted` is emitted right after
   * `executeAction` persists a WRITE tool's successful result, i.e. after the tool call itself has
   * already returned: this reproduces a cancellation landing there, not during the tool call.
   */
  private class CancelOnActionCompleted(private val actionId: String) : EventSink {
    lateinit var job: Job

    override suspend fun emit(event: RunEvent) {
      if (event is RunEvent.ActionCompleted && event.actionId.value == actionId) {
        job.cancel()
        yield()
      }
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun cancellationAfterWriteToolReturnsDoesNotRewriteTheCompletedRecord() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE)
    val registry = ToolRegistry.build { add(tool) }
    val adapter =
      ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "w1")))
    val sessionId = SessionId("write-completes-then-cancelled")
    val store = InMemorySessionStore()
    val sink = CancelOnActionCompleted("w1")
    val session =
      Session(
        sessionId,
        SessionConfig(
          adapter = adapter,
          tools = registry,
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = store,
        ),
      )

    val job = launch { session.send("hi", sink) }
    sink.job = job
    advanceUntilIdle()
    job.join()

    assertTrue(job.isCancelled)
    val persisted = either { store.load(sessionId) }.getOrNull()!!.value
    val record =
      (persisted.activeRun?.actions ?: persisted.completedActions).single {
        it.actionId.value == "w1"
      }
    assertIs<ActionStatus.Completed>(record.status)
  }

  // ---- cancellation racing a just-persisted pause must not clobber it (mirrors hostFailure) --

  /**
   * Requests cancellation of [job] and then [yield]s once [RunEvent.RunFinished] fires with a
   * [RunResult.AwaitingConfirmation]/[RunResult.RecoveryRequired] payload - reproducing a
   * cancellation landing right after the pause was already persisted, exactly like an [EventSink]
   * that reacts to the pause by cancelling its own caller.
   */
  private class CancelOnPause(private val matches: (RunResult) -> Boolean) : EventSink {
    lateinit var job: Job

    override suspend fun emit(event: RunEvent) {
      if (event is RunEvent.RunFinished && matches(event.result)) {
        job.cancel()
        yield()
      }
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun cancellationRacingAwaitingConfirmationPreservesThePauseAndResumeStillWorks() = runTest {
    val tool = echoTool()
    val registry = ToolRegistry.build { add(tool) }
    val confirmingPolicy =
      object : ExecutionPolicy {
        override suspend fun decide(
          action: ValidatedAction,
          context: PolicyContext,
        ): PolicyDecision = PolicyDecision.RequireConfirmation("confirm?")
      }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sessionId = SessionId("cancel-racing-awaiting-confirmation")
    val store = InMemorySessionStore()
    val sink = CancelOnPause { it is RunResult.AwaitingConfirmation }
    val config =
      SessionConfig(
        adapter = adapter,
        tools = registry,
        instructions = "be nice",
        policy = confirmingPolicy,
        store = store,
      )
    val session = Session(sessionId, config)

    val job = launch { session.send("hi", sink) }
    sink.job = job
    advanceUntilIdle()
    job.cancelAndJoin()

    assertTrue(job.isCancelled)
    val persisted = either { store.load(sessionId) }.getOrNull()!!.value
    val run = persisted.activeRun
    assertEquals(RunPhase.AWAITING_CONFIRMATION, run?.phase)
    assertEquals("a1", run?.pendingConfirmation?.actionId?.value)

    val freshSession = Session(sessionId, config)
    val resumed = freshSession.resume(ConfirmationDecision.Approve(ActionId("a1")))
    assertIs<RunResult.Completed>(resumed)
    assertEquals(1, tool.invocationCount)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun cancellationRacingRecoveryRequiredPreservesTheCheckpointAndRecoverStillWorks() = runTest {
    val tool =
      echoTool(kind = ToolKind.WRITE) { _, _ -> raise(ToolFailure.Uncertain("network timeout")) }
    val registry = ToolRegistry.build { add(tool) }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sessionId = SessionId("cancel-racing-recovery-required")
    val store = InMemorySessionStore()
    val sink = CancelOnPause { it is RunResult.RecoveryRequired }
    val config =
      SessionConfig(
        adapter = adapter,
        tools = registry,
        instructions = "be nice",
        policy = AllowAllPolicy,
        store = store,
      )
    val session = Session(sessionId, config)

    val job = launch { session.send("hi", sink) }
    sink.job = job
    advanceUntilIdle()
    job.cancelAndJoin()

    assertTrue(job.isCancelled)
    val persisted = either { store.load(sessionId) }.getOrNull()!!.value
    val run = persisted.activeRun
    assertEquals(RunPhase.RECOVERY_REQUIRED, run?.phase)
    assertEquals("w1", run?.recoveryActionId?.value)

    val freshSession = Session(sessionId, config)
    val recovered =
      freshSession.recover(ActionId("w1"), RecoveryResolution.Succeeded(buildJsonObject {}))
    assertIs<RunResult.Completed>(recovered)
  }
}
