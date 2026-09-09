package es.wiyarmir.pizco.testing

import arrow.core.raise.context.raise
import arrow.core.raise.either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.policy.AllowAllPolicy
import es.wiyarmir.pizco.policy.ExecutionPolicy
import es.wiyarmir.pizco.policy.PolicyContext
import es.wiyarmir.pizco.policy.PolicyDecision
import es.wiyarmir.pizco.policy.ValidatedAction
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.RunState
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.transcriptGroups
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

/**
 * Acceptance tests for transcript retention (spec `2026-09-09-transcript-retention-design`): the
 * shared transition runs before every compare-and-set, on reopen and on reconcile; call/result
 * pairing survives trimming, cancellation, persistence failure and reopen; and dropped messages are
 * counted exactly once across a failed CAS and a lost acknowledgement.
 */
class TranscriptRetentionTest {

  private fun config(
    adapter: ScriptedModelAdapter,
    tool: Tool<*, *>,
    store: SessionStore,
    cap: Int,
    policy: ExecutionPolicy = AllowAllPolicy,
  ): SessionConfig =
    SessionConfig(
      adapter = adapter,
      tools = ToolRegistry.build { add(tool) },
      instructions = "be nice",
      policy = policy,
      store = store,
      budgets = Budgets(maxTurns = 60, maxToolCalls = 60),
      maxTranscriptMessages = cap,
    )

  private val confirmEverything =
    object : ExecutionPolicy {
      override suspend fun decide(action: ValidatedAction, context: PolicyContext): PolicyDecision =
        PolicyDecision.RequireConfirmation("confirm?")
    }

  /**
   * The retained transcript is well paired: no [Message.ToolResult] survives without the
   * [Message.Assistant] that called it, and every assistant action without a result in its own
   * group leaves that group protected (so retention can never drop it).
   */
  private fun assertPaired(transcript: List<Message>) {
    for (group in transcriptGroups(transcript)) {
      val head = group.messages.first()
      if (head is Message.ToolResult) {
        throw AssertionError(
          "orphaned tool result ${head.actionId.value}: its assistant call was dropped"
        )
      }
      val assistant = head as? Message.Assistant ?: continue
      val answered = group.messages.filterIsInstance<Message.ToolResult>().map { it.actionId }
      val unanswered = assistant.actions.filter { it.id !in answered }
      if (unanswered.isNotEmpty()) {
        assertTrue(
          group.protected,
          "group with unanswered actions ${unanswered.map { it.id.value }} is not protected",
        )
      }
    }
  }

  private fun protectedMessages(state: SessionState): Int =
    transcriptGroups(state.transcript).filter { it.protected }.sumOf { it.messages.size }

  private suspend fun persisted(store: SessionStore, id: SessionId): SessionState {
    val loaded = either { store.load(id) }.getOrNull()
    return assertNotNull(loaded, "no persisted state for ${id.value}").value
  }

  /** `n` rounds of "one tool call, then a final answer" - four transcript messages each. */
  private fun callThenTextSteps(rounds: Int, prefix: String): List<ScriptedStep> =
    (0 until rounds).flatMap {
      listOf(
        ScriptedModelAdapter.call("echo", echoArgs("$prefix$it"), id = "$prefix$it"),
        ScriptedModelAdapter.text("done $prefix$it"),
      )
    }

  // ---- 1: one long run trims within the run ------------------------------------------------

  @Test
  fun longSingleRunStaysWithinCap() = runTest {
    val tool = echoTool()
    val steps =
      (0 until 30).map { ScriptedModelAdapter.call("echo", echoArgs("t$it"), id = "c$it") } +
        ScriptedModelAdapter.text("done")
    val store = InMemorySessionStore()
    val id = SessionId("retention-1")
    val session = Session(id, config(ScriptedModelAdapter(steps), tool, store, cap = 12))

    assertIs<RunResult.Completed>(session.send("hi"))

    val state = persisted(store, id)
    assertTrue(state.transcript.size <= 12, "transcript ${state.transcript.size} exceeds cap 12")
    assertPaired(state.transcript)
    // 1 user + 30 x (assistant call + tool result) + 1 final assistant = 62 messages produced.
    assertEquals(62 - state.transcript.size, state.droppedMessages)
    assertEquals(30, tool.invocationCount)
  }

