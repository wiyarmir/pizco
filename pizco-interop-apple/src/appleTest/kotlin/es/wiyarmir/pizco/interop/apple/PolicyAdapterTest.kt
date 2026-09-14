package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.testing.EventRecorder
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private class PolicyToken : HostCancelToken {
  var cancellations: Int = 0
    private set

  override fun cancel() {
    cancellations++
  }
}

/** A Swift-style policy, written in Kotlin: names and JSON text, nothing of core's. */
private class ScriptedPolicyHandler(
  private val narrow: (List<String>) -> List<String> = { it },
  private val token: HostCancelToken? = null,
  private val startOnly: Boolean = false,
  private val onDecide: (ActionToDecide, DecisionCompletion) -> Unit = { _, c -> c.allow() },
) : PolicyHandler {
  val actions: MutableList<ActionToDecide> = mutableListOf()
  val registeredSeen: MutableList<List<String>> = mutableListOf()
  val turns: MutableList<Int> = mutableListOf()

  override fun allowedTools(
    sessionId: String,
    runId: String,
    turn: Int,
    registered: List<String>,
  ): List<String> {
    registeredSeen += registered
    turns += turn
    return narrow(registered)
  }

  override fun startDecide(
    action: ActionToDecide,
    sessionId: String,
    runId: String,
    turn: Int,
    completion: DecisionCompletion,
  ): HostCancelToken? {
    actions += action
    if (!startOnly) onDecide(action, completion)
    return token
  }
}

/** A tool that records how often it actually ran. */
private class CountingToolHandler(private val key: String? = null) : ToolHandler {
  var starts: Int = 0
    private set

