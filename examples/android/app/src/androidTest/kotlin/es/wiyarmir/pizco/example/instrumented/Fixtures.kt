package es.wiyarmir.pizco.example.instrumented

import androidx.test.platform.app.InstrumentationRegistry
import es.wiyarmir.pizco.example.config.AdapterHandle
import es.wiyarmir.pizco.example.domain.AddItemTool
import es.wiyarmir.pizco.example.domain.Item
import es.wiyarmir.pizco.example.domain.LedgerEntry
import es.wiyarmir.pizco.example.domain.ListItemsTool
import es.wiyarmir.pizco.example.domain.ShoppingList
import es.wiyarmir.pizco.example.domain.ToolHooks
import es.wiyarmir.pizco.example.session.OperationStart
import es.wiyarmir.pizco.example.session.Phase
import es.wiyarmir.pizco.example.session.SessionOwner
import es.wiyarmir.pizco.example.session.SessionUiState
import es.wiyarmir.pizco.example.session.shoppingTools
import es.wiyarmir.pizco.example.store.FileSessionStore
import es.wiyarmir.pizco.example.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.example.testing.ScriptedStep
import es.wiyarmir.pizco.example.testing.StoredSessions
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolRegistry
import java.io.File
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.fail
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Every await in the instrumented subset is bounded by this. Nothing here sleeps: a test either
 * reaches the gate or the state it is waiting for, or it fails loudly at this bound.
 */
const val AWAIT_MILLIS: Long = 10_000

/** The session id every fixture uses, and therefore the store file's name. */
const val SESSION_ID: String = "consumer"

/**
 * One [SessionOwner] built exactly as the app builds it — through [SessionOwner.Deps], on the
 * instrumentation target context — with a per-test scripted model, a per-test store directory and
 * the gated hooks the cancellation items need.
 *
 * [executions] is the list of [ToolContext]s core handed `add_item`, one per execution, in order:
 * its size is the execution count and its entries carry the idempotency keys.
 */
class Fixture(
  val dir: File,
  val adapter: ScriptedModelAdapter,
  val owner: SessionOwner,
  private val executionLog: MutableList<ToolContext>,
  private val gates: List<Gate>,
) {
  val executions: List<ToolContext>
    get() = executionLog.toList()

  val items: List<Item>
    get() = owner.list.items.value

  val ledger: List<LedgerEntry>
    get() = owner.list.ledger

  /** The events core emitted through the owner's sink, oldest first. */
  fun events(): List<RunEvent> = owner.recentEvents()

  fun runFinishedEvents(): List<RunEvent.RunFinished> =
    events().filterIsInstance<RunEvent.RunFinished>()

  /**
   * The persisted state, read from the store file the app itself wrote. Reading the file rather
   * than the in-memory snapshot is deliberate: items 5, 5b and 6 are about what survived to disk.
   * The envelope shape lives in [StoredSessions], shared with the JVM store tests.
   */
  fun storedState(): SessionState? = StoredSessions.read(dir, SESSION_ID)

  fun requireStoredState(): SessionState =
    storedState() ?: fail("no state was persisted under $dir")

  /** The revision in the store file's envelope, or null if nothing was ever written. */
  fun storedRevision(): Long? = StoredSessions.revision(dir, SESSION_ID)

  fun close() {
    // Open every gate first: a tool still suspended on one would otherwise keep the operation
    // alive past onCleared's cancellation only to be cancelled at the gate anyway, and an open
    // gate makes the teardown deterministic.
    gates.forEach { it.releaseAll() }
    owner.onCleared()
    dir.deleteRecursively()
  }
}

/** Admits an operation, failing the test if the owner refused it. Does not wait for it. */
fun Fixture.begin(start: () -> OperationStart) {
  assertEquals(OperationStart.Started, start(), "the owner refused the operation")
}

/** Admits an operation, failing the test if the owner refused it, and waits for it to finish. */
suspend fun Fixture.perform(start: () -> OperationStart) {
  begin(start)
  awaitIdle()
}

suspend fun Fixture.send(text: String): Unit = perform { owner.send(text) }

/** Replaces the owner's [es.wiyarmir.pizco.runtime.Session] and waits for the new one to open. */
suspend fun Fixture.recreate(): Unit = perform { owner.recreateSession() }

