package es.wiyarmir.pizco.interop.apple

import arrow.core.raise.either
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.RetryHint as CoreRetryHint
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.policy.AllowAllPolicy
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.runtime.SessionSnapshot as CoreSessionSnapshot
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.Versioned
import es.wiyarmir.pizco.testing.EventRecorder
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private class RecordingToken : HostCancelToken {
  var cancellations: Int = 0
    private set

  override fun cancel() {
    cancellations++
  }
}

/** A Swift-style handler, written in Kotlin: it only sees JSON text and the exported context. */
private class ScriptedHandler(
  private val validation: (String) -> ValidationOutcome = { ValidationOutcome(true, null) },
  private val key: (String) -> String? = { null },
  private val onStart: (String, ToolContext, ToolCompletion) -> HostCancelToken?,
) : ToolHandler {
  val inputs: MutableList<String> = mutableListOf()
  val contexts: MutableList<ToolContext> = mutableListOf()

  override fun validate(inputJson: String): ValidationOutcome = validation(inputJson)

  override fun operationKey(inputJson: String): String? = key(inputJson)

  override fun start(
    inputJson: String,
    context: ToolContext,
    completion: ToolCompletion,
  ): HostCancelToken? {
    inputs += inputJson
    contexts += context
    return onStart(inputJson, context, completion)
  }
}

private const val TWO_INTS =
  """{"type":"object","properties":{"a":{"type":"integer"},"b":{"type":"integer"}},""" +
    """"required":["a","b"],"additionalProperties":false}"""

private const val ID_AND_NOTE =
  """{"type":"object","properties":{"id":{"type":"string"},"note":{"type":"string"}},""" +
    """"required":["id","note"],"additionalProperties":false}"""

private fun registryOf(
  name: String,
  kind: ToolKind,
  schema: String,
  handler: ToolHandler,
  version: Int = 1,
): ToolRegistryHandle {
  val outcome =
    ToolRegistryHandle.build(
      listOf(ToolBinding(ToolDefinition(name, version, "the $name tool", kind, schema), handler))
    )
  assertTrue(outcome.errors.isEmpty(), outcome.errors.joinToString { "${it.path}: ${it.message}" })
  return outcome.registry!!
}

private fun session(
  id: String,
  registry: ToolRegistryHandle,
  steps: List<ScriptedStep>,
  store: InMemorySessionStore = InMemorySessionStore(),
): Pair<Session, InMemorySessionStore> {
  val config =
    SessionConfig(
      adapter = ScriptedModelAdapter(steps),
      tools = registry.core,
      instructions = "be nice",
      policy = AllowAllPolicy,
      store = store,
    )
  return Session(SessionId(id), config) to store
}

private suspend fun InMemorySessionStore.state(id: String): SessionState = either {
  load(SessionId(id))
}
  .getOrNull()
  .let { assertIs<Versioned<SessionState>>(it).value }