  // ---- 2: trimming across user turns --------------------------------------------------------

  @Test
  fun multipleUserTurnsTrimAcrossRuns() = runTest {
    val tool = echoTool()
    val store = InMemorySessionStore()
    val id = SessionId("retention-2")
    val session =
      Session(
        id,
        config(ScriptedModelAdapter(callThenTextSteps(5, "u")), tool, store, cap = 6),
      )

    repeat(5) { assertIs<RunResult.Completed>(session.send("turn $it")) }

    val state = persisted(store, id)
    assertTrue(state.transcript.size <= 6, "transcript ${state.transcript.size} exceeds cap 6")
    assertPaired(state.transcript)
    // 5 turns x (user + assistant call + tool result + final assistant) = 20 messages produced.
    assertEquals(20 - state.transcript.size, state.droppedMessages)
    assertEquals(5, tool.invocationCount)
  }

  // ---- 3: reopening with a smaller cap trims and persists -----------------------------------

  @Test
  fun reopenWithSmallerCapTrimsAndPersists() = runTest {
    val tool = echoTool()
    val store = InMemorySessionStore()
    val id = SessionId("retention-3")
    val builder =
      Session(
        id,
        config(ScriptedModelAdapter(callThenTextSteps(10, "b")), tool, store, cap = 200),
      )
    repeat(10) { assertIs<RunResult.Completed>(builder.send("turn $it")) }
    val before = persisted(store, id)
    assertEquals(40, before.transcript.size)
    assertEquals(0, before.droppedMessages)

    val reopened =
      Session(
        id,
        config(ScriptedModelAdapter(callThenTextSteps(1, "r")), tool, store, cap = 8),
      )
    val snapshot = assertNotNull(reopened.open().getOrNull())

    assertTrue(
      snapshot.state.transcript.size <= 8,
      "reopened snapshot transcript ${snapshot.state.transcript.size} exceeds cap 8",
    )
    val afterOpen = persisted(store, id)
    assertEquals(snapshot.state, afterOpen, "open() must persist the trimmed state")
    assertEquals(40 - afterOpen.transcript.size, afterOpen.droppedMessages)
    assertPaired(afterOpen.transcript)

    assertIs<RunResult.Completed>(reopened.send("after reopen"))
    val afterSend = persisted(store, id)
    assertTrue(afterSend.transcript.size <= 8)
    assertPaired(afterSend.transcript)
    assertEquals(11, tool.invocationCount)
  }

  // ---- 4: a pending confirmation is protected -----------------------------------------------