  override fun validate(inputJson: String): ValidationOutcome = ValidationOutcome(true, null)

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

private const val ONE_INT =
  """{"type":"object","properties":{"a":{"type":"integer"}},""" +
    """"required":["a"],"additionalProperties":false}"""

private fun registryOf(vararg bindings: ToolBinding): ToolRegistryHandle {
  val outcome = ToolRegistryHandle.build(bindings.toList())
  assertTrue(outcome.errors.isEmpty(), outcome.errors.joinToString { it.message })
  return assertNotNull(outcome.registry)
}

private fun binding(name: String, kind: ToolKind, handler: ToolHandler, version: Int = 1) =
  ToolBinding(ToolDefinition(name, version, "the $name tool", kind, ONE_INT), handler)

private fun session(
  id: String,
  registry: ToolRegistryHandle,
  policy: PolicyHandler,
  steps: List<ScriptedStep>,
): Pair<Session, ScriptedModelAdapter> {
  val adapter = ScriptedModelAdapter(steps)
  val config =
    SessionConfig(
      adapter = adapter,
      tools = registry.core,
      instructions = "be nice",
      policy = HostPolicy(policy, registry.core, LateCompletionCounter()),
      store = InMemorySessionStore(),
    )
  return Session(SessionId(id), config) to adapter
}

private val ONE = buildJsonObject { put("a", JsonPrimitive(1)) }

/**
 * A Swift-authored policy driven through a real core `Session` (spec §2.6). Assertions are on
 * domain effects — the emitted event, the persisted pause, the tool's invocation count, the tool
 * list the model was actually offered.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PolicyAdapterTest {

  @Test
  fun allowLetsTheActionExecute() = runTest {
    val tool = CountingToolHandler()
    val registry = registryOf(binding("note", ToolKind.WRITE, tool))
    val handler = ScriptedPolicyHandler()
    val (session, _) =
      session(
        "allow",
        registry,
        handler,
        listOf(
          ScriptedModelAdapter.call("note", ONE, id = "a1"),
          ScriptedModelAdapter.text("done"),
        ),
      )

    val result = session.send("hi")
    assertIs<RunResult.Completed>(result)
    assertEquals(1, tool.starts)
    assertEquals(1, handler.actions.size)
  }

  @Test
  fun denyRejectsTheActionAndTheToolNeverRuns() = runTest {
    val tool = CountingToolHandler()
    val registry = registryOf(binding("note", ToolKind.WRITE, tool))
    val handler = ScriptedPolicyHandler(onDecide = { _, c -> c.deny("not on a weekend") })
    val (session, _) =
      session(
        "deny",
        registry,
        handler,
        listOf(
          ScriptedModelAdapter.call("note", ONE, id = "a1"),
          ScriptedModelAdapter.text("fine"),
        ),
      )
    val events = EventRecorder()

    val result = session.send("hi", events)
    assertIs<RunResult.Completed>(result)
    assertEquals(0, tool.starts)
    val rejected = events.ofType<RunEvent.ActionRejected>().single()
    assertEquals(ErrorCodes.DENIED, rejected.code)
    assertEquals("not on a weekend", rejected.message)
    assertEquals("note", rejected.toolName)
  }

  @Test
  fun requireConfirmationPausesTheRunWithThePromptAndItsExpiry() = runTest {
    val tool = CountingToolHandler()
    val registry = registryOf(binding("note", ToolKind.WRITE, tool))
    val handler =
      ScriptedPolicyHandler(onDecide = { _, c -> c.requireConfirmation("really?", 60_000L) })
    val (session, _) =
      session("ttl", registry, handler, listOf(ScriptedModelAdapter.call("note", ONE, id = "a1")))
    val events = EventRecorder()

    val result = session.send("hi", events)
    val awaiting = assertIs<RunResult.AwaitingConfirmation>(result)
    assertEquals("really?", awaiting.pending.prompt)
    assertEquals(
      awaiting.pending.createdAtMillis + 60_000L,
      assertNotNull(awaiting.pending.expiresAtMillis),
    )
    assertEquals(0, tool.starts)
    assertEquals(awaiting.pending, events.ofType<RunEvent.ConfirmationRequired>().single().pending)
  }

  @Test
  fun aConfirmationWithoutATtlNeverExpires() = runTest {
    val registry = registryOf(binding("note", ToolKind.WRITE, CountingToolHandler()))
    val handler =
      ScriptedPolicyHandler(onDecide = { _, c -> c.requireConfirmation("really?", null) })
    val (session, _) =
      session("nottl", registry, handler, listOf(ScriptedModelAdapter.call("note", ONE, id = "a1")))

    val awaiting = assertIs<RunResult.AwaitingConfirmation>(session.send("hi"))
    assertNull(awaiting.pending.expiresAtMillis)
  }

  @Test
  fun narrowingTheAllowedToolsReachesTheTurnEngine() = runTest {
    val registry =
      registryOf(
        binding("note", ToolKind.WRITE, CountingToolHandler()),
        binding("peek", ToolKind.READ, CountingToolHandler()),
      )
    val handler = ScriptedPolicyHandler(narrow = { names -> names.filter { it == "peek" } })
    val (session, adapter) =
      session("narrow", registry, handler, listOf(ScriptedModelAdapter.text("done")))
    val events = EventRecorder()

    assertIs<RunResult.Completed>(session.send("hi", events))
    assertEquals(setOf("note", "peek"), handler.registeredSeen.single().toSet())
    assertEquals(listOf("peek"), adapter.requests.single().tools.map { it.name })
    assertEquals(setOf("peek"), events.ofType<RunEvent.TurnStarted>().single().allowedTools)
  }

  @Test
  fun namesThePolicyInventsAreIntersectedAway() = runTest {
    val registry = registryOf(binding("note", ToolKind.WRITE, CountingToolHandler()))
    val handler = ScriptedPolicyHandler(narrow = { it + "ghost" })
    val (session, adapter) =
      session("widen", registry, handler, listOf(ScriptedModelAdapter.text("done")))
    val events = EventRecorder()

    assertIs<RunResult.Completed>(session.send("hi", events))
    assertEquals(listOf("note"), adapter.requests.single().tools.map { it.name })
    assertEquals(setOf("note"), events.ofType<RunEvent.TurnStarted>().single().allowedTools)
  }

  @Test
  fun theActionToDecideCarriesTheRegistrysKindAndOperationKey() = runTest {
    val registry =
      registryOf(
        binding("note", ToolKind.WRITE, CountingToolHandler(key = "note-key"), version = 3),
        binding("peek", ToolKind.READ, CountingToolHandler()),
      )
    val handler = ScriptedPolicyHandler()
    val (session, _) =
      session(
        "derived",
        registry,
        handler,
        listOf(
          ScriptedModelAdapter.call("note", ONE, id = "a1"),
          ScriptedModelAdapter.call("peek", ONE, id = "a2"),
          ScriptedModelAdapter.text("done"),
        ),
      )

    assertIs<RunResult.Completed>(session.send("hi"))
    assertEquals(2, handler.actions.size)
    val write = handler.actions[0]
    assertEquals("note", write.toolName)
    assertEquals(3, write.toolVersion)
    assertEquals(ToolKind.WRITE, write.kind)
    assertEquals("note-key", write.operationKey)
    assertEquals("""{"a":1}""", write.argumentsJson)
    val read = handler.actions[1]
    assertEquals(ToolKind.READ, read.kind)
    assertNull(read.operationKey)
  }

  @Test
  fun cancellingTheRunWhileDecideIsSuspendedCancelsTheToken() = runTest {
    val token = PolicyToken()
    val tool = CountingToolHandler()
    val registry = registryOf(binding("note", ToolKind.WRITE, tool))
    val handler = ScriptedPolicyHandler(token = token, startOnly = true)
    val (session, _) =
      session(
        "cancel",
        registry,
        handler,
        listOf(ScriptedModelAdapter.call("note", ONE, id = "a1")),
      )

    var caught: Throwable? = null
    val job = launch {
      try {
        session.send("hi")
      } catch (e: CancellationException) {
        caught = e
        throw e
      }
    }
    runCurrent()
    assertEquals(1, handler.actions.size)
    assertEquals(0, token.cancellations)
    assertEquals(0, tool.starts)

    job.cancelAndJoin()
    assertEquals(1, token.cancellations)
    assertEquals(0, tool.starts)
    assertIs<CancellationException>(caught)
  }
}