suspend fun Fixture.awaitIdle() {
  withTimeout(AWAIT_MILLIS) { owner.awaitIdle() }
}

/** Waits for arrival [n] (zero-based) to reach the gate. */
suspend fun Gate.awaitReached(n: Int = 0) {
  withTimeout(AWAIT_MILLIS) { reached(n).await() }
}

/**
 * Waits for the owner's [SessionUiState] to satisfy [predicate]. The state is recomputed by a
 * `combine` on the ViewModel's own scope, so it settles a moment after the operation does; this is
 * the only place the tests wait on it.
 */
suspend fun Fixture.awaitState(
  description: String,
  predicate: (SessionUiState) -> Boolean,
): SessionUiState =
  withTimeoutOrNull(AWAIT_MILLIS) { owner.state.first(predicate) }
    ?: fail("timed out waiting for $description; last state was ${owner.state.value}")

suspend fun Fixture.awaitPhase(description: String, predicate: (Phase) -> Boolean): Phase =
  awaitState(description) { predicate(it.phase) }.phase

/**
 * Builds a fixture and runs [body] against it on the instrumentation thread.
 *
 * The driver is [runBlocking], not `runTest`. The whole subset synchronises on real gates crossed
 * by coroutines the ViewModel launched on the real `Dispatchers.Main` — that is the concurrency the
 * app has, and replacing Main with a test dispatcher would test a different one. A `TestScope` also
 * brings a virtual clock that advances whenever its own coroutines are idle, which is exactly what
 * a test blocked on a device-side gate looks like: every `withTimeout(AWAIT_MILLIS)` bound would
 * fire immediately. `runBlocking` blocks the instrumentation thread only; the main looper, which is
 * where the owner's work runs, stays free.
 */
fun withFixture(
  steps: List<ScriptedStep>,
  before: Gate? = null,
  after: Gate? = null,
  readGate: Gate? = null,
  tools: ((ShoppingList, ToolHooks) -> ToolRegistry)? = null,
  store: ((File, CoroutineDispatcher) -> SessionStore)? = null,
  plant: ((File) -> Unit)? = null,
  body: suspend Fixture.() -> Unit,
) {
  val fixture = fixture(steps, before, after, readGate, tools, store, plant)
  try {
    runBlocking { fixture.body() }
  } finally {
    fixture.close()
  }
}

private fun fixture(
  steps: List<ScriptedStep>,
  before: Gate?,
  after: Gate?,
  readGate: Gate?,
  tools: ((ShoppingList, ToolHooks) -> ToolRegistry)?,
  store: ((File, CoroutineDispatcher) -> SessionStore)?,
  plant: ((File) -> Unit)?,
): Fixture {
  require(readGate == null || tools == null) {
    "readGate builds a registry of its own; pass one or the other"
  }
  val context = InstrumentationRegistry.getInstrumentation().targetContext
  val dir = File(context.cacheDir, "pizco-consumer-${System.nanoTime()}").apply { mkdirs() }
  // Anything the owner must find already on disk is written before the owner exists: its first
  // open() runs from the ViewModel's constructor.
  plant?.invoke(dir)
  val adapter = ScriptedModelAdapter(steps)
  // Recorded from the tool's own coroutine and read from the test's thread; a synchronized list is
  // the whole of the protection this append-only collector needs.
  val executionLog = Collections.synchronizedList(mutableListOf<ToolContext>())
  val hooks = GatedHooks(before = before, after = after, record = { executionLog += it })
  val owner =
    SessionOwner(
      SessionOwner.Deps(
        storeDir = dir,
        adapterFactory = { AdapterHandle(adapter) {} },
        sessionId = SESSION_ID,
        toolHooks = hooks,
        storeFactory = store ?: ::FileSessionStore,
        toolsFactory =
          tools
            ?: if (readGate == null) ::shoppingTools
            else
              { list, toolHooks ->
                ToolRegistry.build {
                  add(AddItemTool(list, toolHooks))
                  add(GatedListItemsTool(ListItemsTool(list), readGate))
                }
              },
      )
    )
  return Fixture(dir, adapter, owner, executionLog, listOfNotNull(before, after, readGate))
}
