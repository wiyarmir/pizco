package es.wiyarmir.pizco.example.perf

import arrow.core.raise.Raise
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.example.store.FileSessionStore
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ToolRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import org.junit.Test

/**
 * What the runtime itself costs on the device, with the model taken out: a [ScriptedModelAdapter]
 * answers instantly, every adapter call is timed, and the figure is the send's wall time minus the
 * adapter's. The session persists through the app's own [FileSessionStore] in the benchmark app's
 * files directory, so the overhead includes the real checkpoint writes.
 *
 * One case per test, one test per `am instrument` invocation (perf.sh), one record per invocation.
 * Every metric is in microseconds; the evidence README's "Runtime overhead" defines each one.
 */
class RuntimeOverheadPerf {

  /**
   * `harnessOverheadPerTurnMicros`: [TURNS] sends of one text-only turn each over one session, the
   * sum of (send wall time − adapter time) divided by [TURNS]. The first send of the fresh process
   * is included.
   */
  @Test
  fun turn() =
    runBlocking<Unit> {
      val run = PerfRun.of("RuntimeOverheadPerf.turn")
      val adapter =
        TimedAdapter(ScriptedModelAdapter(List(TURNS) { ScriptedModelAdapter.text("ok") }))
      val workspace = workspace(run)
      val session = session("turn", adapter, FileSessionStore(workspace), ToolRegistry.build {})

      var harnessNanos = 0L
      repeat(TURNS) { index -> harnessNanos += harnessNanos(session, adapter, "turn $index") }

      check(adapter.requests == TURNS) { "one model request per send: ${adapter.requests}" }
      workspace.deleteRecursively()
      run.write(
        metrics = mapOf("harnessOverheadPerTurnMicros" to harnessNanos / 1_000.0 / TURNS),
        labels = mapOf("turns" to TURNS.toString(), "store" to "FileSessionStore"),
      )
    }

  /**
   * `harnessOverheadPerToolCallMicros`: (t(k) − t(0)) / k, where t(n) is the harness time of one
   * send whose script makes n READ no-op calls, one per model turn, and then answers, so t(k) has k
   * more model turns, k more tool dispatches and k more checkpoints than t(0). Each shape runs once
   * untimed in this process first, so neither side of the subtraction alone pays first-use costs.
   */
  @Test
  fun toolCall() =
    runBlocking<Unit> {
      val run = PerfRun.of("RuntimeOverheadPerf.toolCall")
      val workspace = workspace(run)

      suspend fun timed(name: String, calls: Int): Long {
        val steps =
          List(calls) {
            ScriptedModelAdapter.call(NoOpReadTool.NAME, JsonObject(emptyMap()), "$name-$it")
          } + ScriptedModelAdapter.text("done")
        val adapter = TimedAdapter(ScriptedModelAdapter(steps))
        val registry = ToolRegistry.build { add(NoOpReadTool) }
        val store = FileSessionStore(File(workspace, name))
        val session = session(name, adapter, store, registry)
        val executionsBefore = NoOpReadTool.executions.get()
        val nanos = harnessNanos(session, adapter, "call the no-op $calls times")
        check(adapter.requests == calls + 1) {
          "$name: one model request per scripted step, saw ${adapter.requests}"
        }
        val executed = NoOpReadTool.executions.get() - executionsBefore
        check(executed == calls) { "$name: every call dispatched once, saw $executed" }
        return nanos
      }

      timed("prime-0", 0)
      timed("prime-$CALLS", CALLS)
      val t0 = timed("measured-0", 0)
      val tk = timed("measured-$CALLS", CALLS)

      workspace.deleteRecursively()
      run.write(
        metrics =
          mapOf(
            "harnessOverheadPerToolCallMicros" to (tk - t0) / 1_000.0 / CALLS,
            "harnessSendK0Micros" to t0 / 1_000.0,
            "harnessSendKMicros" to tk / 1_000.0,
          ),
        labels =
          mapOf(
            "k" to CALLS.toString(),
            "tool" to "READ no-op, one call per model turn",
            "primed" to "one untimed send of each shape in this process before the measured pair",
          ),
      )
    }

