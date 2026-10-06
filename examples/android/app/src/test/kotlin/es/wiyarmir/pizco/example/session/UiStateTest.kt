package es.wiyarmir.pizco.example.session

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.example.config.AdapterHandle
import es.wiyarmir.pizco.example.config.DefaultAdapterFactory
import es.wiyarmir.pizco.example.config.NoModelAdapter
import es.wiyarmir.pizco.example.domain.AddItemInput
import es.wiyarmir.pizco.example.domain.AddItemTool
import es.wiyarmir.pizco.example.domain.Item
import es.wiyarmir.pizco.example.domain.ListItemsTool
import es.wiyarmir.pizco.example.domain.NoInput
import es.wiyarmir.pizco.example.domain.ShoppingList
import es.wiyarmir.pizco.example.domain.ToolHooks
import es.wiyarmir.pizco.example.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.example.testing.ScriptedStep
import es.wiyarmir.pizco.example.testing.StoredSessions
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.session.RunOutcome
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.RunState
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ToolRegistry
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.buildJsonObject

/** A WRITE tool that cannot tell whether it committed: the only way to reach RECOVERY_REQUIRED. */
private class UncertainTool : Tool<NoInput, String> {
  override val name: String = "flaky"
  override val version: Int = 1
  override val description: String = "Always uncertain."
  override val kind: ToolKind = ToolKind.WRITE
  override val inputSerializer: KSerializer<NoInput> = NoInput.serializer()
  override val outputSerializer: KSerializer<String> = String.serializer()
  override val inputSchema: Schema.Obj = Schema.Obj(properties = emptyMap(), required = emptySet())

  context(_: Raise<ToolFailure>)
  override suspend fun execute(input: NoInput, context: ToolContext): String =
    raise(ToolFailure.Uncertain("the write may or may not have landed"))
}

/**
 * `Dispatchers.Main.immediate` as Android has it: one thread, and no dispatch for a continuation
 * resumed on that thread, which then runs in place.
 */
private class ImmediateMain : MainCoroutineDispatcher(), AutoCloseable {
  private val executor = Executors.newSingleThreadExecutor { Thread(it, "immediate-main") }
  @Volatile private var thread: Thread? = null

  init {
    executor.submit { thread = Thread.currentThread() }.get()
  }

  override val immediate: MainCoroutineDispatcher
    get() = this

  override fun isDispatchNeeded(context: CoroutineContext): Boolean =
    Thread.currentThread() !== thread

  override fun dispatch(context: CoroutineContext, block: Runnable) {
    executor.execute(block)
  }

  override fun close() {
    executor.shutdownNow()
  }
}

/** [SessionUiState] as the screen sees it, derived from real runs. */
class UiStateTest {
  private val mainDispatcher = StandardTestDispatcher()
  private lateinit var dir: File

  @BeforeTest
  fun setUp() {
    Dispatchers.setMain(mainDispatcher)
    dir = File.createTempFile("pizco-ui", "").apply { delete() }.also { it.mkdirs() }
  }

  @AfterTest
  fun tearDown() {
    Dispatchers.resetMain()
    dir.deleteRecursively()
  }

  private fun TestScope.owner(
    adapter: ScriptedModelAdapter,
    hooks: ToolHooks = ToolHooks.NONE,
    toolsFactory: (ShoppingList, ToolHooks) -> ToolRegistry = ::shoppingTools,
  ): SessionOwner =
    SessionOwner(
      SessionOwner.Deps(
        storeDir = dir,
        adapterFactory = { AdapterHandle(adapter) {} },
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        toolHooks = hooks,
        toolsFactory = toolsFactory,
      )
    )

  /** Suspends the first `add_item` before it touches the repository, until released. */
  private class Gate : ToolHooks {
    val reached = CompletableDeferred<Unit>()
    val cancelled = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()

    override suspend fun beforeCommit(input: AddItemInput, context: ToolContext) {
      if (reached.isCompleted) return
      reached.complete(Unit)
      try {
        release.await()
      } catch (e: CancellationException) {
        cancelled.complete(Unit)
        throw e
      }
    }
  }

