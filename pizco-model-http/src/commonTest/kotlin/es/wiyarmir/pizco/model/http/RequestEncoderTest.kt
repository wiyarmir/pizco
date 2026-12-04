package es.wiyarmir.pizco.model.http

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.RetryHint
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.schema.toJsonSchema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class RequestEncoderTest {

  private val config = OpenAiChatConfig(baseUrl = "https://example.test/v1", model = "m-1")

  private val searchTool =
    ToolSpec(
      name = "search",
      version = 1,
      description = "Find restaurants",
      inputSchema = Schema.Obj(properties = mapOf("query" to Schema.Str())),
    )

  @Test
  fun roundTripsTranscriptWithPairedToolResults() {
    val request =
      ModelRequest(
        instructions = "You are helpful.",
        messages =
          listOf(
            Message.User("find tapas"),
            Message.Assistant(
              text = "Looking",
              actions =
                listOf(
                  ActionRequest(
                    ActionId("call_1"),
                    "search",
                    buildJsonObject {
                      put("query", "tapas")
                      put("limit", 3)
                    },
                  )
                ),
            ),
            Message.ToolResult(
              actionId = ActionId("call_1"),
              toolName = "search",
              outcome = ToolOutcome.Success(JsonPrimitive("ok")),
            ),
          ),
        tools = listOf(searchTool),
        limits = GenerationLimits(),
      )

    val messages = RequestEncoder.body(request, config)["messages"]!!.jsonArray
    assertEquals(
      listOf("system", "user", "assistant", "tool"),
      messages.map { it.jsonObject["role"]!!.jsonPrimitive.content },
    )
    assertEquals("You are helpful.", messages[0].jsonObject["content"]!!.jsonPrimitive.content)
    assertEquals("find tapas", messages[1].jsonObject["content"]!!.jsonPrimitive.content)

    val assistant = messages[2].jsonObject
    assertEquals("Looking", assistant["content"]!!.jsonPrimitive.content)
    val call = assistant["tool_calls"]!!.jsonArray.single().jsonObject
    assertEquals("call_1", call["id"]!!.jsonPrimitive.content)
    assertEquals("function", call["type"]!!.jsonPrimitive.content)
    assertEquals("search", call["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
    assertEquals(
      """{"limit":3,"query":"tapas"}""",
      call["function"]!!.jsonObject["arguments"]!!.jsonPrimitive.content,
    )

    val toolMessage = messages[3].jsonObject
    assertEquals("call_1", toolMessage["tool_call_id"]!!.jsonPrimitive.content)
    assertEquals("""{"ok":true,"output":"ok"}""", toolMessage["content"]!!.jsonPrimitive.content)
  }

  @Test
  fun assistantContentIsNullWhenTextEmpty() {
    val request =
      requestOf(
        Message.Assistant(
          text = "",
          actions = listOf(ActionRequest(ActionId("c1"), "search", JsonObject(emptyMap()))),
        )
      )
    val assistant = RequestEncoder.body(request, config)["messages"]!!.jsonArray[1].jsonObject
    assertEquals(JsonNull, assistant["content"])
  }

  @Test
  fun repairHintAppendedAsSystem() {
    val request =
      ModelRequest(
        instructions = "base",
        messages = listOf(Message.User("hi")),
        tools = emptyList(),
        limits = GenerationLimits(),
        repairHint = "two tools at once",
      )
    val messages = RequestEncoder.body(request, config)["messages"]!!.jsonArray
    assertEquals(
      listOf("system", "user", "system"),
      messages.map { it.jsonObject["role"]!!.jsonPrimitive.content },
    )
    assertEquals(
      "Your previous response was invalid: two tools at once. Respond again.",
      messages.last().jsonObject["content"]!!.jsonPrimitive.content,
    )
  }

  @Test
  fun askUserAlwaysOffered() {
    val withoutTools = RequestEncoder.body(requestOf(), config)["tools"]!!.jsonArray
    assertEquals(listOf("ask_user"), withoutTools.map { it.functionName() })

    val withTools =
      RequestEncoder.body(requestOf(tools = listOf(searchTool)), config)["tools"]!!.jsonArray
    assertEquals(listOf("search", "ask_user"), withTools.map { it.functionName() })

    val domain = withTools[0].jsonObject["function"]!!.jsonObject
    assertEquals("function", withTools[0].jsonObject["type"]!!.jsonPrimitive.content)
    assertEquals("Find restaurants", domain["description"]!!.jsonPrimitive.content)
    assertEquals(searchTool.inputSchema.toJsonSchema(), domain["parameters"]!!.jsonObject)

    val askUser = withTools[1].jsonObject
    assertEquals(RequestEncoder.askUserToolSpec("ask_user"), askUser)
    val parameters = askUser["function"]!!.jsonObject["parameters"]!!.jsonObject
    assertEquals("object", parameters["type"]!!.jsonPrimitive.content)
    assertEquals(
      "string",
      parameters["properties"]!!
        .jsonObject["question"]!!
        .jsonObject["type"]!!
        .jsonPrimitive
        .content,
    )
    assertEquals(
      listOf("question"),
      parameters["required"]!!.jsonArray.map { it.jsonPrimitive.content },
    )
    assertEquals(false, parameters["additionalProperties"]!!.jsonPrimitive.boolean)
  }

  @Test
  fun askUserToolSpecHonoursConfiguredName() {
    val renamed =
      OpenAiChatConfig(
        baseUrl = "https://example.test/v1",
        model = "m",
        askUserToolName = "prompt_human",
      )
    val tools = RequestEncoder.body(requestOf(), renamed)["tools"]!!.jsonArray
    assertEquals(listOf("prompt_human"), tools.map { it.functionName() })
  }

  @Test
  fun flagsAndLimits() {
    val body = RequestEncoder.body(requestOf(), config)
    assertEquals("m-1", body["model"]!!.jsonPrimitive.content)
    assertEquals(true, body["stream"]!!.jsonPrimitive.boolean)
    assertEquals(
      true,
      body["stream_options"]!!.jsonObject["include_usage"]!!.jsonPrimitive.boolean,
    )
    assertEquals("auto", body["tool_choice"]!!.jsonPrimitive.content)
    assertEquals(false, body["parallel_tool_calls"]!!.jsonPrimitive.boolean)
    assertNull(body["max_tokens"])
    assertNull(body["temperature"])

    val bounded =
      RequestEncoder.body(
        requestOf(limits = GenerationLimits(maxOutputTokens = 128)),
        config.copy(temperature = 0.25),
      )
    assertEquals(128, bounded["max_tokens"]!!.jsonPrimitive.int)
    assertEquals("0.25", bounded["temperature"]!!.jsonPrimitive.content)
  }

  @Test
  fun seedSentWhenSet() {
    val body = RequestEncoder.body(requestOf(), config.copy(seed = 42))
    assertEquals(42, body["seed"]!!.jsonPrimitive.int)
  }

  @Test
  fun seedAbsentWhenNull() {
    val body = RequestEncoder.body(requestOf(), config)
    assertNull(body["seed"])
  }

  @Test
  fun toolResultSuccessAndFailureContent() {
    val request =
      requestOf(
        Message.ToolResult(
          ActionId("c1"),
          "search",
          ToolOutcome.Success(buildJsonObject { put("hits", 2) }),
        ),
        Message.ToolResult(
          ActionId("c2"),
          "book",
          ToolOutcome.Failure("tool_error", "no table", RetryHint.LATER),
        ),
      )
    val messages = RequestEncoder.body(request, config)["messages"]!!.jsonArray
    assertEquals(
      """{"ok":true,"output":{"hits":2}}""",
      messages[1].jsonObject["content"]!!.jsonPrimitive.content,
    )
    assertEquals(
      """{"ok":false,"code":"tool_error","message":"no table","retry":"LATER"}""",
      messages[2].jsonObject["content"]!!.jsonPrimitive.content,
    )
  }

  @Test
  fun credentialsNeverAppearInTheBody() {
    val secret = config.copy(apiKey = "sk-secret-value")
    val body = RequestEncoder.body(requestOf(Message.User("hi")), secret).toString()
    assertTrue("sk-secret-value" !in body, "the body must never carry the credential")
  }

  @Test
  fun imagePartsEncodeInOrderAsDataUrls() {
    val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 1, 2, 3)
    val jpegBytes = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 4, 5)
    val png = ImageRef("img-png", "image/png", pngBytes.size.toLong(), "a".repeat(64))
    val jpeg = ImageRef("img-jpeg", "image/jpeg", jpegBytes.size.toLong(), "b".repeat(64))
    val user =
      Message.User(
        listOf(UserPart.Text("a"), UserPart.Image(png), UserPart.Text("b"), UserPart.Image(jpeg))
      )
    val request = requestOf(user).copy(images = mapOf(png to pngBytes, jpeg to jpegBytes))

    val content =
      RequestEncoder.body(request, config)["messages"]!!
        .jsonArray[1]
        .jsonObject["content"]!!
        .jsonArray
    assertEquals(
      listOf("text", "image_url", "text", "image_url"),
      content.map { it.jsonObject["type"]!!.jsonPrimitive.content },
    )
    assertEquals("a", content[0].jsonObject["text"]!!.jsonPrimitive.content)
    assertEquals("b", content[2].jsonObject["text"]!!.jsonPrimitive.content)
    assertEquals(
      "data:image/png;base64," + Base64.encode(pngBytes),
      content[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content,
    )
    assertEquals(
      "data:image/jpeg;base64," + Base64.encode(jpegBytes),
      content[3].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content,
    )
  }

  @Test
  fun textOnlyUserKeepsStringContent() {
    val user = Message.User(listOf(UserPart.Text("a"), UserPart.Text("b")))
    val content =
      RequestEncoder.body(requestOf(user), config)["messages"]!!
        .jsonArray[1]
        .jsonObject["content"]!!
    assertEquals(JsonPrimitive("a\nb"), content)
  }

  @Test
  fun missingImageBytesIsAnIllegalState() {
    val ref = ImageRef("gone", "image/png", 3, "c".repeat(64))
    val request = requestOf(Message.User(listOf(UserPart.Image(ref))))
    assertFailsWith<IllegalStateException> { RequestEncoder.body(request, config) }
  }

  private fun JsonElement.functionName() =
    jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content

  private fun requestOf(
    vararg messages: Message,
    tools: List<ToolSpec> = emptyList(),
    limits: GenerationLimits = GenerationLimits(),
  ) =
    ModelRequest(
      instructions = "base",
      messages = messages.toList(),
      tools = tools,
      limits = limits,
    )
}
