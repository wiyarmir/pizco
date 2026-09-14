package es.wiyarmir.pizco.example.domain

import arrow.core.raise.Raise
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.IdGenerator
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.example.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/**
 * The app's tools driven by a real core [Session], so the app-owned contracts are exercised the way
 * the instrumented tests will exercise them.
 *
 * The idempotency key is recorded by a decorating [Tool] rather than by a [ToolHooks] callback:
 * [ToolHooks] deliberately carries only the decoded input (it exists so tests can suspend around
 * the commit), and [ToolContext] is what carries the key. See the task report.
 */
private class RecordingAddItemTool(private val delegate: AddItemTool) :
  Tool<AddItemInput, AddItemOutput> by delegate {
  var idempotencyKeys: MutableList<String> = mutableListOf()

  context(_: Raise<ToolFailure>)
  override suspend fun execute(input: AddItemInput, context: ToolContext): AddItemOutput {
    idempotencyKeys += context.idempotencyKey
    return delegate.execute(input, context)
  }
}

class ToolsThroughCoreTest {
  private fun session(
    tool: Tool<AddItemInput, AddItemOutput>,
    adapter: ScriptedModelAdapter,
  ): Session {
    var counter = 0
    return Session(
      SessionId("session-1"),
      SessionConfig(
        adapter = adapter,
        tools = ToolRegistry.build { add(tool) },
        instructions = ShoppingInstructions.TEXT,
        policy = ShoppingPolicy(),
        store = InMemorySessionStore(),
        idGenerator = IdGenerator { "id-${counter++}" },
      ),
    )
  }

  @Test
  fun addItemRunsEndToEndThroughASession() = runTest {
    val list = ShoppingList()
    val tool = RecordingAddItemTool(AddItemTool(list))
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls = listOf(ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1")),
          ),
          ScriptedModelAdapter.respond("added milk"),
        )
      )
    val session = session(tool, adapter)

    val result = session.send("add two milks")

    assertIs<RunResult.Completed>(result)
    assertEquals("added milk", result.text)
    assertEquals(listOf(Item("milk", 2)), list.items.value)
    val entry = list.ledger.single()
    assertEquals("add_item:req-1", entry.operationKey)
    assertEquals(1, entry.sequence)
    assertEquals(listOf("add_item@1:add_item:req-1"), tool.idempotencyKeys)
  }

  @Test
  fun anOverLargeQuantityIsRejectedAsBusinessValidationAndTheRepairSucceeds() = runTest {
    val list = ShoppingList()
    val tool = RecordingAddItemTool(AddItemTool(list))
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 100, requestId = "req-1", actionId = "a-1")
              ),
          ),
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 5, requestId = "req-2", actionId = "a-2")
              ),
          ),
          ScriptedModelAdapter.respond("added five milks"),
        )
      )
    val session = session(tool, adapter)
    val rejections = mutableListOf<RunEvent.ActionRejected>()

    val result =
      session.send("add a hundred milks") { event ->
        if (event is RunEvent.ActionRejected) rejections += event
      }

    // The ceiling is business validation, not the schema: INVALID_ARGUMENTS (Tool.validate said
    // Invalid), never SCHEMA_INVALID, and the message names the rule so the model can repair.
    val rejection = rejections.single()
    assertEquals(ErrorCodes.INVALID_ARGUMENTS, rejection.code)
    assertEquals("add_item", rejection.toolName)
    assertEquals("quantity must be between 1 and 99", rejection.message)
    assertTrue(tool.idempotencyKeys.none { it.endsWith("req-1") }, "${tool.idempotencyKeys}")

    // The repaired call executes exactly once.
    assertIs<RunResult.Completed>(result)
    assertEquals(listOf(Item("milk", 5)), list.items.value)
    assertEquals("add_item:req-2", list.ledger.single().operationKey)
    assertEquals(listOf("add_item@1:add_item:req-2"), tool.idempotencyKeys)
  }
}