/**
 * Swift-authored tools driven through a real core `Session` (spec §2.4). Every assertion is on a
 * domain effect — the persisted record, the emitted run event, the invocation count — not on text.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ToolAdapterTest {

  @Test
  fun theHandlerSeesCanonicalArgumentsAndCoresOwnIdempotencyKey() = runTest {
    val handler = ScriptedHandler { _, _, completion ->
      completion.succeed("""{"ok":true}""")
      null
    }
    val registry = registryOf("note", ToolKind.WRITE, TWO_INTS, handler)
    // Deliberately out of order: the handler must see the canonical (key-sorted) rendering.
    val arguments = buildJsonObject {
      put("b", JsonPrimitive(2))
      put("a", JsonPrimitive(1))
    }
    val (session, _) =
      session(
        "canonical",
        registry,
        listOf(
          ScriptedModelAdapter.call("note", arguments, id = "a1"),
          ScriptedModelAdapter.text("done"),
        ),
      )

    val result = session.send("hi")

    assertIs<RunResult.Completed>(result)
    assertEquals("""{"a":1,"b":2}""", handler.inputs.single())
    val context = handler.contexts.single()
    assertEquals("""note@1:{"a":1,"b":2}""", context.idempotencyKey)
    assertEquals("canonical", context.sessionId)
    assertEquals("a1", context.actionId)
    assertTrue(context.runId.isNotEmpty())
    assertTrue(context.remainingToolCalls > 0)
    assertTrue(context.remainingWallMillis > 0)
  }

  @Test
  fun businessValidationFailureRejectsTheActionAndTheRunContinues() = runTest {
    val handler =
      ScriptedHandler(validation = { ValidationOutcome(false, "a must be positive") }) { _, _, _ ->
        error("start must not be reached for an invalid input")
      }
    val registry = registryOf("note", ToolKind.WRITE, TWO_INTS, handler)
    val (session, _) =
      session(
        "invalid",
        registry,
        listOf(
          ScriptedModelAdapter.call(
            "note",
            buildJsonObject {
              put("a", JsonPrimitive(-1))
              put("b", JsonPrimitive(0))
            },
            id = "a1",
          ),
          ScriptedModelAdapter.text("recovered"),
        ),
      )
    val events = EventRecorder()

    val result = session.send("hi", events)

    assertEquals("recovered", assertIs<RunResult.Completed>(result).text)
    val rejected = events.ofType<RunEvent.ActionRejected>().single()
    assertEquals(ErrorCodes.INVALID_ARGUMENTS, rejected.code)
    assertEquals("a must be positive", rejected.message)
    assertTrue(handler.inputs.isEmpty(), "a rejected action never starts")
  }

  @Test
  fun operationKeyIsPassedThroughSoASecondWriteIsDeduplicated() = runTest {
    val handler =
      ScriptedHandler(key = { json -> json.substringAfter("\"id\":\"").substringBefore("\"") }) {
        _,
        _,
        completion ->
        completion.succeed("""{"stored":true}""")
        null
      }
    val registry = registryOf("note", ToolKind.WRITE, ID_AND_NOTE, handler)
    // Different arguments in a different order, same operation key: the canonical-arguments
    // fallback would treat these as two operations, so a passed-through key is the only reason
    // the second one is reused rather than executed.
    val first = buildJsonObject {
      put("id", JsonPrimitive("n-1"))
      put("note", JsonPrimitive("first"))
    }
    val second = buildJsonObject {
      put("note", JsonPrimitive("second"))
      put("id", JsonPrimitive("n-1"))
    }
    val (session, _) =
      session(
        "dedupe",
        registry,
        listOf(
          ScriptedModelAdapter.call("note", first, id = "a1"),
          ScriptedModelAdapter.call("note", second, id = "a2"),
          ScriptedModelAdapter.text("done"),
        ),
      )
    val events = EventRecorder()

    val result = session.send("hi", events)

    assertIs<RunResult.Completed>(result)
    assertEquals(1, handler.inputs.size, "the second call must not reach the host")
    assertEquals("""note@1:n-1""", handler.contexts.single().idempotencyKey)
    val deduplicated = events.ofType<RunEvent.ActionDeduplicated>().single()
    assertEquals("a2", deduplicated.actionId.value)
    assertEquals("a1", deduplicated.originalActionId.value)
  }

  @Test
  fun failIsReportedToTheModelWithItsCodeMessageAndRetryHint() = runTest {
    val handler = ScriptedHandler { _, _, completion ->
      completion.fail("rate_limited", "slow down", RetryHint.ADJUST_ARGUMENTS)
      null
    }
    val registry = registryOf("look", ToolKind.READ, TWO_INTS, handler)
    val (session, _) =
      session(
        "failure",
        registry,
        listOf(
          ScriptedModelAdapter.call(
            "look",
            buildJsonObject {
              put("a", JsonPrimitive(1))
              put("b", JsonPrimitive(2))
            },
            id = "a1",
          ),
          ScriptedModelAdapter.text("done"),
        ),
      )
    val events = EventRecorder()

    val result = session.send("hi", events)

    assertIs<RunResult.Completed>(result)
    val completed = events.ofType<RunEvent.ActionCompleted>().single()
    val outcome = assertIs<ToolOutcome.Failure>(completed.outcome)
    assertEquals("rate_limited", outcome.code)
    assertEquals("slow down", outcome.message)
    assertEquals(CoreRetryHint.ADJUST_ARGUMENTS, outcome.retry)
  }

  @Test
  fun uncertainEndsAWriteRunInRecoveryRequired() = runTest {
    val handler = ScriptedHandler { _, _, completion ->
      completion.uncertain("the network dropped mid-commit")
      null
    }
    val registry = registryOf("note", ToolKind.WRITE, TWO_INTS, handler)
    val (session, store) =
      session(
        "uncertain",
        registry,
        listOf(
          ScriptedModelAdapter.call(
            "note",
            buildJsonObject {
              put("a", JsonPrimitive(1))
              put("b", JsonPrimitive(2))
            },
            id = "a1",
          ),
          ScriptedModelAdapter.text("never reached"),
        ),
      )

    val result = session.send("hi")

    val recovery = assertIs<RunResult.RecoveryRequired>(result)
    assertEquals(
      "the network dropped mid-commit",
      assertIs<ActionStatus.Uncertain>(recovery.action.status).message,
    )
    val run = store.state("uncertain").activeRun!!
    assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
    assertEquals(run.actions.single().key, run.recoveryActionKey)
  }

  @Test
  fun cancellingTheRunDuringAWriteCancelsTheTokenAndLeavesTheBarrier() = runTest {
    val token = RecordingToken()
    val handler = ScriptedHandler { _, _, _ -> token }
    val registry = registryOf("note", ToolKind.WRITE, TWO_INTS, handler)
    val store = InMemorySessionStore()
    val steps =
      listOf(
        ScriptedModelAdapter.call(
          "note",
          buildJsonObject {
            put("a", JsonPrimitive(1))
            put("b", JsonPrimitive(2))
          },
          id = "w1",
        ),
        ScriptedModelAdapter.text("never reached"),
      )
    val (session, _) = session("write-cancel", registry, steps, store)

    // The run is driven on its own coroutine and that coroutine is cancelled: this is a genuine
    // run cancellation, not the host calling `completion.cancelled()`.
    val job = launch { session.send("hi") }
    runCurrent()
    assertEquals(1, handler.inputs.size, "the handler must have started before the cancellation")
    job.cancelAndJoin()

    assertEquals(1, token.cancellations)
    val state = store.state("write-cancel")
    val run = state.activeRun!!
    assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
    val record = run.actions.single { it.actionId.value == "w1" }
    assertEquals(
      "cancelled during execution",
      assertIs<ActionStatus.Uncertain>(record.status).message,
    )

    // The barrier stands on the facade boundary too...
    val snapshot = CoreSessionSnapshot(SessionId("write-cancel"), 1, state).toFacade()
    val unresolved = snapshot.unresolvedActions.single()
    assertEquals("note", unresolved.toolName)
    assertEquals("uncertain", unresolved.status)

    // ...and a later send is refused until it is resolved, rather than replaying the write.
    val (resumed, _) = session("write-cancel", registry, steps, store)
    val failed = assertIs<RunResult.Failed>(resumed.send("again"))
    assertEquals(FailureCodes.INVALID_RESUME, failed.failure.code)
    assertEquals(1, handler.inputs.size, "the refused send must not reach the host again")
  }

  @Test
  fun cancellingTheRunDuringAReadCancelsTheTokenAndLeavesNoBarrier() = runTest {
    val token = RecordingToken()
    val handler = ScriptedHandler { _, _, _ -> token }
    val registry = registryOf("look", ToolKind.READ, TWO_INTS, handler)
    val store = InMemorySessionStore()
    val (session, _) =
      session(
        "read-cancel",
        registry,
        listOf(
          ScriptedModelAdapter.call(
            "look",
            buildJsonObject {
              put("a", JsonPrimitive(1))
              put("b", JsonPrimitive(2))
            },
            id = "r1",
          )
        ),
        store,
      )

    val job = launch { session.send("hi") }
    runCurrent()
    assertEquals(1, handler.inputs.size)
    job.cancelAndJoin()

    assertEquals(1, token.cancellations)
    val state = store.state("read-cancel")
    assertNull(state.activeRun, "a cancelled READ leaves no unresolved run")
    val record = state.completedActions.single { it.actionId.value == "r1" }
    assertIs<ActionStatus.Cancelled>(record.status)
    val snapshot = CoreSessionSnapshot(SessionId("read-cancel"), 1, state).toFacade()
    assertTrue(snapshot.unresolvedActions.isEmpty())
  }

  @Test
  fun aHostDeclaredCancellationOfAWriteLeavesTheSameBarrierAsARunCancellation() = runTest {
    val handler = ScriptedHandler { _, _, completion ->
      completion.cancelled()
      null
    }
    val registry = registryOf("note", ToolKind.WRITE, TWO_INTS, handler)
    val store = InMemorySessionStore()
    val (session, _) =
      session(
        "host-cancel",
        registry,
        listOf(
          ScriptedModelAdapter.call(
            "note",
            buildJsonObject {
              put("a", JsonPrimitive(1))
              put("b", JsonPrimitive(2))
            },
            id = "w1",
          )
        ),
        store,
      )

    val job = launch { session.send("hi") }
    job.join()

    assertTrue(job.isCancelled, "completion.cancelled() is a genuine cancellation, not a failure")
    val run = store.state("host-cancel").activeRun!!
    assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
    assertEquals(
      "cancelled during execution",
      assertIs<ActionStatus.Uncertain>(run.actions.single().status).message,
    )
  }

  @Test
  fun unparseableOutputJsonFromAReadToolBecomesAToolError() = runTest {
    val handler = ScriptedHandler { _, _, completion ->
      completion.succeed("not json at all")
      null
    }
    val registry = registryOf("look", ToolKind.READ, TWO_INTS, handler)
    val (session, _) =
      session(
        "bad-output",
        registry,
        listOf(
          ScriptedModelAdapter.call(
            "look",
            buildJsonObject {
              put("a", JsonPrimitive(1))
              put("b", JsonPrimitive(2))
            },
            id = "a1",
          ),
          ScriptedModelAdapter.text("done"),
        ),
      )
    val events = EventRecorder()

    val result = session.send("hi", events)

    assertIs<RunResult.Completed>(result)
    val outcome =
      assertIs<ToolOutcome.Failure>(events.ofType<RunEvent.ActionCompleted>().single().outcome)
    assertEquals(ErrorCodes.TOOL_ERROR, outcome.code)
    assertTrue(outcome.message.contains("not valid JSON"), outcome.message)
  }

  @Test
  fun aSchemaViolationIsRejectedByCoreBeforeTheHandlerSeesIt() = runTest {
    val handler =
      ScriptedHandler(validation = { error("business validation must not run") }) { _, _, _ ->
        error("start must not run")
      }
    val registry = registryOf("note", ToolKind.WRITE, TWO_INTS, handler)
    val (session, _) =
      session(
        "schema",
        registry,
        listOf(
          // "b" is missing and "a" is a string: both violate the declared schema.
          ScriptedModelAdapter.call(
            "note",
            JsonObject(mapOf("a" to JsonPrimitive("one"))),
            id = "a1",
          ),
          ScriptedModelAdapter.text("done"),
        ),
      )
    val events = EventRecorder()

    val result = session.send("hi", events)

    assertIs<RunResult.Completed>(result)
    assertEquals(ErrorCodes.SCHEMA_INVALID, events.ofType<RunEvent.ActionRejected>().single().code)
  }
}
