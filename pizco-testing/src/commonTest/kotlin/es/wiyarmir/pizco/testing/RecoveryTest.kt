package es.wiyarmir.pizco.testing

import arrow.core.left
import arrow.core.raise.context.raise
import arrow.core.raise.either
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.policy.AllowAllPolicy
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
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Recovery of a checkpointed WRITE ([RecoveryResolution]), crash injection around a single-WRITE
 * happy run (never an uncaught exception, at most one real tool invocation across both runs), and
 * idempotent-write dedupe across turns.
 */
class RecoveryTest {

  private fun sessionFor(
    adapter: ScriptedModelAdapter,
    tool: RecordingTool<EchoInput, EchoOutput>,
    store: SessionStore = InMemorySessionStore(),
    deduplicateWrites: Boolean = true,
    sessionId: SessionId = SessionId("recovery"),
  ): Session =
    Session(
      sessionId,
      SessionConfig(
        adapter = adapter,
        tools = ToolRegistry.build { add(tool) },
        instructions = "be nice",
        policy = AllowAllPolicy,
        store = store,
        deduplicateWrites = deduplicateWrites,
      ),
    )

  // ---- WRITE tool returning Uncertain -> RecoveryRequired ---------------------------------

  @Test
  fun writeToolUncertainProducesRecoveryRequiredWithActionRecord() = runTest {
    val tool =
      echoTool(kind = ToolKind.WRITE) { _, _ -> raise(ToolFailure.Uncertain("network timeout")) }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = sessionFor(adapter, tool)

    val result = sess.send("hi")

    val recovery = assertIs<RunResult.RecoveryRequired>(result)
    assertEquals("w1", recovery.action.actionId.value)
    assertIs<ActionStatus.Uncertain>(recovery.action.status)
    assertEquals(RunPhase.RECOVERY_REQUIRED, sess.snapshots.value!!.state.activeRun!!.phase)
    assertEquals(1, tool.invocationCount)
  }