  /** A turn that adds one milk, then a turn that answers. */
  private fun gatedWriteScript(answer: String): ScriptedModelAdapter =
    ScriptedModelAdapter(
      listOf(
        ScriptedModelAdapter.respond(
          text = "",
          calls = listOf(ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1")),
        ),
        ScriptedModelAdapter.respond(answer),
      )
    )

  @Test
  fun streamedTextAccumulatesInOrderAndACompletedRunReturnsToIdle() =
    runTest(mainDispatcher) {
      val owner =
        owner(
          ScriptedModelAdapter(
            listOf(ScriptedModelAdapter.respond("hello", deltas = listOf("he", "ll", "o")))
          )
        )

      owner.send("say hello")
      owner.awaitIdle()
      advanceUntilIdle()

      val state = owner.state.value
      assertEquals("hello", state.streamedText)
      assertEquals(
        listOf("he", "ll", "o"),
        owner.recentEvents().filterIsInstance<RunEvent.TextDelta>().map { it.text },
      )
      assertEquals(Phase.Idle, state.phase)
      val lastRun = assertNotNull(state.lastRun)
      assertEquals(RunOutcome.COMPLETED, lastRun.outcome)
      assertNotNull(state.revision)
      owner.onCleared()
    }

  @Test
  fun anAwaitingConfirmationPhaseCarriesThePendingActionKey() =
    runTest(mainDispatcher) {
      val adapter =
        ScriptedModelAdapter(
          listOf(
            ScriptedModelAdapter.respond(
              text = "",
              calls = listOf(ScriptedModelAdapter.addItem("milk", 20, requestId = "req-1")),
            )
          )
        )
      val owner = owner(adapter)

      owner.send("add twenty milks")
      owner.awaitIdle()
      advanceUntilIdle()

      val phase = owner.state.value.phase
      assertIs<Phase.AwaitingConfirmation>(phase)
      assertEquals("add_item", phase.toolName)
      assertEquals(20, phase.quantity)
      assertEquals("Add 20 × milk?", phase.prompt)
      val required = owner.recentEvents().filterIsInstance<RunEvent.ConfirmationRequired>().single()
      assertEquals(required.pending.actionKey, phase.actionKey)
      // The policy paused before execution: nothing is in the repository.
      assertEquals(emptyList<Item>(), owner.state.value.items)
      owner.onCleared()
    }

  @Test
  fun aRecoveryRequiredPhaseCarriesTheActionKey() =
    runTest(mainDispatcher) {
      val adapter =
        ScriptedModelAdapter(
          listOf(
            ScriptedModelAdapter.respond(
              text = "",
              calls = listOf(ActionRequest(ActionId("a-1"), "flaky", buildJsonObject {})),
            )
          )
        )
      val owner =
        owner(adapter) { list, hooks ->
          ToolRegistry.build {
            add(AddItemTool(list, hooks))
            add(ListItemsTool(list))
            add(UncertainTool())
          }
        }

      owner.send("do the flaky thing")
      owner.awaitIdle()
      advanceUntilIdle()

      val phase = owner.state.value.phase
      assertIs<Phase.RecoveryRequired>(phase)
      assertEquals("flaky", phase.toolName)
      val started = owner.recentEvents().filterIsInstance<RunEvent.ActionStarted>().single()
      assertEquals(started.actionKey, phase.actionKey)
      owner.onCleared()
    }

  /**
   * A `send` refused with `invalid_resume` behind a barrier publishes its code and the barrier in
   * **one** state (R-242). The screen's `combine` collects the owner's control state on
   * `Main.immediate`, which resumes that collector in place, inside the operation's own write, and
   * `combine` then yields its next read to a later Main task. Every separate write of one
   * transition is therefore a state the screen publishes, and the correction trails it: a code
   * written apart from its phase was published as `invalid_resume` beside the operation's
   * `Running`, and a reader woken by the operation's completion — the consumer subset's items 5 and
   * 5b — read it before the correction ran. [ImmediateMain] is that dispatcher on the JVM, and the
   * reader below is woken exactly where the device's was.
   */
  @Test
  fun aRefusedSendPublishesItsCodeTogetherWithTheBarrierItLeavesInPlace() {
    val main = ImmediateMain()
    Dispatchers.setMain(main)
    try {
      val adapter =
        ScriptedModelAdapter(
          listOf(
            ScriptedModelAdapter.respond(
              text = "",
              calls = listOf(ActionRequest(ActionId("a-1"), "flaky", buildJsonObject {})),
            )
          )
        )
      val owner =
        SessionOwner(
          SessionOwner.Deps(
            storeDir = dir,
            adapterFactory = { AdapterHandle(adapter) {} },
            toolsFactory = { list, hooks ->
              ToolRegistry.build {
                add(AddItemTool(list, hooks))
                add(ListItemsTool(list))
                add(UncertainTool())
              }
            },
          )
        )
      runBlocking {
        owner.send("do the flaky thing")
        val barrier =
          withTimeout(10_000) {
            assertIs<Phase.RecoveryRequired>(
                owner.state.first { it.phase is Phase.RecoveryRequired }.phase
              )
              .actionKey
          }

        owner.send("do it again")
        // Woken on Main by the operation's own completion, before any later Main task runs.
        val settled =
          withContext(main) {
            withTimeout(10_000) { owner.awaitIdle() }
            owner.state.value
          }
        assertEquals(FailureCodes.INVALID_RESUME, settled.lastResultCode)
        assertEquals(barrier, assertIs<Phase.RecoveryRequired>(settled.phase).actionKey)
        withContext(main) { owner.onCleared() }
      }
    } finally {
      main.close()
    }
  }

  // -- The phase after a cancellation and after an open, derived from the snapshot
  // -----------------

  /**
   * Cancelling a WRITE checkpoints `RECOVERY_REQUIRED` in core; the screen offers Resolve in
   * [Phase.RecoveryRequired] alone, so reporting [Phase.Idle] here would strand the user behind a
   * barrier with no control to clear it. The phase comes from the authoritative snapshot instead.
   */
  @Test
  fun aCancelledWriteReportsRecoveryRequiredAndRecoverReturnsToIdle() =
    runTest(mainDispatcher) {
      val gate = Gate()
      val owner = owner(gatedWriteScript("nothing was committed"), hooks = gate)

      owner.send("add two milks")
      gate.reached.await()
      owner.cancel()
      gate.cancelled.await()
      advanceUntilIdle()

      // Durable first: this is what core wrote, and it is what the UI phase must agree with.
      val stored = assertNotNull(StoredSessions.read(dir, "default"))
      val run = assertNotNull(stored.activeRun)
      assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
      val barrier = assertNotNull(run.recoveryActionKey)

      val phase = owner.state.value.phase
      assertIs<Phase.RecoveryRequired>(phase)
      assertEquals(barrier, phase.actionKey)
      assertEquals("add_item", phase.toolName)

      owner.recover(phase.actionKey, RecoveryResolution.DidNotHappen("nothing was committed"))
      owner.awaitIdle()
      advanceUntilIdle()

      assertEquals(Phase.Idle, owner.state.value.phase)
      assertNull(assertNotNull(StoredSessions.read(dir, "default")).activeRun)
      owner.onCleared()
    }

  /**
   * The same barrier, seen by a session that did not run into it: `recreateSession()` and a fresh
   * owner both `open()` a store holding a paused run, and core's normalisation returns it untouched
   * (R-134). Either must come back paused rather than idle.
   */
  @Test
  fun openingOverAStoreHoldingAPausedRunReportsRecoveryRequired() =
    runTest(mainDispatcher) {
      val gate = Gate()
      val owner = owner(gatedWriteScript("done"), hooks = gate)

      owner.send("add two milks")
      gate.reached.await()
      owner.cancel()
      gate.cancelled.await()
      advanceUntilIdle()
      val barrier = assertIs<Phase.RecoveryRequired>(owner.state.value.phase).actionKey

      owner.recreateSession()
      owner.awaitIdle()
      advanceUntilIdle()

      val afterRecreate = owner.state.value.phase
      assertIs<Phase.RecoveryRequired>(afterRecreate)
      assertEquals(barrier, afterRecreate.actionKey)
      owner.onCleared()

      // A second owner over the same store: the paused run is reported by its very first open().
      val reopened = owner(ScriptedModelAdapter(emptyList()))
      advanceUntilIdle()
      val afterOpen = reopened.state.value.phase
      assertIs<Phase.RecoveryRequired>(afterOpen)
      assertEquals(barrier, afterOpen.actionKey)
      reopened.onCleared()
    }

  // -- The displayed answer -----------------------------------------------------------------------

  /** A model that streams nothing still has an answer: it arrives as the terminal text. */
  @Test
  fun aCompletedRunWithoutDeltasDisplaysTheTerminalText() =
    runTest(mainDispatcher) {
      val owner = owner(ScriptedModelAdapter(listOf(ScriptedModelAdapter.respond("all done"))))

      owner.send("anything")
      owner.awaitIdle()
      advanceUntilIdle()

      val state = owner.state.value
      assertEquals("", state.streamedText)
      assertEquals("all done", state.terminalText)
      assertEquals("all done", displayAnswer(state.streamedText, state.terminalText))
      assertTrue(
        owner.recentEvents().filterIsInstance<RunEvent.TextDelta>().isEmpty(),
        "the scripted turn streamed no delta",
      )
      owner.onCleared()
    }

  /** The same rule for a run that ends by asking the user: the question is the terminal text. */
  @Test
  fun anAwaitingInputRunDisplaysTheQuestion() =
    runTest(mainDispatcher) {
      val owner =
        owner(
          ScriptedModelAdapter(
            listOf(
              ScriptedStep.Respond(
                ModelResponse(text = "Which shop?", finishReason = FinishReason.ASK_USER)
              )
            )
          )
        )

      owner.send("add something")
      owner.awaitIdle()
      advanceUntilIdle()

      val state = owner.state.value
      assertEquals("Which shop?", state.terminalText)
      assertEquals("", state.streamedText)
      assertEquals(Phase.AwaitingInput("Which shop?"), state.phase)
      assertEquals(RunOutcome.AWAITING_INPUT, assertNotNull(state.lastRun).outcome)
      owner.onCleared()
    }

  /**
   * The finding R-149 was taken for: a run that streams a preamble and *then* asks. The question is
   * not an empty display to fill, and merging it into the accumulation would have discarded it — so
   * the screen must be able to draw both, and the phase must say the app is waiting for an answer.
   */
  @Test
  fun aQuestionAfterAStreamedPreambleIsKeptBesideTheStreamedText() =
    runTest(mainDispatcher) {
      val owner =
        owner(
          ScriptedModelAdapter(
            listOf(
              ScriptedStep.Respond(
                ModelResponse(text = "Which shop?", finishReason = FinishReason.ASK_USER),
                deltas = listOf("I need one more detail."),
              )
            )
          )
        )

      owner.send("add something")
      owner.awaitIdle()
      advanceUntilIdle()

      val state = owner.state.value
      assertEquals(Phase.AwaitingInput("Which shop?"), state.phase)
      assertEquals("Which shop?", state.terminalText)
      assertEquals("I need one more detail.", state.streamedText)
      assertEquals("Which shop?", displayAnswer(state.streamedText, state.terminalText))
      owner.onCleared()
    }

  /**
   * The other half of the same finding: a preamble streamed in the first turn, a tool call, and a
   * final answer the model did not stream. The accumulation belongs to the whole operation, so it
   * still holds the preamble when the answer arrives.
   */
  @Test
  fun aNonStreamedFinalAnswerAfterAStreamedPreambleIsKeptBesideIt() =
    runTest(mainDispatcher) {
      val owner =
        owner(
          ScriptedModelAdapter(
            listOf(
              ScriptedModelAdapter.respond(
                text = "",
                calls = listOf(ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1")),
                deltas = listOf("Let me add that. "),
              ),
              ScriptedModelAdapter.respond("Added milk"),
            )
          )
        )

      owner.send("add two milks")
      owner.awaitIdle()
      advanceUntilIdle()

      val state = owner.state.value
      assertEquals("Added milk", state.terminalText)
      assertEquals("Let me add that. ", state.streamedText)
      assertEquals("Added milk", displayAnswer(state.streamedText, state.terminalText))
      // The tool ran: the answer above is about an addition that actually happened.
      assertEquals(listOf(Item("milk", 2)), state.items)
      owner.onCleared()
    }

  /**
   * A fully streamed answer: the terminal text repeats the accumulation, and the screen shows it
   * once. [displayAnswer] is what decides that, and the instrumented no-model item asserts the same
   * rule against the real composition.
   */
  @Test
  fun aFullyStreamedAnswerIsShownOnceAndNotDuplicatedByTheTerminalText() =
    runTest(mainDispatcher) {
      val owner =
        owner(
          ScriptedModelAdapter(
            listOf(ScriptedModelAdapter.respond("hello", deltas = listOf("he", "llo")))
          )
        )

      owner.send("say hello")
      owner.awaitIdle()
      advanceUntilIdle()

      val state = owner.state.value
      assertEquals("hello", state.streamedText)
      assertEquals("hello", state.terminalText)
      assertNull(
        displayAnswer(state.streamedText, state.terminalText),
        "the answer block is hidden when the streamed transcript already holds the answer",
      )
      owner.onCleared()
    }

  /** The app with no configuration at all: the no-model instructions reach the screen. */
  @Test
  fun theUnconfiguredAppDisplaysTheNoModelMessage() =
    runTest(mainDispatcher) {
      val owner =
        SessionOwner(
          SessionOwner.Deps(
            storeDir = dir,
            adapterFactory = DefaultAdapterFactory,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
          )
        )

      owner.send("add milk")
      owner.awaitIdle()
      advanceUntilIdle()

      assertEquals(NoModelAdapter.MESSAGE, owner.state.value.terminalText)
      assertEquals("", owner.state.value.streamedText, "the no-model adapter streams nothing")
      assertEquals("no-model", owner.state.value.adapterIdentity)
      assertEquals(Phase.Idle, owner.state.value.phase, "the unconfigured app completes its turn")
      owner.onCleared()
    }

  /**
   * A run paused at a recovery barrier that names no unresolved action is a state the app cannot
   * act on: there is no key to offer Resolve for. It must say so rather than report [Phase.Idle],
   * which would hide a store core still refuses to run against.
   */
  @Test
  fun aRecoveryBarrierNamingNoActionIsReportedAsAFailureNotIdle() =
    runTest(mainDispatcher) {
      val state =
        SessionState(
          sessionId = SessionId("default"),
          modelId = "scripted",
          activeRun =
            RunState(
              runId = RunId("run-1"),
              phase = RunPhase.RECOVERY_REQUIRED,
              budgets = Budgets(),
              usage = BudgetUsage(),
              turn = 1,
            ),
        )
      dir.resolve("sessions").mkdirs()
      dir
        .resolve("sessions/default.json")
        .writeText(
          """{"revision":1,"state":${PizcoJson.encodeToString(SessionState.serializer(), state)}}"""
        )

      val owner = owner(ScriptedModelAdapter(emptyList()))
      advanceUntilIdle()

      val phase = owner.state.value.phase
      assertIs<Phase.Failed>(phase)
      assertEquals("recovery_state_mismatch", phase.code)
      owner.onCleared()
    }

  /**
   * The other branch of the same derivation: a store holding a pending confirmation comes back
   * awaiting it, so Approve and Reject are offered by a session that did not itself request it.
   */
  @Test
  fun openingOverAStoreHoldingAPendingConfirmationReportsAwaitingConfirmation() =
    runTest(mainDispatcher) {
      val owner =
        owner(
          ScriptedModelAdapter(
            listOf(
              ScriptedModelAdapter.respond(
                text = "",
                calls = listOf(ScriptedModelAdapter.addItem("milk", 20, requestId = "req-1")),
              )
            )
          )
        )
      owner.send("add twenty milks")
      owner.awaitIdle()
      advanceUntilIdle()
      val paused = assertIs<Phase.AwaitingConfirmation>(owner.state.value.phase)
      owner.onCleared()

      val reopened = owner(ScriptedModelAdapter(emptyList()))
      advanceUntilIdle()

      val phase = reopened.state.value.phase
      assertIs<Phase.AwaitingConfirmation>(phase)
      assertEquals(paused.actionKey, phase.actionKey)
      assertEquals("add_item", phase.toolName)
      assertEquals(20, phase.quantity)
      assertEquals("Add 20 × milk?", phase.prompt)
      reopened.onCleared()
    }
}
