package es.wiyarmir.pizco.example.session

import arrow.core.raise.Raise
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.example.config.AdapterConfig
import es.wiyarmir.pizco.example.config.AdapterFactory
import es.wiyarmir.pizco.example.config.AdapterHandle
import es.wiyarmir.pizco.example.config.DefaultAdapterFactory
import es.wiyarmir.pizco.example.config.HttpConfig
import es.wiyarmir.pizco.example.domain.AddItemInput
import es.wiyarmir.pizco.example.domain.Item
import es.wiyarmir.pizco.example.domain.ToolHooks
import es.wiyarmir.pizco.example.store.FileSessionStore
import es.wiyarmir.pizco.example.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.example.testing.StoredSessions
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.RunOutcome
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import es.wiyarmir.pizco.tool.ToolContext
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext

/**
 * The admission slot, driven through a real [es.wiyarmir.pizco.runtime.Session] with the shared
 * scripted adapter and a gated [ToolHooks], so the assertions are about what core saw, not about
 * what the ViewModel says it did.
 */
class SessionOwnerAdmissionTest {
  private val mainDispatcher = StandardTestDispatcher()
  private lateinit var dir: File

  @BeforeTest
  fun setUp() {
    Dispatchers.setMain(mainDispatcher)
    dir = File.createTempFile("pizco-owner", "").apply { delete() }.also { it.mkdirs() }
  }

  @AfterTest
  fun tearDown() {
    Dispatchers.resetMain()
    dir.deleteRecursively()
  }

  /**
   * Suspends the first `add_item` until released — before it touches the repository by default, or
   * after the commit when [afterCommit] is set, which is the other half of R-133's two cases.
   */
  private class Gate(private val afterCommit: Boolean = false) : ToolHooks {
    val reached = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val cancelled = CompletableDeferred<Unit>()

    override suspend fun beforeCommit(input: AddItemInput, context: ToolContext) {
      if (!afterCommit) park()
    }

    override suspend fun afterCommit(input: AddItemInput, context: ToolContext) {
      if (afterCommit) park()
    }