  @Test
  fun actionValidatedAndActionCompletedShareTheSameActionKeyForOneAction() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE)
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = sessionFor(adapter, tool)
    val recorder = EventRecorder()

    val result = sess.send("hi", recorder)

    assertIs<RunResult.Completed>(result)
    val validated = recorder.ofType<RunEvent.ActionValidated>().single()
    val completed = recorder.ofType<RunEvent.ActionCompleted>().single()
    assertEquals(validated.actionKey, completed.actionKey)
  }

  @Test
  fun writeToolThrowingFollowsTheSameRecoveryPath() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> throw RuntimeException("boom") }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = sessionFor(adapter, tool)

    val result = sess.send("hi")

    val recovery = assertIs<RunResult.RecoveryRequired>(result)
    val status = assertIs<ActionStatus.Uncertain>(recovery.action.status)
    assertEquals("boom", status.message)
    assertEquals(1, tool.invocationCount)
  }

  // ---- recover() targeting the wrong action id is rejected, not silently misapplied ---------

  @Test
  fun recoverWithWrongActionIdFailsInvalidResumeAndLeavesTheCheckpointUntouched() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> raise(ToolFailure.Uncertain("timeout")) }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = sessionFor(adapter, tool)
    val recovery = assertIs<RunResult.RecoveryRequired>(sess.send("hi"))

    val output = buildJsonObject { put("echoed", "w") }
    val wrongTarget = sess.recover(ActionKey("nope"), RecoveryResolution.Succeeded(output))

    val failed = assertIs<RunResult.Failed>(wrongTarget)
    assertEquals(FailureCodes.INVALID_RESUME, failed.failure.code)
    assertEquals(1, tool.invocationCount)
    val run = sess.snapshots.value!!.state.activeRun!!
    assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
    assertEquals(recovery.action.key, run.recoveryActionKey)

    val result = sess.recover(recovery.action.key, RecoveryResolution.Succeeded(output))

    assertIs<RunResult.Completed>(result)
    assertEquals(1, tool.invocationCount)
  }

  // ---- recover(Succeeded) ------------------------------------------------------------------

  @Test
  fun recoverSucceededRecordsSuccessAndContinuesToCompleted() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> raise(ToolFailure.Uncertain("timeout")) }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = sessionFor(adapter, tool)
    val recovery = assertIs<RunResult.RecoveryRequired>(sess.send("hi"))

    val output = buildJsonObject { put("echoed", "w") }
    val result = sess.recover(recovery.action.key, RecoveryResolution.Succeeded(output))

    assertIs<RunResult.Completed>(result)
    assertEquals(1, tool.invocationCount)
    val toolResult =
      sess.snapshots.value!!.state.transcript.filterIsInstance<Message.ToolResult>().single {
        it.actionId.value == "w1"
      }
    val outcome = assertIs<ToolOutcome.Success>(toolResult.outcome)
    assertEquals(output, outcome.output)
    val record = sess.snapshots.value!!.state.completedActions.single { it.actionId.value == "w1" }
    assertIs<ActionStatus.Completed>(record.status)
  }

  // ---- recover(DidNotHappen) ----------------------------------------------------------------

  @Test
  fun recoverDidNotHappenRecordsFailureFeedbackAndContinues() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> raise(ToolFailure.Uncertain("timeout")) }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = sessionFor(adapter, tool)
    val recovery = assertIs<RunResult.RecoveryRequired>(sess.send("hi"))

    val result =
      sess.recover(
        recovery.action.key,
        RecoveryResolution.DidNotHappen("verified: nothing committed"),
      )

    assertIs<RunResult.Completed>(result)
    val toolResult =
      sess.snapshots.value!!.state.transcript.filterIsInstance<Message.ToolResult>().single {
        it.actionId.value == "w1"
      }
    val outcome = assertIs<ToolOutcome.Failure>(toolResult.outcome)
    assertEquals(ErrorCodes.TOOL_ERROR, outcome.code)
    assertEquals("verified: nothing committed", outcome.message)
    assertEquals(1, tool.invocationCount)
  }

  // ---- recover(Abort) -----------------------------------------------------------------------

  @Test
  fun recoverAbortFailsWithRecoveryAbortedAndClearsActiveRun() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> raise(ToolFailure.Uncertain("timeout")) }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = sessionFor(adapter, tool)
    val recovery = assertIs<RunResult.RecoveryRequired>(sess.send("hi"))
    val recorder = EventRecorder()

    val result = sess.recover(recovery.action.key, RecoveryResolution.Abort, recorder)

    val failed = assertIs<RunResult.Failed>(result)
    assertEquals(FailureCodes.RECOVERY_ABORTED, failed.failure.code)
    assertNull(sess.snapshots.value!!.state.activeRun)
    val finished = recorder.ofType<RunEvent.RunFinished>().single()
    assertEquals(result, finished.result)
  }

  // ---- send while RECOVERY_REQUIRED ----------------------------------------------------------

  @Test
  fun sendWhileRecoveryRequiredFailsInvalidResume() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> raise(ToolFailure.Uncertain("timeout")) }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = sessionFor(adapter, tool)
    sess.send("hi")

    val result = sess.send("again")

    val failed = assertIs<RunResult.Failed>(result)
    assertEquals(FailureCodes.INVALID_RESUME, failed.failure.code)
  }

  // ---- crash injection: never throws, at most one real invocation across both runs ----------

  @Test
  fun crashInjectionAroundOneWriteCallNeverThrowsAndDedupesOrRequiresRecoveryOnReopen() = runTest {
    fun script() =
      listOf(
        ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
        ScriptedModelAdapter.text("done"),
      )

    // Learn W: how many store writes a clean, unfaulted run performs.
    val baselineTool = echoTool(kind = ToolKind.WRITE)
    val baselineStore = FaultInjectingSessionStore()
    val baselineSession =
      sessionFor(
        ScriptedModelAdapter(script()),
        baselineTool,
        store = baselineStore,
        sessionId = SessionId("baseline"),
      )
    val baselineResult = baselineSession.send("hi")
    assertIs<RunResult.Completed>(baselineResult)
    val writeCount = baselineStore.writes
    assertTrue(writeCount > 0, "expected at least one store write in the baseline run")

    var recoveryHits = 0
    var dedupeHits = 0

    for (k in 1..writeCount) {
      for (modeName in listOf("failBeforeWrite", "failAfterWrite")) {
        val label = "k=$k mode=$modeName"
        val delegate = InMemorySessionStore()
        val faultStore = FaultInjectingSessionStore(delegate)
        if (modeName == "failBeforeWrite") faultStore.failBeforeWrite = k
        else faultStore.failAfterWrite = k
        val tool = echoTool(kind = ToolKind.WRITE)
        val sessionId = SessionId("crash-$k-$modeName")
        val config =
          SessionConfig(
            adapter = ScriptedModelAdapter(script()),
            tools = ToolRegistry.build { add(tool) },
            instructions = "be nice",
            policy = AllowAllPolicy,
            store = faultStore,
          )
        val session = Session(sessionId, config)

        val result = session.send("hi")

        val failed = assertIs<RunResult.Failed>(result, label)
        assertEquals(FailureCodes.STORE_ERROR, failed.failure.code, label)

        // Ground truth: did the delegate ever durably persist a w1 record before we
        // reopen (and possibly normalise) on top of it?
        val preNormalise = either { delegate.load(sessionId) }.getOrNull()
        val hadW1Before =
          preNormalise?.value?.let { s ->
            (s.activeRun?.actions?.any { it.actionId.value == "w1" } == true) ||
              s.completedActions.any { it.actionId.value == "w1" }
          } ?: false

        // Reopen over the same delegate store (no faults) with the same config/tool.
        val reopened = Session(sessionId, config.copy(store = delegate))
        val snapshot = reopened.open().getOrNull()!!
        val run = snapshot.state.activeRun
        val writeRecord =
          run?.actions?.firstOrNull { it.actionId.value == "w1" }
            ?: snapshot.state.completedActions.firstOrNull { it.actionId.value == "w1" }
        assertTrue(
          writeRecord?.status !is ActionStatus.Started,
          "$label: reopen must never leave a Started record, was ${writeRecord?.status}",
        )
        if (hadW1Before) {
          assertTrue(
            writeRecord != null,
            "$label: w1 was durably persisted before reopen but is missing after normalisation",
          )
        }

        if (run != null && run.phase == RunPhase.RECOVERY_REQUIRED) {
          recoveryHits++
          assertIs<ActionStatus.Uncertain>(writeRecord!!.status, label)
          assertTrue(
            snapshot.state.transcript.filterIsInstance<Message.ToolResult>().none {
              it.actionId.value == "w1"
            },
            "$label: a RECOVERY_REQUIRED reopen must not fabricate a ToolResult for the " +
              "still-unresolved WRITE",
          )
          val sendResult = reopened.send("again")
          val sendFailed = assertIs<RunResult.Failed>(sendResult, label)
          assertEquals(FailureCodes.INVALID_RESUME, sendFailed.failure.code, label)
        } else if (writeRecord != null && writeRecord.status is ActionStatus.Completed) {
          dedupeHits++
          val dedupeAdapter =
            ScriptedModelAdapter(
              listOf(
                ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w2"),
                ScriptedModelAdapter.text("done again"),
              )
            )
          val dedupeSession =
            Session(sessionId, config.copy(store = delegate, adapter = dedupeAdapter))
          val dedupeResult = dedupeSession.send("again")
          assertIs<RunResult.Completed>(dedupeResult, label)
          val secondOutcome =
            dedupeSession.snapshots.value!!
              .state
              .transcript
              .filterIsInstance<Message.ToolResult>()
              .single { it.actionId.value == "w2" }
              .outcome
          val firstOutcome = (writeRecord.status as ActionStatus.Completed).outcome
          assertEquals(firstOutcome, secondOutcome, label)
        }

        assertTrue(
          tool.invocationCount <= 1,
          "$label: expected at most one real WRITE invocation across both runs, got ${tool.invocationCount}",
        )
      }
    }

    assertTrue(
      recoveryHits > 0,
      "expected at least one k/mode combination to reach RECOVERY_REQUIRED on reopen, got none",
    )
    assertTrue(
      dedupeHits > 0,
      "expected at least one k/mode combination to reach the Completed/dedupe branch on reopen, got none",
    )
  }

  // ---- dedupe against a recovery-produced completion --------------------------------------

  @Test
  fun dedupeMatchesAgainstARecoveryProducedCompletion() = runTest {
    val tool =
      echoTool(kind = ToolKind.WRITE) { input, _ ->
        if (input.text == "w") raise(ToolFailure.Uncertain("timeout")) else EchoOutput(input.text)
      }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = sessionFor(adapter, tool)
    val recovery = assertIs<RunResult.RecoveryRequired>(sess.send("hi"))

    val output = buildJsonObject { put("echoed", "w") }
    val recorder = EventRecorder()
    val result = sess.recover(recovery.action.key, RecoveryResolution.Succeeded(output), recorder)

    assertIs<RunResult.Completed>(result)
    assertEquals(1, tool.invocationCount)
    val outcomes = sess.snapshots.value!!.state.transcript.filterIsInstance<Message.ToolResult>()
    val w2Outcome = outcomes.single { it.actionId.value == "w2" }.outcome
    assertEquals(ToolOutcome.Success(output), w2Outcome)
    val dedup = recorder.ofType<RunEvent.ActionDeduplicated>().single()
    assertEquals("w2", dedup.actionId.value)
    assertEquals("w1", dedup.originalActionId.value)
  }

  // ---- dedupe across turns ------------------------------------------------------------------

  @Test
  fun dedupeAcrossTurnsInvokesOnceAndEmitsActionDeduplicated() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE)
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("same"), id = "a1"),
          ScriptedModelAdapter.call("echo", echoArgs("same"), id = "a2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = sessionFor(adapter, tool)
    val recorder = EventRecorder()

    val result = sess.send("hi", recorder)

    assertIs<RunResult.Completed>(result)
    assertEquals(1, tool.invocationCount)
    val results = sess.snapshots.value!!.state.transcript.filterIsInstance<Message.ToolResult>()
    val first = results.single { it.actionId.value == "a1" }.outcome
    val second = results.single { it.actionId.value == "a2" }.outcome
    assertEquals(first, second)
    val dedup = recorder.ofType<RunEvent.ActionDeduplicated>().single()
    assertEquals("a2", dedup.actionId.value)
    assertEquals("a1", dedup.originalActionId.value)
  }

  @Test
  fun dedupeDisabledInvokesTwice() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE)
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("same"), id = "a1"),
          ScriptedModelAdapter.call("echo", echoArgs("same"), id = "a2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = sessionFor(adapter, tool, deduplicateWrites = false)

    val result = sess.send("hi")

    assertIs<RunResult.Completed>(result)
    assertEquals(2, tool.invocationCount)
  }

  // ---- G3/R-43: the unresolved-write barrier is independent of deduplicateWrites -----------

  @Test
  fun disablingMemoizationDoesNotRemoveUnresolvedWriteBarrier() = runTest {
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
    val sessionId = SessionId("dedupe-flag-does-not-lift-barrier")
    val sess = sessionFor(adapter, tool, store = store, sessionId = sessionId)

    val recovery = assertIs<RunResult.RecoveryRequired>(sess.send("hi"))
    assertIs<RunResult.Failed>(sess.recover(recovery.action.key, RecoveryResolution.Abort))
    assertEquals(null, sess.snapshots.value!!.state.activeRun)

    // Same WRITE arguments, new run, deduplicateWrites disabled: the Blocked barrier must still
    // fire (it is not gated by the flag), so the tool must not run a second time.
    val secondAdapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val blockedSession =
      sessionFor(
        secondAdapter,
        tool,
        store = store,
        deduplicateWrites = false,
        sessionId = sessionId,
      )

    val blockedResult = blockedSession.send("again")

    assertIs<RunResult.Completed>(blockedResult)
    assertEquals(1, tool.invocationCount, "the barrier must hold even with deduplicateWrites=false")
    val rejected =
      blockedSession.snapshots.value!!
        .state
        .transcript
        .filterIsInstance<Message.ToolResult>()
        .single { it.actionId.value == "w2" }
        .outcome
    val failure = assertIs<ToolOutcome.Failure>(rejected)
    assertEquals(ErrorCodes.UNRESOLVED_WRITE, failure.code)
  }

  @Test
  fun disablingMemoizationReexecutesCommittedWrites() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE)
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("same"), id = "a1"),
          ScriptedModelAdapter.call("echo", echoArgs("same"), id = "a2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = sessionFor(adapter, tool, deduplicateWrites = false)

    val result = sess.send("hi")

    assertIs<RunResult.Completed>(result)
    assertEquals(2, tool.invocationCount, "a committed write must be re-executed, not reused")
  }

  @Test
  fun dedupeDoesNotApplyToReadTools() = runTest {
    val tool = echoTool(kind = ToolKind.READ)
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("same"), id = "a1"),
          ScriptedModelAdapter.call("echo", echoArgs("same"), id = "a2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = sessionFor(adapter, tool)

    val result = sess.send("hi")

    assertIs<RunResult.Completed>(result)
    assertEquals(2, tool.invocationCount)
  }

  // ---- format version --------------------------------------------------------------------

  @Test
  fun openReturnsIncompatibleFormatAndSendFailsWithStoreIncompatibleFormat() = runTest {
    val store = InMemorySessionStore()
    val sessionId = SessionId("bad-format")
    val incompatible = SessionState(formatVersion = 2, sessionId = sessionId, modelId = "scripted")
    val casResult = either { store.compareAndSet(sessionId, null, incompatible) }
    assertTrue(casResult.isRight())

    val session =
      sessionFor(
        ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("unused"))),
        echoTool(),
        store = store,
        sessionId = sessionId,
      )

    assertEquals(StoreFailure.IncompatibleFormat(2, 1).left(), session.open())

    val sendResult = assertIs<RunResult.Failed>(session.send("hi"))
    assertEquals(FailureCodes.STORE_INCOMPATIBLE_FORMAT, sendResult.failure.code)
  }

  // ---- budgets survive resume across a reopened session --------------------------------------

  @Test
  fun budgetsSurviveRecoveryAcrossAReopenedSession() = runTest {
    val tool =
      echoTool(kind = ToolKind.WRITE) { input, _ ->
        if (input.text == "w") raise(ToolFailure.Uncertain("timeout")) else EchoOutput(input.text)
      }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("x1"), id = "a1"),
          ScriptedModelAdapter.call("echo", echoArgs("x2"), id = "a2"),
          ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val store = InMemorySessionStore()
    val sessionId = SessionId("budgets-recover")
    val config =
      SessionConfig(
        adapter = adapter,
        tools = ToolRegistry.build { add(tool) },
        instructions = "be nice",
        policy = AllowAllPolicy,
        store = store,
      )
    val session = Session(sessionId, config)

    val recoveryRequired = assertIs<RunResult.RecoveryRequired>(session.send("hi"))
    assertTrue(
      recoveryRequired.usage.turns >= 3,
      "expected at least 3 turns before recovery, got ${recoveryRequired.usage.turns}",
    )

    val reopened = Session(sessionId, config.copy(store = store))
    reopened.open()
    val output = buildJsonObject { put("echoed", "w") }
    val result = reopened.recover(recoveryRequired.action.key, RecoveryResolution.Succeeded(output))

    assertIs<RunResult.Completed>(result)
    assertTrue(
      reopened.snapshots.value!!.state.cumulativeUsage.turns >= 4,
      "expected cumulativeUsage.turns >= 4, got ${reopened.snapshots.value!!.state.cumulativeUsage.turns}",
    )
  }

  // ---- a mid-run store failure still emits exactly one RunFinished ------------------------

  @Test
  fun midRunStoreFailureEmitsExactlyOneRunFinishedWithTheFailedResult() = runTest {
    val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("done")))
    val faultStore = FaultInjectingSessionStore().apply { failAfterWrite = 2 }
    val recorder = EventRecorder()
    val session =
      Session(
        SessionId("mid-run-store-failure"),
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build {},
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = faultStore,
        ),
      )

    val result = session.send("hi", recorder)

    val failed = assertIs<RunResult.Failed>(result)
    assertEquals(FailureCodes.STORE_ERROR, failed.failure.code)

    val finished = recorder.ofType<RunEvent.RunFinished>()
    assertEquals(1, finished.size)
    assertSame(result, finished.single().result)
  }
}
