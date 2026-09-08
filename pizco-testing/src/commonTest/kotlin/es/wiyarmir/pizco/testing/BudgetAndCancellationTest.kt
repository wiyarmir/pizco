package es.wiyarmir.pizco.testing

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.either
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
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
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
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
    // Frozen deliberately (not testScheduler.timeSource): the adapter step below jumps the clock
    // by a specific 61s to simulate the model call itself consuming real wall-clock time,
    // independent of how much virtual coroutine time this test otherwise takes.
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
    runCurrent()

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
    runCurrent()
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
    runCurrent()
    job.cancelAndJoin()

    val snapshot = session.snapshots.value!!.state
    assertNull(snapshot.activeRun)
    val record = snapshot.completedActions.single { it.actionId.value == "action-1" }
    assertIs<ActionStatus.Cancelled>(record.status)
    // R-41: cancelling a READ tool mid-execution still records Cancelled, but now also appends a
    // paired "interrupted" ToolResult so a later reopen's model context has no unresolved tool
    // call - and it must be the only ToolResult for this action.
    val toolResults =
      snapshot.transcript.filterIsInstance<Message.ToolResult>().filter {
        it.actionId.value == "action-1"
      }
    val toolResult = toolResults.single()
    val outcome = assertIs<ToolOutcome.Failure>(toolResult.outcome)
    assertEquals("interrupted", outcome.code)
    assertEquals(1, adapter.requests.size, "the adapter must receive no further request")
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
    runCurrent()
    job.cancelAndJoin()

    val snapshot = session.snapshots.value!!.state
    val run = snapshot.activeRun!!
    assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
    val action1 = run.actions.single { it.actionId.value == "action-1" }
    assertEquals(action1.key, run.recoveryActionKey)
    assertIs<ActionStatus.Uncertain>(action1.status)

    val result = session.send("again")
    val failed = assertIs<RunResult.Failed>(result)
    assertEquals(FailureCodes.INVALID_RESUME, failed.failure.code)
  }

  // ---- cancellation arriving right after a WRITE tool returns must not rewrite the record ----

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun cancellationAfterWriteToolReturnsDoesNotRewriteTheCompletedRecord() = runTest {
    withTimeout(30.seconds) {
      val tool = echoTool(kind = ToolKind.WRITE)
      val registry = ToolRegistry.build { add(tool) }
      val adapter =
        ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "w1")))
      val sessionId = SessionId("write-completes-then-cancelled")
      val store = InMemorySessionStore()
      // `ActionCompleted` is emitted right after `executeAction` persists a WRITE tool's
      // successful result, i.e. after the tool call itself has already returned: arriving here
      // and then cancelling reproduces a cancellation landing there, not during the tool call.
      val sink = BarrierSink()
      val barrier = sink.beforeEvent { it is RunEvent.ActionCompleted && it.actionId.value == "w1" }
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
      barrier.arrived.await()
      job.cancel()
      barrier.release()
      job.join()

      assertTrue(job.isCancelled)
      val persisted = either { store.load(sessionId) }.getOrNull()!!.value
      val record =
        (persisted.activeRun?.actions ?: persisted.completedActions).single {
          it.actionId.value == "w1"
        }
      assertIs<ActionStatus.Completed>(record.status)
    }
  }

  // ---- cancellation racing a just-persisted pause must not clobber it (mirrors hostFailure) --

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun cancellationRacingAwaitingConfirmationPreservesThePauseAndResumeStillWorks() = runTest {
    withTimeout(30.seconds) {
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
      // Reproduces a cancellation landing right after the pause was already persisted, exactly
      // like an EventSink that reacts to the pause by cancelling its own caller.
      val sink = BarrierSink()
      val barrier = sink.beforeEvent {
        it is RunEvent.RunFinished && it.result is RunResult.AwaitingConfirmation
      }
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
      barrier.arrived.await()
      job.cancel()
      barrier.release()
      job.join()

      assertTrue(job.isCancelled)
      val persisted = either { store.load(sessionId) }.getOrNull()!!.value
      val run = persisted.activeRun
      assertEquals(RunPhase.AWAITING_CONFIRMATION, run?.phase)
      assertEquals("a1", run?.pendingConfirmation?.actionId?.value)

      val freshSession = Session(sessionId, config)
      val resumed =
        freshSession.resume(ConfirmationDecision.Approve(run!!.pendingConfirmation!!.actionKey))
      assertIs<RunResult.Completed>(resumed)
      assertEquals(1, tool.invocationCount)
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun cancellationRacingRecoveryRequiredPreservesTheCheckpointAndRecoverStillWorks() = runTest {
    withTimeout(30.seconds) {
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
      val sink = BarrierSink()
      val barrier = sink.beforeEvent {
        it is RunEvent.RunFinished && it.result is RunResult.RecoveryRequired
      }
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
      barrier.arrived.await()
      job.cancel()
      barrier.release()
      job.join()

      assertTrue(job.isCancelled)
      val persisted = either { store.load(sessionId) }.getOrNull()!!.value
      val run = persisted.activeRun
      assertEquals(RunPhase.RECOVERY_REQUIRED, run?.phase)
      val w1 = run?.actions?.single { it.actionId.value == "w1" }
      assertEquals(w1?.key, run?.recoveryActionKey)

      val freshSession = Session(sessionId, config)
      val recovered =
        freshSession.recover(w1!!.key, RecoveryResolution.Succeeded(buildJsonObject {}))
      assertIs<RunResult.Completed>(recovered)
    }
  }

  // ---- RunFinished emission must not hold the run (and the session lock) forever ------------

  @Test
  fun sinkThatHangsOnRunFinishedIsBoundedByCleanupDeadline() = runTest {
    withTimeout(30.seconds) {
      val tool = echoTool()
      val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("done")))
      val sink = EventSink { event -> if (event is RunEvent.RunFinished) awaitCancellation() }
      val session =
        Session(
          SessionId("hang-on-run-finished"),
          SessionConfig(
            adapter = adapter,
            tools = ToolRegistry.build { add(tool) },
            instructions = "be nice",
            policy = AllowAllPolicy,
            store = InMemorySessionStore(),
            budgets = Budgets(cleanupDeadline = 50.milliseconds),
          ),
        )

      // send() must still return - with the completion it already persisted - within the virtual
      // cleanupDeadline, rather than hanging forever on a sink that never returns from emit().
      val result = session.send("hi", sink)
      assertIs<RunResult.Completed>(result)

      // The run lock was released: a subsequent call is not rejected as Busy.
      assertTrue(session.send("again") !is RunResult.Busy)
    }
  }

  // ---- a store hanging on the CAS that commits a WRITE's result must not block forever -------

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun storeHangingOnWriteCompletionPersistYieldsRecoveryRequiredWithinDeadline() = runTest {
    withTimeout(30.seconds) {
      val delegate = InMemorySessionStore()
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
            val record =
              (state.activeRun?.actions ?: emptyList()).firstOrNull { it.actionId.value == "w1" }
            if (record?.status is ActionStatus.Completed) awaitCancellation()
            return delegate.compareAndSet(id, expectedRevision, state)
          }
        }
      val tool = echoTool(kind = ToolKind.WRITE)
      val adapter =
        ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1")))
      val session =
        Session(
          SessionId("hang-on-write-persist"),
          SessionConfig(
            adapter = adapter,
            tools = ToolRegistry.build { add(tool) },
            instructions = "be nice",
            policy = AllowAllPolicy,
            store = store,
            budgets = Budgets(wallDeadline = 10.milliseconds),
            timeSource = testScheduler.timeSource,
          ),
        )

      val result = session.send("hi")

      val recovery = assertIs<RunResult.RecoveryRequired>(result)
      assertIs<ActionStatus.Uncertain>(recovery.action.status)
      assertEquals(1, tool.invocationCount, "the tool call itself already returned exactly once")
    }
  }

  // ---- the terminal archive persist must not be able to hold the run forever either ----------

  @Test
  fun storeHangingOnTerminalArchivePersistIsBoundedByCleanupDeadline() = runTest {
    withTimeout(30.seconds) {
      val delegate = InMemorySessionStore()
      var triggered = false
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
            // Only the first terminal archive persist (activeRun cleared, lastRun just recorded -
            // not the initial session-creation CAS, which also has a null activeRun): since this
            // CAS never durably commits the archive, a later reopen's own re-normalisation would
            // match the same shape again and hang a second time if this weren't one-shot.
            if (!triggered && state.activeRun == null && state.lastRun != null) {
              triggered = true
              awaitCancellation()
            }
            return delegate.compareAndSet(id, expectedRevision, state)
          }
        }
      val tool = echoTool()
      val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("done")))
      val session =
        Session(
          SessionId("hang-on-terminal-archive"),
          SessionConfig(
            adapter = adapter,
            tools = ToolRegistry.build { add(tool) },
            instructions = "be nice",
            policy = AllowAllPolicy,
            store = store,
            budgets = Budgets(cleanupDeadline = 50.milliseconds),
          ),
        )

      // Best-effort: the computed terminal result is still returned even though durably
      // persisting it timed out.
      val result = session.send("hi")
      assertIs<RunResult.Completed>(result)

      // The run lock was released: a subsequent call is not rejected as Busy.
      assertTrue(session.send("again") !is RunResult.Busy)
    }
  }
}