    private suspend fun park() {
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

  /** Counts [load] calls so a test can prove core was never reached. */
  private class CountingStore(private val delegate: SessionStore) : SessionStore by delegate {
    val loads = AtomicInteger(0)

    context(_: Raise<StoreFailure>)
    override suspend fun load(id: SessionId): Versioned<SessionState>? {
      loads.incrementAndGet()
      return delegate.load(id)
    }
  }

  /**
   * Suspends the **first** [load] until released. That is the window in which the ViewModel's
   * initial `open()` owns core's run lock, and it is the window R-119 is about: `withRunLock` does
   * not queue, so a `send` that reaches core inside it comes back `RunResult.Busy`.
   */
  private class BlockingLoadStore(private val delegate: SessionStore) : SessionStore by delegate {
    val loadStarted = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    private val first = AtomicBoolean(true)

    context(_: Raise<StoreFailure>)
    override suspend fun load(id: SessionId): Versioned<SessionState>? {
      // Parked before delegating, so the real store's own Mutex is not held while we wait.
      if (first.compareAndSet(true, false)) {
        loadStarted.complete(Unit)
        release.await()
      }
      return delegate.load(id)
    }
  }

  private fun TestScope.owner(
    adapter: ScriptedModelAdapter,
    hooks: ToolHooks = ToolHooks.NONE,
    storeFactory: (File, kotlinx.coroutines.CoroutineDispatcher) -> SessionStore =
      ::FileSessionStore,
    onClose: () -> Unit = {},
  ): SessionOwner =
    SessionOwner(
      SessionOwner.Deps(
        storeDir = dir,
        adapterFactory = { AdapterHandle(adapter) { onClose() } },
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        toolHooks = hooks,
        storeFactory = storeFactory,
      )
    )

  /** Adds one milk, then answers; [turns] more answer-only turns for follow-up sends. */
  private fun script(turns: Int = 0): ScriptedModelAdapter =
    ScriptedModelAdapter(
      listOf(
        ScriptedModelAdapter.respond(
          text = "",
          calls = listOf(ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1")),
        ),
        ScriptedModelAdapter.respond("added milk"),
      ) + List(turns) { ScriptedModelAdapter.respond("nothing to do") }
    )

  @Test
  fun aSecondOperationIsRefusedWhileOneHoldsTheSlotAndNeverReachesCore() =
    runTest(mainDispatcher) {
      val gate = Gate()
      val adapter = script()
      val owner = owner(adapter, hooks = gate)

      assertEquals(OperationStart.Started, owner.send("add milk"))
      gate.reached.await()

      assertEquals(OperationStart.Refused(RefusalReason.Busy), owner.send("add bread"))
      assertEquals(OperationStart.Refused(RefusalReason.Busy), owner.recreateSession())
      // The refused calls did not open a second turn on the adapter: the first send's single
      // request is all core has issued.
      assertEquals(1, adapter.requests.size)

      gate.release.complete(Unit)
      owner.awaitIdle()
      advanceUntilIdle()

      assertEquals(2, owner.state.value.busyRefusals)
      assertEquals("busy: another operation is already running", owner.state.value.lastRefusal)
      assertEquals(listOf("add_item:req-1"), owner.list.ledger.map { it.operationKey })
      owner.onCleared()
    }

  @Test
  fun cancelCancelsTheSlotJobOnlyAndTheScopeSurvives() =
    runTest(mainDispatcher) {
      val gate = Gate()
      val owner = owner(script(turns = 2), hooks = gate)

      assertEquals(OperationStart.Started, owner.send("add milk"))
      gate.reached.await()
      owner.cancel()
      gate.cancelled.await()

      assertTrue(owner.scopeIsActive, "cancel() must not touch the ViewModel scope")
      // The slot is free, so a further operation is admitted. Its *result* is core's business —
      // the cancelled WRITE left an unresolved barrier — but admission is the owner's.
      assertEquals(OperationStart.Started, owner.send("anything"))
      owner.awaitIdle()
      advanceUntilIdle()
      assertTrue(owner.scopeIsActive)
      owner.onCleared()
    }

  @Test
  fun recreateSessionIsRefusedWhileActiveAndReplacesOnlyTheSessionAfterwards() =
    runTest(mainDispatcher) {
      val gate = Gate()
      val owner = owner(script(turns = 2), hooks = gate)

      assertEquals(OperationStart.Started, owner.send("add milk"))
      gate.reached.await()
      assertEquals(OperationStart.Refused(RefusalReason.Busy), owner.recreateSession())

      gate.release.complete(Unit)
      owner.awaitIdle()
      advanceUntilIdle()

      val sessionBefore = owner.sessionForTests
      val listBefore = owner.list
      val revisionBefore = owner.state.value.revision
      assertTrue((revisionBefore ?: 0) > 0, "the run must have persisted a revision")

      assertEquals(OperationStart.Started, owner.recreateSession())
      owner.awaitIdle()
      advanceUntilIdle()

      assertNotSame(sessionBefore, owner.sessionForTests, "recreateSession replaces the Session")
      assertSame(listBefore, owner.list, "the repository is retained")
      assertEquals(sessionBefore.id, owner.sessionForTests.id)
      assertEquals(revisionBefore, owner.state.value.revision, "open() returns the stored revision")
      assertEquals(listOf("add_item:req-1"), owner.list.ledger.map { it.operationKey })
      owner.onCleared()
    }

  @Test
  fun onClearedCancelsTheActiveJobAndClosesTheAdapterHandleExactlyOnce() =
    runTest(mainDispatcher) {
      val gate = Gate()
      val closes = AtomicInteger(0)
      val owner = owner(script(), hooks = gate, onClose = { closes.incrementAndGet() })

      assertEquals(OperationStart.Started, owner.send("add milk"))
      gate.reached.await()

      owner.onCleared()
      gate.cancelled.await()
      advanceUntilIdle()

      assertEquals(1, closes.get())
      assertFalse(gate.release.isCompleted, "the gate was never released; the job was cancelled")
      assertEquals(Phase.Closed, owner.state.value.phase)
      assertEquals(OperationStart.Refused(RefusalReason.Closed), owner.send("again"))

      owner.onCleared()
      assertEquals(1, closes.get(), "the adapter handle is closed exactly once")
    }

  /**
   * R-119. The app's very first `send`, issued while the initial `open()` still holds core's run
   * lock, is admitted and runs to completion — it is neither refused by the owner nor answered by
   * core with `RunResult.Busy`. Remove `initialOpen.join()` from `SessionOwner.admit` and this test
   * fails on the phase assertion with `Failed(code=busy, message=another run owns the session)`.
   */
  @Test
  fun theFirstSendWaitsForTheInitialOpenInsteadOfRacingItsRunLock() =
    runTest(mainDispatcher) {
      val store = BlockingLoadStore(FileSessionStore(dir, UnconfinedTestDispatcher(testScheduler)))
      val adapter = script()
      val owner = owner(adapter, storeFactory = { _, _ -> store })

      // runCurrent(), never advanceUntilIdle(), while the store is parked: advancing virtual time
      // fires core's own wall deadline on the store read (`withTimeoutOrNull` inside `open()`),
      // which ends the open with StoreFailure.Io and closes the very window this test is about.
      runCurrent()
      assertTrue(store.loadStarted.isCompleted, "the initial open must be in flight")

      // The first send, issued in exactly that window.
      assertEquals(OperationStart.Started, owner.send("add milk"))
      runCurrent()
      // It has not reached core yet: the adapter has seen nothing, because the operation is
      // waiting on the open rather than being answered Busy by the run lock.
      assertEquals(0, adapter.requests.size)

      store.release.complete(Unit)
      owner.awaitIdle()
      advanceUntilIdle()

      val state = owner.state.value
      assertEquals(Phase.Idle, state.phase, "the first send must not be refused or answered Busy")
      assertEquals(RunOutcome.COMPLETED, state.lastRun?.outcome)
      assertEquals(0, state.busyRefusals)
      assertEquals(listOf("add_item:req-1"), owner.list.ledger.map { it.operationKey })
      owner.onCleared()
    }

  @Test
  fun reconcileWithAbortNeverReachesCore() =
    runTest(mainDispatcher) {
      val store = CountingStore(FileSessionStore(dir, UnconfinedTestDispatcher(testScheduler)))
      val owner = owner(script(), storeFactory = { _, _ -> store })
      advanceUntilIdle()
      val loadsBefore = store.loads.get()

      val start = owner.reconcile(ActionKey("add_item@1:add_item:req-1"), RecoveryResolution.Abort)
      advanceUntilIdle()

      assertEquals(OperationStart.Refused(RefusalReason.InvalidArgument), start)
      assertEquals(loadsBefore, store.loads.get(), "the store saw no load")
      // A refusal is not an outcome: the phase is untouched and the refusal is its own state.
      assertEquals(Phase.Idle, owner.state.value.phase)
      assertEquals(0, owner.state.value.busyRefusals, "an invalid argument is not a busy refusal")
      val refusal = assertNotNull(owner.state.value.lastRefusal)
      assertTrue(refusal.startsWith("invalid_argument:"), refusal)
      owner.onCleared()
    }

  @Test
  fun aCompletedOperationClearsTheSlot() =
    runTest(mainDispatcher) {
      val owner = owner(script(turns = 1))

      assertEquals(OperationStart.Started, owner.send("add milk"))
      owner.awaitIdle()
      advanceUntilIdle()
      assertEquals(Phase.Idle, owner.state.value.phase)

      assertEquals(OperationStart.Started, owner.send("and again"))
      owner.awaitIdle()
      advanceUntilIdle()
      assertEquals(0, owner.state.value.busyRefusals)
      owner.onCleared()
    }

  // -- Reconfiguration
  // -----------------------------------------------------------------------------

  /** Counts closes so a swap can be proved to have released the handle it replaced. */
  private fun countingFactory(closes: AtomicInteger): AdapterFactory = AdapterFactory { config ->
    val handle = DefaultAdapterFactory.create(config)
    AdapterHandle(handle.adapter) {
      closes.incrementAndGet()
      handle.close()
    }
  }

  /**
   * Saving settings must reach the owner that exists: before this, the adapter handle was created
   * once and retained for the ViewModel's whole life, so an app configured through the sheet stayed
   * on `NoModelAdapter` until it was killed and relaunched.
   */
  @Test
  fun applySettingsSwapsTheAdapterClosesTheOldHandleAndSendsNothing() =
    runTest(mainDispatcher) {
      val closes = AtomicInteger(0)
      val owner =
        SessionOwner(
          SessionOwner.Deps(
            storeDir = dir,
            adapterFactory = countingFactory(closes),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
          )
        )
      advanceUntilIdle()
      assertEquals("no-model", owner.state.value.adapterIdentity)

      assertEquals(
        OperationStart.Started,
        owner.applySettings(
          AdapterConfig.Http(HttpConfig("http://10.0.2.2:11434/v1", "llama", null))
        ),
      )
      owner.awaitIdle()
      advanceUntilIdle()

      assertEquals(
        "openai-chat:llama@http://10.0.2.2:11434/v1",
        owner.state.value.adapterIdentity,
      )
      assertEquals(1, closes.get(), "the handle the swap replaced is closed exactly once")
      // Reconfiguring is not a run: nothing was sent, and the session is idle over the same store.
      assertEquals(Phase.Idle, owner.state.value.phase)
      assertNull(owner.state.value.lastRun, "applySettings must not start a run")
      assertNull(owner.state.value.lastRefusal)

      owner.onCleared()
      assertEquals(2, closes.get(), "onCleared closes the handle the swap installed")
    }

  /**
   * The embedded adapter goes through the very same slot: a `Llama` swap is refused while a run is
   * in flight, and the refusal costs nothing — no GGUF is opened, because the factory is never
   * called. That is what keeps a model load off the path of a run that already owns the engine.
   */
  @Test
  fun applySettingsWithAnEmbeddedModelIsRefusedWhileAnOperationHoldsTheSlot() =
    runTest(mainDispatcher) {
      val gate = Gate()
      val adapter = script()
      val created = AtomicInteger(0)
      val owner =
        SessionOwner(
          SessionOwner.Deps(
            storeDir = dir,
            adapterFactory = {
              created.incrementAndGet()
              AdapterHandle(adapter) {}
            },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            toolHooks = gate,
          )
        )

      assertEquals(OperationStart.Started, owner.send("add milk"))
      gate.reached.await()
      runCurrent()
      val createdBefore = created.get()

      assertEquals(
        OperationStart.Refused(RefusalReason.Busy),
        owner.applySettings(AdapterConfig.Llama("/data/local/tmp/model.gguf", constrained = true)),
      )
      runCurrent()

      assertEquals(createdBefore, created.get(), "a refused swap never builds an engine")
      assertEquals("scripted", owner.state.value.adapterIdentity, "the adapter is unchanged")

      gate.release.complete(Unit)
      owner.awaitIdle()
      advanceUntilIdle()
      assertEquals(1, owner.state.value.busyRefusals)
      owner.onCleared()
      advanceUntilIdle()
    }

  /**
   * A swap the factory cannot satisfy — an absent GGUF is the case the device script guards against
   * — is a named failure on the screen, not a crash out of the ViewModel's scope, and the adapter
   * in use is left alone.
   */
  @Test
  fun applySettingsWhoseFactoryFailsReportsTheFailureAndKeepsTheAdapterInUse() =
    runTest(mainDispatcher) {
      val adapter = script()
      val owner =
        SessionOwner(
          SessionOwner.Deps(
            storeDir = dir,
            adapterFactory = { config ->
              if (config is AdapterConfig.Llama) error("no such model: ${config.modelPath}")
              AdapterHandle(adapter) {}
            },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
          )
        )
      advanceUntilIdle()

      assertEquals(
        OperationStart.Started,
        owner.applySettings(AdapterConfig.Llama("/absent.gguf", constrained = true)),
      )
      owner.awaitIdle()
      advanceUntilIdle()

      val phase = owner.state.value.phase
      assertIs<Phase.Failed>(phase)
      assertEquals("adapter_error", phase.code)
      assertTrue(phase.message.contains("/absent.gguf"), phase.message)
      assertEquals("scripted", owner.state.value.adapterIdentity, "the adapter in use is kept")
      assertTrue(owner.scopeIsActive, "a factory failure does not tear the ViewModel down")
      owner.onCleared()
      advanceUntilIdle()
    }

  /**
   * The interleaving finding 1 names: `applySettings` completes `create()` and the `getAndSet`
   * while `onCleared` is already running. Reading the handle *before* the join closed the handle
   * the swap had just closed and left the one it installed — a loaded native engine — unclosed.
   *
   * The gate is inside the factory and `NonCancellable`, so the swap is guaranteed to finish after
   * `onCleared` has cancelled the job. Nothing here sleeps.
   */
  @Test
  fun aSwapFinishingDuringOnClearedLeavesEveryHandleClosedExactlyOnce() =
    runTest(mainDispatcher) {
      val handles = Collections.synchronizedList(mutableListOf<AtomicInteger>())
      val entered = CompletableDeferred<Unit>()
      val release = CompletableDeferred<Unit>()
      val owner =
        SessionOwner(
          SessionOwner.Deps(
            storeDir = dir,
            adapterFactory = { config ->
              if (config is AdapterConfig.Http) {
                entered.complete(Unit)
                // NonCancellable: onCleared's cancel must not abandon create(), or the
                // interleaving under test never happens.
                withContext(NonCancellable) { release.await() }
              }
              val closes = AtomicInteger(0)
              handles += closes
              AdapterHandle(ScriptedModelAdapter(emptyList())) { closes.incrementAndGet() }
            },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
          )
        )
      advanceUntilIdle()
      assertEquals(1, handles.size, "the configured adapter is installed by the initial open")

      assertEquals(
        OperationStart.Started,
        owner.applySettings(
          AdapterConfig.Http(HttpConfig("http://10.0.2.2:11434/v1", "llama", null))
        ),
      )
      entered.await()

      owner.onCleared()
      release.complete(Unit)
      advanceUntilIdle()

      assertEquals(2, handles.size, "the swap built its handle")
      assertEquals(
        listOf(1, 1),
        handles.map { it.get() },
        "every handle the factory produced is closed exactly once",
      )
    }

  /**
   * The displaced handle's close is a *suspending* close, and the swap that performs it can already
   * be cancelled by the time it runs — `onCleared` cancels the operation in the slot, and
   * `applySettings` is an ordinary operation in that slot. Without `NonCancellable` the close
   * throws at its first suspension point and the engine it was releasing stays loaded for the life
   * of the process.
   *
   * The first handle's close is the one that suspends; the second's returns at once, so the counts
   * below say exactly which handle was released and by whom. Nothing here sleeps.
   */
  @Test
  fun aSwapCancelledInsideTheDisplacedHandlesCloseStillClosesIt() =
    runTest(mainDispatcher) {
      val handles = Collections.synchronizedList(mutableListOf<AtomicInteger>())
      val entered = CompletableDeferred<Unit>()
      val release = CompletableDeferred<Unit>()
      val owner =
        SessionOwner(
          SessionOwner.Deps(
            storeDir = dir,
            adapterFactory = {
              val closes = AtomicInteger(0)
              val first = handles.isEmpty()
              handles += closes
              AdapterHandle(ScriptedModelAdapter(emptyList())) {
                if (first) {
                  entered.complete(Unit)
                  release.await()
                }
                closes.incrementAndGet()
              }
            },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
          )
        )
      advanceUntilIdle()
      assertEquals(1, handles.size, "the initial open installed the configured adapter")

      assertEquals(
        OperationStart.Started,
        owner.applySettings(
          AdapterConfig.Http(HttpConfig("http://10.0.2.2:11434/v1", "llama", null))
        ),
      )
      advanceUntilIdle()
      entered.await()
      assertEquals(2, handles.size, "the swap built its handle before closing the one it replaces")

      // Cancels the operation in the slot: the swap is now suspended inside the displaced
      // handle's close, in a cancelled job.
      owner.onCleared()
      release.complete(Unit)
      advanceUntilIdle()

      assertEquals(
        listOf(1, 1),
        handles.map { it.get() },
        "the displaced handle is closed even though the swap's job was cancelled inside its " +
          "close, and onCleared closes the one the swap installed",
      )
    }

  // -- Resolving an uncertain write from the ledger (R-133)
  // ----------------------------------

  /** Adds one milk, then answers; the extra steps feed the turns a resolution resumes into. */
  private fun writeScript(): ScriptedModelAdapter =
    ScriptedModelAdapter(
      listOf(
        ScriptedModelAdapter.respond(
          text = "",
          calls = listOf(ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1")),
        ),
        ScriptedModelAdapter.respond("added milk"),
        ScriptedModelAdapter.respond("anything else?"),
      )
    )

  /** Cancels a WRITE at [gate] and returns the action key of the barrier core left behind. */
  private suspend fun TestScope.barrier(owner: SessionOwner, gate: Gate): ActionKey {
    assertEquals(OperationStart.Started, owner.send("add two milks"))
    gate.reached.await()
    owner.cancel()
    owner.awaitIdle()
    advanceUntilIdle()
    gate.release.complete(Unit)
    val phase = owner.state.value.phase
    assertIs<Phase.RecoveryRequired>(phase, "the cancelled WRITE must leave a barrier")
    return phase.actionKey
  }

  private fun storedOutcome(actionKey: ActionKey): ToolOutcome? =
    (StoredSessions.read(dir, "default")
        ?.let { state -> state.activeRun?.actions.orEmpty() + state.completedActions }
        ?.firstOrNull { it.key == actionKey }
        ?.status as? ActionStatus.Completed)
      ?.outcome

  /**
   * Cancelled *after* the commit: the ledger holds the entry, so the host answers `Succeeded` with
   * the output the tool actually produced — read from the ledger, not minted. The assertion is on
   * what core persisted, which is the only place the resolution's payload survives.
   */
  @Test
  fun recoverFromLedgerAnswersSucceededWithTheLedgerEntrysStoredOutput() =
    runTest(mainDispatcher) {
      val after = Gate(afterCommit = true)
      val adapter = writeScript()
      val owner = owner(adapter, hooks = after)
      val actionKey = barrier(owner, after)

      val entry = owner.list.ledger.single()
      assertEquals("add_item:req-1", entry.operationKey)

      assertEquals(OperationStart.Started, owner.recoverFromLedger(actionKey))
      owner.awaitIdle()
      advanceUntilIdle()

      assertEquals(
        ToolOutcome.Success(entry.output),
        storedOutcome(actionKey),
        "the resolution carried the ledger entry's own output",
      )
      // The tool was not re-executed: one item, one entry, still.
      assertEquals(1, owner.list.ledger.size)
      assertEquals(listOf(Item("milk", 2)), owner.list.items.value)
      assertEquals(Phase.Idle, owner.state.value.phase)
      owner.onCleared()
      advanceUntilIdle()
    }

  /**
   * Cancelled *before* the commit: the ledger is empty, which is the proof the effect did not
   * happen, so the host answers `DidNotHappen` and nothing is invented.
   */
  @Test
  fun recoverFromLedgerAnswersDidNotHappenWhenTheLedgerHoldsNoEntry() =
    runTest(mainDispatcher) {
      val before = Gate()
      val adapter = writeScript()
      val owner = owner(adapter, hooks = before)
      val actionKey = barrier(owner, before)

      assertTrue(owner.list.ledger.isEmpty(), "the gate stopped the tool before it committed")

      assertEquals(OperationStart.Started, owner.recoverFromLedger(actionKey))
      owner.awaitIdle()
      advanceUntilIdle()

      val outcome = assertIs<ToolOutcome.Failure>(storedOutcome(actionKey))
      assertTrue(
        outcome.message.contains("add_item:req-1"),
        "the failure names the key the ledger was asked about: ${outcome.message}",
      )
      assertTrue(owner.list.ledger.isEmpty(), "no entry was minted to justify the resolution")
      assertEquals(Phase.Idle, owner.state.value.phase)
      owner.onCleared()
      advanceUntilIdle()
    }

  /**
   * A barrier the app cannot key is refused before core is touched: minting either resolution then
   * would be minting evidence.
   */
  @Test
  fun recoverFromLedgerRefusesAnActionKeyTheRunDoesNotName() =
    runTest(mainDispatcher) {
      val after = Gate(afterCommit = true)
      val adapter = writeScript()
      val owner = owner(adapter, hooks = after)
      barrier(owner, after)
      val requestsBefore = adapter.requests.size

      assertEquals(
        OperationStart.Refused(RefusalReason.InvalidArgument),
        owner.recoverFromLedger(ActionKey("not-a-key")),
      )
      advanceUntilIdle()

      val refusal = assertNotNull(owner.state.value.lastRefusal)
      assertTrue(refusal.startsWith("invalid_argument:"), refusal)
      assertEquals(0, owner.state.value.busyRefusals, "an invalid argument is not a busy refusal")
      assertEquals(requestsBefore, adapter.requests.size, "core was never touched")
      assertIs<Phase.RecoveryRequired>(owner.state.value.phase, "the barrier is still there")
      owner.onCleared()
      advanceUntilIdle()
    }

  /** It is an ordinary operation: a run in flight owns the adapter, so the swap is refused. */
  @Test
  fun applySettingsIsRefusedWhileAnOperationHoldsTheSlot() =
    runTest(mainDispatcher) {
      val closes = AtomicInteger(0)
      val gate = Gate()
      val adapter = script()
      val owner =
        SessionOwner(
          SessionOwner.Deps(
            storeDir = dir,
            adapterFactory = { config ->
              if (config is AdapterConfig.Http) countingFactory(closes).create(config)
              else AdapterHandle(adapter) { closes.incrementAndGet() }
            },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            toolHooks = gate,
          )
        )

      assertEquals(OperationStart.Started, owner.send("add milk"))
      gate.reached.await()
      // The published state settles on the ViewModel's own scope; runCurrent(), never
      // advanceUntilIdle(), because the tool is parked at the gate and core's wall deadline is a
      // virtual-time timer (R-119's lesson).
      runCurrent()

      assertEquals(
        OperationStart.Refused(RefusalReason.Busy),
        owner.applySettings(
          AdapterConfig.Http(HttpConfig("http://10.0.2.2:11434/v1", "llama", null))
        ),
      )
      runCurrent()
      assertEquals("scripted", owner.state.value.adapterIdentity, "the adapter is unchanged")
      assertEquals(0, closes.get(), "a refused swap closes nothing")

      gate.release.complete(Unit)
      owner.awaitIdle()
      advanceUntilIdle()
      assertEquals(1, owner.state.value.busyRefusals)
      owner.onCleared()
    }
}
