package es.wiyarmir.pizco.example.instrumented

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.example.domain.AddItemInput
import es.wiyarmir.pizco.example.domain.AddItemOutput
import es.wiyarmir.pizco.example.domain.AddItemTool
import es.wiyarmir.pizco.example.domain.ListItemsTool
import es.wiyarmir.pizco.example.domain.ShoppingList
import es.wiyarmir.pizco.example.domain.ToolHooks
import es.wiyarmir.pizco.example.testing.StoredSessions
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolRegistry
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

/**
 * A [SessionStore] that counts what the owner asked of it and can fail one chosen write, wrapping
 * the app's real store rather than replacing it: everything not being faulted still goes to disk,
 * so a test can read the file afterwards and see what actually survived.
 *
 * It goes in through [es.wiyarmir.pizco.example.session.SessionOwner.Deps.storeFactory], so the
 * owner still creates and owns the store; the test only chooses what is built.
 *
 * The counters are atomics and the revision log a synchronised list: core calls this from the run's
 * own coroutine and the test reads it from the instrumentation thread, and each is an independent
 * append-only observation with no transaction spanning them.
 */
class FailingStore(private val delegate: SessionStore) : SessionStore {

  enum class Fault {
    /** Fail the armed write with [StoreFailure.Conflict], carrying the state actually on disk. */
    CONFLICT,
    /** Fail the armed write with [StoreFailure.Io]. */
    IO,
  }

  private val loadCount = AtomicInteger(0)
  private val writeCount = AtomicInteger(0)
  private val writtenRevisions = Collections.synchronizedList(mutableListOf<Long>())

  @Volatile private var fault: Fault? = null

  @Volatile private var failAt: Int = 0

  /** How many times core loaded through this store, over the store's whole life. */
  val loads: Int
    get() = loadCount.get()

  /** The revisions successful writes returned, in order, across every `Session` that used it. */
  val revisions: List<Long>
    get() = writtenRevisions.toList()

  /**
   * Arms [fault] for the [nth] write counted from *this call*, so a test can let the owner's
   * initial `open()` through and still name a precise write inside the run that follows.
   */
  fun failWrite(nth: Int, fault: Fault) {
    writeCount.set(0)
    failAt = nth
    this.fault = fault
  }

  context(_: Raise<StoreFailure>)
  override suspend fun load(id: SessionId): Versioned<SessionState>? {
    loadCount.incrementAndGet()
    return delegate.load(id)
  }

  context(_: Raise<StoreFailure>)
  override suspend fun compareAndSet(
    id: SessionId,
    expectedRevision: Long?,
    state: SessionState,
  ): Long {
    val armed = fault
    if (armed != null && writeCount.incrementAndGet() == failAt) {
      fault = null
      when (armed) {
        // The conflict names the state a competing writer would have left: the one on disk.
        Fault.CONFLICT -> raise(StoreFailure.Conflict(delegate.load(id)))
        Fault.IO -> raise(StoreFailure.Io("injected store failure"))
      }
    }
    val revision = delegate.compareAndSet(id, expectedRevision, state)
    writtenRevisions += revision
    return revision
  }
}

/**
 * A `toolsFactory` whose `add_item` raises [ToolFailure.Uncertain] the first time core executes it
 * and behaves exactly like the app's own tool every time after, which is the only way to reach
 * `RunResult.RecoveryRequired` without cancelling anything: the app's two tools cannot produce it.
 *
 * The raise happens *before* the delegate is entered, so nothing is committed and nothing is
 * recorded through [ToolHooks] — [attempts] is the count of entries into the tool, and the
 * fixture's own `executions` counts only the calls that reached the app's tool.
 */
class UncertainOnceTools : (ShoppingList, ToolHooks) -> ToolRegistry {
  private val entered = AtomicInteger(0)

  /** How many times core executed `add_item`, including the one that raised `Uncertain`. */
  val attempts: Int
    get() = entered.get()

  override fun invoke(list: ShoppingList, hooks: ToolHooks): ToolRegistry = ToolRegistry.build {
    add(UncertainOnce(AddItemTool(list, hooks), entered))
    add(ListItemsTool(list))
  }

  private class UncertainOnce(
    private val delegate: AddItemTool,
    private val entered: AtomicInteger,
  ) : Tool<AddItemInput, AddItemOutput> by delegate {

    context(_: Raise<ToolFailure>)
    override suspend fun execute(input: AddItemInput, context: ToolContext): AddItemOutput {
      if (entered.getAndIncrement() == 0) {
        raise(ToolFailure.Uncertain("the write was sent but its outcome is unknown"))
      }
      return delegate.execute(input, context)
    }
  }
}

/**
 * Writes a store file whose state declares an unreadable `formatVersion`, so the owner's very first
 * `open()` fails with `StoreFailure.IncompatibleFormat`.
 *
 * `PizcoJson` has `encodeDefaults = false`, so a normally written state carries no `formatVersion`
 * field at all and the reader falls back to the current one; the field is therefore inserted
 * explicitly here, exactly as the JVM store test does.
 */
fun plantIncompatibleFormat(dir: File, formatVersion: Int = 99) {
  val state = SessionState(sessionId = SessionId(SESSION_ID), modelId = "scripted")
  val stateElement = PizcoJson.encodeToJsonElement(SessionState.serializer(), state).jsonObject
  val envelope = buildJsonObject {
    put("revision", JsonPrimitive(1))
    put(
      "state",
      JsonObject(
        stateElement.toMutableMap().apply { put("formatVersion", JsonPrimitive(formatVersion)) }
      ),
    )
  }
  val file = StoredSessions.file(dir, SESSION_ID)
  file.parentFile.mkdirs()
  file.writeText(PizcoJson.encodeToString(JsonObject.serializer(), envelope))
}