  /**
   * `persistenceCheckpointMicros`: the mean duration of [FileSessionStore.compareAndSet] over the
   * checkpoints of [TURNS] text-only sends, timed by a decorator around the store;
   * `checkpointCount` is how many there were.
   */
  @Test
  fun checkpoint() =
    runBlocking<Unit> {
      val run = PerfRun.of("RuntimeOverheadPerf.checkpoint")
      val adapter =
        TimedAdapter(ScriptedModelAdapter(List(TURNS) { ScriptedModelAdapter.text("ok") }))
      val workspace = workspace(run)
      val store = TimedStore(FileSessionStore(workspace))
      val session = session("checkpoint", adapter, store, ToolRegistry.build {})

      repeat(TURNS) { index -> harnessNanos(session, adapter, "turn $index") }

      val count = store.count.get()
      check(count >= TURNS) { "at least one checkpoint per send; saw $count" }
      workspace.deleteRecursively()
      run.write(
        metrics =
          mapOf(
            "persistenceCheckpointMicros" to store.nanos.get() / 1_000.0 / count,
            "checkpointCount" to count.toDouble(),
          ),
        labels = mapOf("turns" to TURNS.toString(), "store" to "FileSessionStore"),
      )
    }

  private fun workspace(run: PerfRun): File =
    File(run.targetContext.filesDir, "perf-${System.nanoTime()}").apply { mkdirs() }

  private fun session(
    name: String,
    adapter: ModelAdapter,
    store: SessionStore,
    registry: ToolRegistry,
  ): Session =
    Session(
      SessionId("perf-$name"),
      SessionConfig(
        adapter = adapter,
        tools = registry,
        instructions = "Answer briefly.",
        store = store,
        budgets = Budgets(maxTurns = CALLS + 1, maxToolCalls = CALLS),
      ),
    )

  /** One send's wall time minus the adapter time it contained, in nanoseconds. */
  private suspend fun harnessNanos(session: Session, adapter: TimedAdapter, text: String): Long {
    val adapterBefore = adapter.nanos.get()
    val started = System.nanoTime()
    val result = session.send(text)
    val wall = System.nanoTime() - started
    check(result is RunResult.Completed) { "the scripted send must complete: $result" }
    return wall - (adapter.nanos.get() - adapterBefore)
  }

  private companion object {
    const val TURNS = 50
    const val CALLS = 10
  }
}

/**
 * Times the wrapped adapter: the whole of each generation is collected inside the clock and only
 * then replayed downstream, so the runtime's handling of each event is never counted as adapter
 * time.
 */
private class TimedAdapter(private val inner: ScriptedModelAdapter) : ModelAdapter by inner {
  val nanos = AtomicLong()

  val requests: Int
    get() = inner.requests.size

  override fun generate(request: ModelRequest): Flow<ModelEvent> = flow {
    val started = System.nanoTime()
    val events = inner.generate(request).toList()
    nanos.addAndGet(System.nanoTime() - started)
    events.forEach { emit(it) }
  }
}

/** Times every [compareAndSet] of the wrapped store; [load] passes through untimed. */
private class TimedStore(private val inner: SessionStore) : SessionStore {
  val nanos = AtomicLong()
  val count = AtomicInteger()

  context(_: Raise<StoreFailure>)
  override suspend fun load(id: SessionId): Versioned<SessionState>? = inner.load(id)

  context(_: Raise<StoreFailure>)
  override suspend fun compareAndSet(
    id: SessionId,
    expectedRevision: Long?,
    state: SessionState,
  ): Long {
    val started = System.nanoTime()
    try {
      return inner.compareAndSet(id, expectedRevision, state)
    } finally {
      nanos.addAndGet(System.nanoTime() - started)
      count.incrementAndGet()
    }
  }
}

/** A READ tool that does nothing: what a tool call costs the runtime, with no tool work in it. */
private object NoOpReadTool : Tool<JsonObject, JsonObject> {
  const val NAME = "noop"

  /** How many times [execute] ran in this process. */
  val executions = AtomicInteger()

  override val name: String = NAME
  override val version: Int = 1
  override val description: String = "Does nothing and returns an empty object."
  override val kind: ToolKind = ToolKind.READ
  override val inputSerializer: KSerializer<JsonObject> = JsonObject.serializer()
  override val outputSerializer: KSerializer<JsonObject> = JsonObject.serializer()
  override val inputSchema: Schema.Obj = Schema.Obj(emptyMap())

  context(_: Raise<ToolFailure>)
  override suspend fun execute(input: JsonObject, context: ToolContext): JsonObject {
    executions.incrementAndGet()
    return JsonObject(emptyMap())
  }
}