  @Test
  fun pendingConfirmationIsProtected() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE)
    val store = InMemorySessionStore()
    val id = SessionId("retention-4")
    // Ten messages of history first, written under a cap that does not trim.
    val history =
      Session(
        id,
        config(
          ScriptedModelAdapter(callThenTextSteps(2, "h") + ScriptedModelAdapter.text("hi there")),
          tool,
          store,
          cap = 200,
        ),
      )
    repeat(3) { assertIs<RunResult.Completed>(history.send("turn $it")) }
    assertEquals(10, persisted(store, id).transcript.size)

    val session =
      Session(
        id,
        config(
          ScriptedModelAdapter(
            listOf(
              ScriptedModelAdapter.call("echo", echoArgs("w"), id = "pending"),
              ScriptedModelAdapter.text("written"),
            )
          ),
          tool,
          store,
          cap = 4,
          policy = confirmEverything,
        ),
      )
    val awaiting = assertIs<RunResult.AwaitingConfirmation>(session.send("please write"))
    assertEquals("pending", awaiting.pending.actionId.value)

    val paused = persisted(store, id)
    val pendingGroup =
      assertNotNull(
        transcriptGroups(paused.transcript).firstOrNull { group ->
          (group.messages.first() as? Message.Assistant)?.actions?.any {
            it.id.value == "pending"
          } == true
        },
        "the unanswered assistant call group must survive the cap",
      )
    assertTrue(pendingGroup.protected, "the unanswered call group must be protected")
    assertPaired(paused.transcript)
    assertTrue(
      paused.transcript.size <= 4 + protectedMessages(paused),
      "transcript ${paused.transcript.size} exceeds cap 4 by more than its protected content " +
        "(${protectedMessages(paused)})",
    )

    assertIs<RunResult.Completed>(
      session.resume(ConfirmationDecision.Approve(awaiting.pending.actionKey))
    )
    val done = persisted(store, id)
    assertPaired(done.transcript)
    assertEquals(0, protectedMessages(done), "nothing stays protected once the call is answered")
    assertTrue(done.transcript.size <= 4)
    assertEquals(3, tool.invocationCount)
  }

  // ---- 5: an uncertain WRITE is protected until resolved -------------------------------------

  @Test
  fun uncertainWriteIsProtectedUntilResolved() = runTest {
    val store = InMemorySessionStore()
    val id = SessionId("retention-5")
    val readTool = echoTool()
    val history =
      Session(id, config(ScriptedModelAdapter(callThenTextSteps(2, "h")), readTool, store, 200))
    repeat(2) { assertIs<RunResult.Completed>(history.send("turn $it")) }
    assertEquals(8, persisted(store, id).transcript.size)

    val writeTool =
      echoTool(kind = ToolKind.WRITE) { _, _ -> raise(ToolFailure.Uncertain("network timeout")) }
    val session =
      Session(
        id,
        config(
          ScriptedModelAdapter(
            listOf(
              ScriptedModelAdapter.call("echo", echoArgs("w"), id = "uncertain"),
              ScriptedModelAdapter.text("done"),
              ScriptedModelAdapter.text("ok"),
            )
          ),
          writeTool,
          store,
          cap = 4,
        ),
      )
    val recovery = assertIs<RunResult.RecoveryRequired>(session.send("please write"))
    assertEquals("uncertain", recovery.action.actionId.value)

    val paused = persisted(store, id)
    assertPaired(paused.transcript)
    assertTrue(
      paused.transcript.any {
        it is Message.Assistant && it.actions.any { a -> a.id == recovery.action.actionId }
      },
      "the uncertain call must be retained",
    )
    assertTrue(protectedMessages(paused) > 0, "the uncertain call group must be protected")
    assertTrue(paused.transcript.size <= 4 + protectedMessages(paused))

    assertIs<RunResult.Completed>(
      session.recover(recovery.action.key, RecoveryResolution.DidNotHappen("no write happened"))
    )
    val resolved = persisted(store, id)
    assertPaired(resolved.transcript)
    assertEquals(0, protectedMessages(resolved), "the resolved group is no longer protected")

    // Now droppable like any other resolved group: the next turn trims it away.
    assertIs<RunResult.Completed>(session.send("more"))
    val trimmed = persisted(store, id)
    assertTrue(trimmed.transcript.size <= 4)
    assertPaired(trimmed.transcript)
    assertTrue(
      trimmed.transcript.none {
        it is Message.Assistant && it.actions.any { a -> a.id == recovery.action.actionId }
      },
      "the resolved call group must be droppable once answered",
    )
  }

  // ---- 6: cancellation preserves pairing -----------------------------------------------------

  @Test
  fun cancellationPreservesPairing() = runTest {
    val store = InMemorySessionStore()
    val id = SessionId("retention-6")
    val plainTool = echoTool()
    val history =
      Session(id, config(ScriptedModelAdapter(callThenTextSteps(2, "h")), plainTool, store, 200))
    repeat(2) { assertIs<RunResult.Completed>(history.send("turn $it")) }

    val barrierTool = BarrierTool(echoTool())
    val session =
      Session(
        id,
        config(
          ScriptedModelAdapter(
            listOf(
              ScriptedModelAdapter.call("echo", echoArgs("c"), id = "cancelled"),
              ScriptedModelAdapter.text("done"),
            )
          ),
          barrierTool,
          store,
          cap = 4,
        ),
      )

    val job = launch { session.send("go") }
    barrierTool.beforeExecute.arrived.await()
    job.cancel()
    barrierTool.beforeExecute.release()
    job.join()

    val cancelled = persisted(store, id)
    assertPaired(cancelled.transcript)
    assertTrue(cancelled.transcript.size <= 4 + protectedMessages(cancelled))

    val reopened =
      Session(id, config(ScriptedModelAdapter(emptyList()), echoTool(), store, cap = 4))
    val snapshot = assertNotNull(reopened.open().getOrNull())
    assertPaired(snapshot.state.transcript)
    assertEquals(snapshot.state, persisted(store, id))
    assertTrue(snapshot.state.transcript.size <= 4 + protectedMessages(snapshot.state))
  }

  // ---- 7/8: the counter is incremented exactly once across a store fault ---------------------

  /**
   * The scenario both fault tests replay: one turn that exactly fills the cap, then a second turn
   * whose very first compare-and-set (appending the user message) is the first write that has to
   * trim. Returns the probe run's write history so a test can locate that write by index.
   */
  private suspend fun probeRun(id: SessionId): FaultInjectingSessionStore {
    val store = FaultInjectingSessionStore(InMemorySessionStore())
    val tool = echoTool()
    val session =
      Session(id, config(ScriptedModelAdapter(callThenTextSteps(2, "p")), tool, store, cap = 4))
    assertIs<RunResult.Completed>(session.send("first"))
    assertEquals(0, persisted(store, id).droppedMessages, "turn one must fit inside the cap")
    assertIs<RunResult.Completed>(session.send("second"))
    return store
  }

  private fun firstTrimmingWrite(store: FaultInjectingSessionStore): Int {
    val index = store.history.indexOfFirst { it.droppedMessages > 0 }
    assertTrue(index >= 0, "the probe run never trimmed; the scenario proves nothing")
    return index + 1 // history is 0-based, failBefore/AfterWrite are 1-based write indices
  }

  @Test
  fun failedCasThenRetryCountsOnce() = runTest {
    val id = SessionId("retention-7")
    val probe = probeRun(id)
    val expected = persisted(probe, id).droppedMessages
    val faultIndex = firstTrimmingWrite(probe)
    assertTrue(expected > 0, "the no-fault run must actually drop something")

    val delegate = InMemorySessionStore()
    val faulted = FaultInjectingSessionStore(delegate)
    faulted.failBeforeWrite = faultIndex
    val tool = echoTool()
    val session =
      Session(id, config(ScriptedModelAdapter(callThenTextSteps(2, "p")), tool, faulted, cap = 4))
    assertIs<RunResult.Completed>(session.send("first"))
    val failed = assertIs<RunResult.Failed>(session.send("second"))
    assertEquals(FailureCodes.STORE_ERROR, failed.failure.code)
    assertEquals(
      0,
      persisted(delegate, id).droppedMessages,
      "the trimming write never reached the store",
    )

    // Retry the same turn from the reloaded state through a fresh session over the durable store.
    val retry =
      Session(id, config(ScriptedModelAdapter(callThenTextSteps(1, "p1")), tool, delegate, cap = 4))
    assertIs<RunResult.Completed>(retry.send("second"))

    val state = persisted(delegate, id)
    assertEquals(expected, state.droppedMessages, "a failed CAS must not double-count")
    assertPaired(state.transcript)
    assertTrue(state.transcript.size <= 4)
  }

  @Test
  fun lostAckThenReloadCountsOnce() = runTest {
    val id = SessionId("retention-8")
    val probe = probeRun(id)
    val faultIndex = firstTrimmingWrite(probe)
    val atTrimmingWrite = probe.history[faultIndex - 1].droppedMessages
    assertTrue(atTrimmingWrite > 0, "the faulted write must be one that drops something")

    val delegate = InMemorySessionStore()
    val faulted = FaultInjectingSessionStore(delegate)
    faulted.failAfterWrite = faultIndex
    val tool = echoTool()
    val session =
      Session(id, config(ScriptedModelAdapter(callThenTextSteps(2, "p")), tool, faulted, cap = 4))
    assertIs<RunResult.Completed>(session.send("first"))
    val failed = assertIs<RunResult.Failed>(session.send("second"))
    assertEquals(FailureCodes.STORE_ERROR, failed.failure.code)
    // The write itself landed: the acknowledgement, not the write, was lost.
    assertEquals(atTrimmingWrite, persisted(delegate, id).droppedMessages)

    val reopened = Session(id, config(ScriptedModelAdapter(emptyList()), tool, delegate, cap = 4))
    val snapshot = assertNotNull(reopened.open().getOrNull())

    assertEquals(
      atTrimmingWrite,
      snapshot.state.droppedMessages,
      "reloading an acknowledged write must not count its dropped messages again",
    )
    assertEquals(atTrimmingWrite, persisted(delegate, id).droppedMessages)
    assertPaired(snapshot.state.transcript)
  }

  // ---- 9: no persisted state exceeds the cap except by protection ----------------------------

  @Test
  fun noPersistedStateExceedsCapExceptByProtection() = runTest {
    val store = FaultInjectingSessionStore(InMemorySessionStore())
    val tool = echoTool(kind = ToolKind.WRITE)
    val id = SessionId("retention-9")
    val steps =
      (0 until 3).flatMap {
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("w$it"), id = "w$it"),
          ScriptedModelAdapter.text("done $it"),
        )
      }
    val session =
      Session(
        id,
        config(ScriptedModelAdapter(steps), tool, store, cap = 4, policy = confirmEverything),
      )

    repeat(3) {
      val awaiting = assertIs<RunResult.AwaitingConfirmation>(session.send("turn $it"))
      assertIs<RunResult.Completed>(
        session.resume(ConfirmationDecision.Approve(awaiting.pending.actionKey))
      )
    }

    assertTrue(store.history.size > 10, "expected many persisted states, got ${store.history.size}")
    for ((index, state) in store.history.withIndex()) {
      assertPaired(state.transcript)
      assertTrue(
        state.transcript.size <= 4 + protectedMessages(state),
        "persisted state #$index has ${state.transcript.size} messages, cap 4 plus " +
          "${protectedMessages(state)} protected",
      )
    }
  }

  // ---- 10: a repeated provider id protects the later call, not the earlier one ---------------

  @Test
  fun repeatedProviderIdAcrossRunsKeepsLaterCallProtected() = runTest {
    val tool = echoTool(kind = ToolKind.WRITE)
    val store = InMemorySessionStore()
    val id = SessionId("retention-10")

    val sessionA =
      Session(
        id,
        config(
          ScriptedModelAdapter(
            listOf(
              ScriptedModelAdapter.call("echo", echoArgs("A"), id = "x"),
              ScriptedModelAdapter.text("done A"),
            )
          ),
          tool,
          store,
          cap = 4,
          policy = confirmEverything,
        ),
      )
    val awaitingA = assertIs<RunResult.AwaitingConfirmation>(sessionA.send("hi"))
    assertIs<RunResult.Completed>(
      sessionA.resume(ConfirmationDecision.Approve(awaitingA.pending.actionKey))
    )

    val sessionB =
      Session(
        id,
        config(
          ScriptedModelAdapter(
            listOf(
              ScriptedModelAdapter.call("echo", echoArgs("B"), id = "x"),
              ScriptedModelAdapter.text("done B"),
            )
          ),
          tool,
          store,
          cap = 4,
          policy = confirmEverything,
        ),
      )
    val awaitingB = assertIs<RunResult.AwaitingConfirmation>(sessionB.send("again"))
    assertEquals("x", awaitingB.pending.actionId.value)

    val paused = persisted(store, id)
    assertPaired(paused.transcript)
    val callsForX =
      paused.transcript.filterIsInstance<Message.Assistant>().filter { message ->
        message.actions.any { it.id.value == "x" }
      }
    assertEquals(1, callsForX.size, "only run B's call for id x may remain")
    assertTrue(
      paused.transcript.filterIsInstance<Message.ToolResult>().none { it.actionId.value == "x" },
      "run A's result for id x must have been dropped with run A's call",
    )
    val protectedGroups = transcriptGroups(paused.transcript).filter { it.protected }
    assertEquals(1, protectedGroups.size)
    assertEquals(callsForX.single(), protectedGroups.single().messages.first())

    assertIs<RunResult.Completed>(
      sessionB.resume(ConfirmationDecision.Approve(awaitingB.pending.actionKey))
    )
    assertEquals(2, tool.invocationCount)
    assertPaired(persisted(store, id).transcript)
  }

  // ---- 11: a reconciled historical write is paired once, inside its own group -----------------

  /**
   * The non-tail orphan: an `Uncertain` WRITE aborted out of by `recover(Abort)`, left unpaired in
   * the transcript while more turns pile up behind it, then resolved by `reconcile()` (which never
   * touches the transcript). The next run's normalisation must pair it *inside its own group* - a
   * result appended at the tail would be ownerless, leaving the call unanswered, its group
   * protected forever, and every later normalisation appending yet another result.
   */
  @Test
  fun reconciledHistoricalWriteIsPairedOnceAndBecomesDroppable() = runTest {
    val store = InMemorySessionStore()
    val id = SessionId("retention-11")
    val tool =
      echoTool(kind = ToolKind.WRITE) { input, _ ->
        if (input.text == "w") raise(ToolFailure.Uncertain("network timeout"))
        EchoOutput(input.text)
      }
    val reads = (1..5).flatMap { callThenTextSteps(1, "r$it") }
    val session =
      Session(
        id,
        config(
          ScriptedModelAdapter(
            listOf(ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1")) + reads
          ),
          tool,
          store,
          cap = 200,
        ),
      )

    val recovery = assertIs<RunResult.RecoveryRequired>(session.send("write it"))
    assertEquals("w1", recovery.action.actionId.value)
    val aborted =
      assertIs<RunResult.Failed>(session.recover(recovery.action.key, RecoveryResolution.Abort))
    assertEquals(FailureCodes.RECOVERY_ABORTED, aborted.failure.code)

    // Two more turns pile up behind the unpaired call, so it is no longer at the tail.
    repeat(2) { assertIs<RunResult.Completed>(session.send("read $it")) }
    val piled = persisted(store, id)
    assertEquals(
      1,
      transcriptGroups(piled.transcript).count { it.protected },
      "the unresolved write's group is the only protected one while it is a barrier",
    )

    // The host verifies the write did commit; reconcile resolves the record only.
    val reconciled =
      session
        .reconcile(recovery.action.key, RecoveryResolution.Succeeded(echoArgs("w")))
        .getOrNull()
    assertNotNull(reconciled, "reconcile must succeed on the archived Uncertain record")

    assertIs<RunResult.Completed>(session.send("read after reconcile"))
    val paired = persisted(store, id)
    val callIndex =
      paired.transcript.indexOfFirst {
        it is Message.Assistant && it.actions.any { a -> a.id.value == "w1" }
      }
    assertTrue(callIndex >= 0, "the write's assistant call must still be retained")
    val next = assertIs<Message.ToolResult>(paired.transcript[callIndex + 1])
    assertEquals("w1", next.actionId.value, "the paired result must sit inside its own group")
    assertEquals(1, resultsFor(paired.transcript, "w1"), "exactly one result for the write")
    assertEquals(
      ErrorCodes.INTERRUPTED,
      assertIs<ToolOutcome.Failure>(next.outcome).code,
      "the runtime never infers the orphan's outcome from the reconciled record (R-58)",
    )
    assertPaired(paired.transcript)
    assertEquals(0, protectedMessages(paired), "the reconciled call's group is no longer protected")

    // Two further turns must not append another result for the same action id.
    repeat(2) { assertIs<RunResult.Completed>(session.send("later $it")) }
    val later = persisted(store, id)
    assertEquals(1, resultsFor(later.transcript, "w1"), "re-pairing must never repeat")
    assertPaired(later.transcript)
    assertEquals(0, protectedMessages(later))

    // The committed outcome reaches the model the ordinary way: the model retries the same write
    // and operation-key dedupe answers it from the reconciled record without re-running the tool.
    val invocationsBeforeRetry = tool.invocationCount
    val recorder = EventRecorder()
    val retrySession =
      Session(
        id,
        config(
          ScriptedModelAdapter(
            listOf(
              ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w9"),
              ScriptedModelAdapter.text("retried"),
            )
          ),
          tool,
          store,
          cap = 200,
        ),
      )
    assertIs<RunResult.Completed>(retrySession.send("retry the write", recorder))
    val dedup = recorder.ofType<RunEvent.ActionDeduplicated>().single()
    assertEquals("w9", dedup.actionId.value)
    assertEquals("w1", dedup.originalActionId.value)
    assertEquals(
      invocationsBeforeRetry,
      tool.invocationCount,
      "the retry must be deduplicated, never re-executed",
    )
    val retried = persisted(store, id)
    val retryOutcome =
      retried.transcript.filterIsInstance<Message.ToolResult>().single { it.actionId.value == "w9" }
    assertEquals(
      ToolOutcome.Success(echoArgs("w")),
      retryOutcome.outcome,
      "the retry carries the committed outcome the host reconciled",
    )
    assertEquals(1, resultsFor(retried.transcript, "w1"), "still exactly one result for w1")
    assertPaired(retried.transcript)

    // Unprotected at last: a small cap drops the old group like any other resolved one.
    val trimmed =
      Session(
        id,
        config(ScriptedModelAdapter(callThenTextSteps(1, "t")), tool, store, cap = 4),
      )
    assertIs<RunResult.Completed>(trimmed.send("trim me"))
    val small = persisted(store, id)
    assertTrue(small.transcript.size <= 4, "transcript ${small.transcript.size} exceeds cap 4")
    assertEquals(0, resultsFor(small.transcript, "w1"))
    assertTrue(
      small.transcript.none {
        it is Message.Assistant && it.actions.any { a -> a.id.value == "w1" }
      },
      "the reconciled call group must be droppable once paired",
    )
    assertPaired(small.transcript)
  }

  @Test
  fun trimmedAnsweredOccurrenceDoesNotLendItsOutcomeToARepeatedOrphan() = runTest {
    // The reviewer's residual case, settled by R-58: run A's answered call is trimmed away while
    // its committed record survives in completedActions, then a new run reuses the same provider
    // id, tool and arguments and crashes in GENERATING before any record exists. No transcript-side
    // accounting can prove the record belongs to the new call, so the orphan is interrupted; the
    // committed outcome reaches the model only through dedupe, on a retry.
    val store = InMemorySessionStore()
    val id = SessionId("retention-12")
    val tool = echoTool(kind = ToolKind.WRITE)

    // Run A: the write executes and is answered in its own group.
    val runA =
      Session(
        id,
        config(
          ScriptedModelAdapter(
            listOf(
              ScriptedModelAdapter.call("echo", echoArgs("a"), id = "x"),
              ScriptedModelAdapter.text("done"),
            )
          ),
          tool,
          store,
          cap = 4,
        ),
      )
    assertIs<RunResult.Completed>(runA.send("write it"))
    assertEquals(1, tool.invocationCount)
    val committedOutcome =
      persisted(store, id).transcript.filterIsInstance<Message.ToolResult>().single().outcome
    assertIs<ToolOutcome.Success>(committedOutcome)

    // A text-only turn under the small cap trims run A's whole group away; its ActionRecord stays.
    val trimming =
      Session(
        id,
        config(
          ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("nothing to do"))),
          tool,
          store,
          cap = 4,
        ),
      )
    assertIs<RunResult.Completed>(trimming.send("just chat"))
    val trimmed = persisted(store, id)
    assertTrue(
      trimmed.transcript.none {
        it is Message.Assistant && it.actions.any { a -> a.id.value == "x" }
      },
      "run A's answered occurrence must be trimmed for this regression to mean anything",
    )
    assertTrue(
      trimmed.completedActions.any { it.actionId.value == "x" && it.committed },
      "run A's committed record must survive the trim",
    )

    // Model the crash: a new assistant call reusing id "x" (same tool, same arguments) persisted in
    // GENERATING with no ActionRecord of its own.
    val crashed =
      trimmed.copy(
        transcript =
          trimmed.transcript +
            listOf(
              Message.User("write it again"),
              Message.Assistant(
                "calling",
                listOf(ActionRequest(ActionId("x"), "echo", echoArgs("a"))),
              ),
            ),
        activeRun =
          RunState(
            runId = RunId("crashed"),
            phase = RunPhase.GENERATING,
            budgets = Budgets(maxTurns = 60, maxToolCalls = 60),
            usage = BudgetUsage(turns = 1),
            turn = 1,
          ),
      )
    val revision = assertNotNull(either { store.load(id) }.getOrNull()).revision
    either { store.compareAndSet(id, revision, crashed) }.getOrNull()
      ?: throw AssertionError("could not persist the crashed state")

    // Reopen: the orphan is paired with an interrupted result, never run A's success.
    val recorder = EventRecorder()
    val reopened =
      Session(
        id,
        config(
          ScriptedModelAdapter(
            listOf(
              ScriptedModelAdapter.call("echo", echoArgs("a"), id = "x2"),
              ScriptedModelAdapter.text("retried"),
            )
          ),
          tool,
          store,
          cap = 200,
        ),
      )
    assertIs<RunResult.Completed>(reopened.send("retry the write", recorder))
    val after = persisted(store, id)
    val orphanResult =
      after.transcript.filterIsInstance<Message.ToolResult>().single { it.actionId.value == "x" }
    assertEquals(
      ErrorCodes.INTERRUPTED,
      assertIs<ToolOutcome.Failure>(orphanResult.outcome).code,
      "the trimmed occurrence's record must never be lent to the repeated call",
    )

    // The retry gets the committed outcome through dedupe, and the tool never runs a second time.
    val dedup = recorder.ofType<RunEvent.ActionDeduplicated>().single()
    assertEquals("x2", dedup.actionId.value)
    val retryOutcome =
      after.transcript.filterIsInstance<Message.ToolResult>().single { it.actionId.value == "x2" }
    assertEquals(committedOutcome, retryOutcome.outcome)
    assertEquals(1, tool.invocationCount, "the write must execute exactly once in this test")
    assertPaired(after.transcript)
  }

  private fun resultsFor(transcript: List<Message>, actionId: String): Int =
    transcript.filterIsInstance<Message.ToolResult>().count { it.actionId.value == actionId }
}
