package es.wiyarmir.pizco.example.session

import arrow.core.raise.Raise
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.example.config.AdapterHandle
import es.wiyarmir.pizco.example.domain.AddItemInput
import es.wiyarmir.pizco.example.domain.ToolHooks
import es.wiyarmir.pizco.example.store.FileSessionStore
import es.wiyarmir.pizco.example.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import es.wiyarmir.pizco.tool.ToolContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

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

  /** Suspends the first `add_item` before it touches the repository, until released. */
  private class Gate : ToolHooks {
    val reached = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val cancelled = CompletableDeferred<Unit>()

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

  /** Counts [load] calls so a test can prove core was never reached. */
  private class CountingStore(private val delegate: SessionStore) : SessionStore by delegate {
    val loads = AtomicInteger(0)

    context(_: Raise<StoreFailure>)
    override suspend fun load(id: SessionId): Versioned<SessionState>? {
      loads.incrementAndGet()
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
}
