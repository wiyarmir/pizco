package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.RetryHint
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class HistoryTest {

  private val addItem =
    ToolSpec(
      name = "add_item",
      version = 1,
      description = "Add one item to the list.",
      inputSchema =
        Schema.Obj(properties = mapOf("name" to Schema.Str()), required = setOf("name")),
    )

  private fun request(
    messages: List<Message>,
    tools: List<ToolSpec> = listOf(addItem),
    repairHint: String? = null,
  ) =
    ModelRequest(
      instructions = "be nice",
      messages = messages,
      tools = tools,
      limits = GenerationLimits(),
      repairHint = repairHint,
    )

  /**
   * Core persists an ASK_USER response as an actionless `Message.Assistant`, so after a reopen a
   * question is indistinguishable from a plain reply: both render as the canonical `respond`
   * envelope, and the user's answer is a plain `user` message.
   */
  @Test
  fun askUserThenAnswerRendersAsRespondThenUser() {
    val prepared =
      LlamaProtocol.prepare(
        request(
          listOf(
            Message.User("add something"),
            Message.Assistant("How many do you want?"),
            Message.User("three"),
          )
        ),
        constrained = false,
      )

    val history = prepared.messages.drop(1)
    assertEquals(
      listOf("user", "assistant", "user"),
      history.map { it.role },
      "system message then the three history messages",
    )
    assertEquals("add something", history[0].content)
    assertEquals(
      """{"action":"respond","text":"How many do you want?"}""",
      history[1].content,
      "an actionless assistant message is always the respond envelope",
    )
    assertEquals("three", history[2].content)
  }

  @Test
  fun systemMessageExplainsThatEarlierQuestionsAppearAsRespond() {
    val system = LlamaProtocol.prepare(request(emptyList()), constrained = false).messages.first()
    assertEquals("system", system.role)
    assertTrue(
      system.content.contains("respond"),
      "the envelope rules name the respond form for earlier questions",
    )
    assertTrue(system.content.contains("earlier questions"), system.content)
  }

  /**
   * The assistant's `call` envelope carries no id, so the rules must not tell the model it was
   * given one: `call_id` only ever appears on a tool-role message the runtime writes.
   */
  @Test
  fun theRulesNeverAskTheModelToWriteACallId() {
    val system = LlamaProtocol.prepare(request(emptyList()), constrained = false).messages.first()
    assertTrue(
      system.content.contains("""You never write a "call_id" yourself."""),
      system.content,
    )
    assertTrue(
      !system.content.contains("the one you were given"),
      "the rules must not claim the model was handed a call_id",
    )
  }

  @Test
  fun callAndResultCorrelateByCallId() {
    val actionId = ActionId("action-7")
    val prepared =
      LlamaProtocol.prepare(
        request(
          listOf(
            Message.User("add milk"),
            Message.Assistant(
              text = "",
              actions =
                listOf(
                  ActionRequest(
                    actionId,
                    "add_item",
                    buildJsonObject { put("name", JsonPrimitive("milk")) },
                  )
                ),
            ),
            Message.ToolResult(
              actionId,
              "add_item",
              ToolOutcome.Success(buildJsonObject { put("id", JsonPrimitive(1)) }),
            ),
          )
        ),
        constrained = false,
      )

    val history = prepared.messages.drop(1)
    assertEquals(listOf("user", "assistant", "tool"), history.map { it.role })
    assertEquals(
      """{"action":"call","tool":"add_item","arguments":{"name":"milk"}}""",
      history[1].content,
    )
    assertEquals(
      """{"tool":"add_item","call_id":"action-7","result":{"id":1}}""",
      history[2].content,
    )
  }

  @Test
  fun toolFailureRendersTheErrorObject() {
    val prepared =
      LlamaProtocol.prepare(
        request(
          listOf(
            Message.ToolResult(
              ActionId("action-9"),
              "add_item",
              ToolOutcome.Failure("schema_invalid", "name is required", RetryHint.ADJUST_ARGUMENTS),
            )
          )
        ),
        constrained = false,
      )

    assertEquals(
      """{"tool":"add_item","call_id":"action-9","error":{"code":"schema_invalid",""" +
        """"message":"name is required","retry":"ADJUST_ARGUMENTS"}}""",
      prepared.messages.drop(1).single().content,
    )
  }

  @Test
  fun repairHintIsAppendedToTheSystemMessageOnlyWhenSet() {
    val without = LlamaProtocol.prepare(request(emptyList()), constrained = false)
    assertTrue(
      !without.messages.first().content.contains("truncated"),
      without.messages.first().content,
    )

    val with =
      LlamaProtocol.prepare(request(emptyList(), repairHint = "truncated"), constrained = false)
    assertTrue(with.messages.first().content.endsWith("truncated"), with.messages.first().content)
    assertEquals(1, with.messages.size, "the hint does not add a message")
  }

  @Test
  fun grammarIsPresentOnlyInConstrainedMode() {
    val messages = listOf<Message>(Message.User("hi"))
    assertEquals(null, LlamaProtocol.prepare(request(messages), constrained = false).grammar)
    val constrained = LlamaProtocol.prepare(request(messages), constrained = true)
    assertTrue(constrained.grammar.orEmpty().contains("root ::="), constrained.grammar.orEmpty())
    assertEquals(
      LlamaProtocol.prepare(request(messages), constrained = false).messages,
      constrained.messages,
      "nothing but the grammar differs between the two modes",
    )
  }

  @Test
  fun limitsArePassedThrough() {
    val prepared =
      LlamaProtocol.prepare(
        ModelRequest(
          instructions = "be nice",
          messages = emptyList(),
          tools = emptyList(),
          limits = GenerationLimits(maxOutputTokens = 256, deadline = kotlin.time.Duration.ZERO),
        ),
        constrained = false,
      )
    assertEquals(256, prepared.maxOutputTokens)
    assertEquals(kotlin.time.Duration.ZERO, prepared.remaining)
  }

  @Test
  fun toolsAreRenderedAsCompactJsonSchema() {
    val system = LlamaProtocol.prepare(request(emptyList()), constrained = false).messages.first()
    assertTrue(system.content.contains(""""name":"add_item""""), system.content)
    assertTrue(system.content.contains(""""description":"Add one item to the list.""""))
    assertTrue(system.content.contains(""""additionalProperties":false"""), system.content)
  }
}
