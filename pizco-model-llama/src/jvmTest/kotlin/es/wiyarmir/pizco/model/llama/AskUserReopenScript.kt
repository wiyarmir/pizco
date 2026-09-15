package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.testing.RecordingTool
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlinx.serialization.Serializable

@Serializable data class AddItemInput(val name: String, val quantity: Int? = null)

@Serializable data class AddItemOutput(val added: String)

/**
 * ASK_USER, reopen, send: driven through a real core [Session] so the fixture holds a
 * [ModelRequest] core actually produced, not one hand-typed from the design document.
 *
 * Core persists the question as an actionless `Message.Assistant` before the run finishes, so the
 * request the second session hands the adapter is exactly the ambiguous history §2.2 describes.
 */
object AskUserReopenScript {

  const val INSTRUCTIONS: String = "You keep the user's shopping list."

  private val addItemSchema =
    Schema.Obj(
      properties =
        mapOf(
          "name" to Schema.Str(description = "The item to add.", maxLength = 60),
          "quantity" to Schema.Int(description = "How many.", minimum = 1),
        ),
      required = setOf("name"),
    )

  private fun addItemTool() =
    RecordingTool(
      name = "add_item",
      inputSerializer = AddItemInput.serializer(),
      outputSerializer = AddItemOutput.serializer(),
      inputSchema = addItemSchema,
      kind = ToolKind.WRITE,
      description = "Add one item to the shopping list.",
      behaviour = { input, _ -> AddItemOutput(input.name) },
    )

  /** The request the adapter receives on the send that follows the reopen. */
  suspend fun requestAfterReopen(): ModelRequest {
    val store = InMemorySessionStore()
    val sessionId = SessionId("ask-user-reopen")

    val asking = ScriptedModelAdapter(listOf(ScriptedModelAdapter.askUser("How many do you want?")))
    Session(sessionId, config(asking, store)).send("add apples")

    // A different Session instance over the same store: the process-level reopen of §2.2.
    val answering = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("Added two apples.")))
    val reopened = Session(sessionId, config(answering, store))
    reopened.open()
    reopened.send("two")

    return answering.requests.single()
  }

  private fun config(adapter: ScriptedModelAdapter, store: InMemorySessionStore) =
    SessionConfig(
      adapter = adapter,
      tools = ToolRegistry.build { add(addItemTool()) },
      instructions = INSTRUCTIONS,
      store = store,
    )
}
