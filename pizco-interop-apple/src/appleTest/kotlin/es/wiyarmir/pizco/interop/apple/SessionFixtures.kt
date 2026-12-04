package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.model.ModelIdentity
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** Facade budgets with everything but the wall deadline generous, so tests bound one thing. */
internal fun budgets(wallDeadlineMillis: Long = 30_000): Budgets =
  Budgets(
    maxTurns = 8,
    maxToolCalls = 8,
    maxRepairs = 2,
    wallDeadlineMillis = wallDeadlineMillis,
    maxArgumentBytes = 16_384,
    maxToolResultBytes = 16_384,
  )

internal fun sessionConfig(
  wallDeadlineMillis: Long = 30_000,
  maxTranscriptMessages: Int = 200,
  deduplicateWrites: Boolean = true,
): SessionConfig =
  SessionConfig(
    instructions = "be nice",
    budgets = budgets(wallDeadlineMillis),
    deduplicateWrites = deduplicateWrites,
    maxTranscriptMessages = maxTranscriptMessages,
  )

/**
 * A scripted adapter behind the facade's handle. `Adapters.host` would need a Swift-style producer
 * for every step; the point of these tests is the session handle, not the emitter (task 5 covers
 * that), so the handle wraps `pizco-testing`'s adapter directly through its internal constructor.
 */
internal fun scriptedAdapter(
  vararg steps: ScriptedStep,
  reservedToolNames: List<String> = emptyList(),
): Pair<ModelAdapterHandle, ScriptedModelAdapter> {
  val core = ScriptedModelAdapter(steps.toList(), ModelIdentity("scripted"))
  return ModelAdapterHandle(core, reservedToolNames, LateCompletionCounter()) {} to core
}

internal fun registryOfBindings(vararg bindings: ToolBinding): ToolRegistryHandle {
  val outcome = ToolRegistryHandle.build(bindings.toList())
  assertTrue(outcome.errors.isEmpty(), outcome.errors.joinToString { it.message })
  return assertNotNull(outcome.registry)
}

internal const val ONE_INT_SCHEMA: String =
  """{"type":"object","properties":{"a":{"type":"integer"}},""" +
    """"required":["a"],"additionalProperties":false}"""

internal fun toolBinding(
  name: String,
  kind: ToolKind,
  handler: ToolHandler,
  version: Int = 1,
): ToolBinding =
  ToolBinding(ToolDefinition(name, version, "the $name tool", kind, ONE_INT_SCHEMA), handler)

/** Builds a session the way a Swift host would, failing the test if `createSession` refused. */
internal fun handleOf(
  adapter: ModelAdapterHandle,
  tools: ToolRegistryHandle = registryOfBindings(),
  policy: PolicyHandler? = null,
  store: SessionStoreHandler? = null,
  config: SessionConfig = sessionConfig(),
  id: String = "s1",
  dispatcher: CoroutineDispatcher = Dispatchers.Default,
  imageSource: ImageSourceHandler? = null,
): SessionHandle {
  val outcome =
    Pizco.createSessionOn(dispatcher, id, config, adapter, tools, policy, store, imageSource)
  assertTrue(outcome.error == null, "createSession refused: ${outcome.error?.message}")
  return assertNotNull(outcome.handle)
}

/** A tool that answers immediately and counts its invocations. */
internal class EchoToolHandler(
  private val key: String? = null,
  private val valid: (String) -> ValidationOutcome = { ValidationOutcome(true, null) },
) : ToolHandler {
  var starts: Int = 0
    private set

  override fun validate(inputJson: String): ValidationOutcome = valid(inputJson)

  override fun operationKey(inputJson: String): String? = key

  override fun start(
    inputJson: String,
    context: ToolContext,
    completion: ToolCompletion,
  ): HostCancelToken? {
    starts++
    completion.succeed("""{"ok":true}""")
    return null
  }
}

/**
 * A tool that hands its completion to the test and answers only when the test says so, so a test
 * can hold a run open at a known point.
 */
internal class GatedToolHandler : ToolHandler {
  val started: CompletableDeferred<ToolCompletion> = CompletableDeferred()

  override fun validate(inputJson: String): ValidationOutcome = ValidationOutcome(true, null)

  override fun operationKey(inputJson: String): String? = null

  override fun start(
    inputJson: String,
    context: ToolContext,
    completion: ToolCompletion,
  ): HostCancelToken? {
    started.complete(completion)
    return null
  }
}

/** Records what a push sink was handed, and can be told to throw on its first event. */
internal class RecordingSink(private val throwOnFirst: Boolean = false) : EventSink {
  val events: MutableList<Event> = mutableListOf()
  var throws: Int = 0
    private set

  override fun onEvent(event: Event) {
    if (throwOnFirst && throws == 0) {
      throws++
      error("sink is on fire")
    }
    events += event
  }
}

/**
 * A push sink that stops returning from [onEvent] once it has been handed [blockFrom] events, the
 * way a host that wedges its own thread would. [release] lets it go, so the test can end.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class BlockingSink(private val blockFrom: Int) : EventSink {
  private val gate = AtomicBoolean(false)
  private val count = AtomicInt(0)

  /** How many events this sink has been handed, blocking one included. */
  val delivered: Int
    get() = count.load()

  override fun onEvent(event: Event) {
    val seen = count.addAndFetch(1)
    if (seen < blockFrom) return
    // Deliberately a spin, not a `delay`: `onEvent` is not suspending, and a host that blocks its
    // thread is exactly the case the detach has to survive.
    while (!gate.load()) {
      // busy-wait until released
    }
  }

  fun release() {
    gate.store(true)
  }
}

/**
 * A push sink that takes [perEventMillis] to handle each event and always returns. Deliberately a
 * spin: `onEvent` is not suspending, so a slow host callback occupies its thread.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class SlowSink(private val perEventMillis: Long) : EventSink {
  val events: MutableList<Event> = mutableListOf()

  override fun onEvent(event: Event) {
    val until = TimeSource.Monotonic.markNow()
    while (until.elapsedNow().inWholeMilliseconds < perEventMillis) {
      // busy-wait: a host callback that takes its time
    }
    events += event
  }
}

/** Records the snapshots one subscription delivered. */
internal class RecordingObserver(private val throwOnFirst: Boolean = false) : SnapshotObserver {
  val snapshots: MutableList<SessionSnapshot?> = mutableListOf()
  var completed: Int = 0
    private set

  override fun onSnapshot(snapshot: SessionSnapshot?) {
    if (throwOnFirst && snapshots.isEmpty()) {
      snapshots += snapshot
      error("observer is on fire")
    }
    snapshots += snapshot
  }

  override fun onCompleted() {
    completed++
  }
}

/** A store handler that starts every call and never completes it, ignoring its token. */
internal class HangingStoreHandler : SessionStoreHandler {
  var loads: Int = 0
    private set

  override fun startLoad(sessionId: String, completion: LoadCompletion): HostCancelToken? {
    loads++
    return null
  }

  override fun startCompareAndSet(
    sessionId: String,
    expectedRevision: Long?,
    stateJson: String,
    completion: CasCompletion,
  ): HostCancelToken? = null
}
