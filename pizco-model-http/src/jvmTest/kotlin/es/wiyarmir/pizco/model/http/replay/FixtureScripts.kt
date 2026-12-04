package es.wiyarmir.pizco.model.http.replay

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ImageInput
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The scripted transcripts behind the synthetic fixtures.
 *
 * One script per fixture, holding both halves of the exchange: the [ModelRequest]s a host would
 * make and the SSE bodies a server would answer with. `FixtureAuthoringTest` runs the real
 * `RequestEncoder` over the requests to write the committed JSON, and `FixtureReplayTest` replays
 * the committed JSON by making the very same requests — so a fixture whose request body drifts away
 * from what the encoder produces today is caught by the replay, not papered over by re-recording.
 */
internal data class Script(
  val name: String,
  val config: OpenAiChatConfig,
  val requests: List<ModelRequest>,
  val responses: List<RecordedResponse>,
  val expected: List<ExpectedTerminal>,
)

internal object FixtureScripts {

  val config: OpenAiChatConfig =
    OpenAiChatConfig(baseUrl = "https://api.test/v1", model = "test-model")

  val searchTool: ToolSpec =
    ToolSpec(
      name = "search",
      version = 1,
      description = "Search restaurants by cuisine.",
      inputSchema = Schema.Obj(properties = mapOf("query" to Schema.Str())),
    )

  /**
   * A generated 1x1 PNG: the fixture records only its digest and size, never these bytes. Declared
   * before [all], which reads it while the object initialises.
   */
  val TINY_PNG: ByteArray =
    Base64.getDecoder()
      .decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg=="
      )

  /**
   * A 64x64 solid red PNG, generated once with `javax.imageio` (`TYPE_INT_RGB`, every pixel
   * `0xFF0000`) and committed as a literal: a JDK's PNG encoder may write different bytes, and the
   * recorded `ollama-image-round-trip` fixture holds this exact file's SHA-256. Never a photo.
   */
  val SMOKE_PNG: ByteArray =
    Base64.getDecoder()
      .decode(
        "iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAIAAAAlC+aJAAAAgUlEQVR4XtXHMQ0AAAwEofdvut3PAQkLu43Wc3pOz+k5Pafn9Jye03N6Ts/pOT2n5/ScntNzek7P6Tk9p+f0nJ7Tc3pOz+k5Pafn9Jye03N6Ts/pOT2n5/ScntNzek7P6Tk9p+f0nJ7Tc3pOz+k5Pafn9Jye03N6Ts/pOT2n5/ScB6nc8OLi+FNtAAAAAElFTkSuQmCC"
      )

  val all: List<Script> =
    listOf(
      textOnly(),
      toolCallAndFollowup(),
      askUser(),
      lengthTruncation(),
      http429(),
      imageParts(),
    )

  // Live captures are replay-only: the authoring helper must never overwrite their wire bytes.
  val byName: Map<String, Script> =
    (all + ollamaAddRoundTrip() + ollamaImageRoundTrip()).associateBy { it.name }

  /**
   * The live image smoke's one turn, as `LiveSmokeTest.imageRoundTripAgainstALiveServer` sends it
   * through a `Session`: the session's instructions, an empty registry and no output-token limit,
   * so the session's request encodes to exactly this script's body (F-26).
   */
  fun ollamaImageRoundTrip(): Script {
    val ref = ImageRef("smoke-png", "image/png", SMOKE_PNG.size.toLong(), sha256Hex(SMOKE_PNG))
    val user =
      Message.User(
        listOf(
          UserPart.Text("What colour is this image? Answer in one word."),
          UserPart.Image(ref),
        )
      )
    return Script(
      name = "ollama-image-round-trip",
      config =
        OpenAiChatConfig(
          baseUrl = "http://127.0.0.1:11434/v1",
          model = "qwen3.8:27b-mlx",
          imageInput = ImageInput(setOf("image/png"), 1, 5_242_880, 5_242_880),
        ),
      requests =
        listOf(
          ModelRequest(
            instructions = LIVE_INSTRUCTIONS,
            messages = listOf(user),
            tools = emptyList(),
            limits = GenerationLimits(),
            images = mapOf(ref to SMOKE_PNG),
          )
        ),
      responses = emptyList(),
      expected = listOf(ExpectedTerminal(finishReason = "STOP")),
    )
  }

  private fun ollamaAddRoundTrip(): Script {
    val add =
      ToolSpec(
        "add",
        1,
        "Add two integers and return their sum.",
        Schema.Obj(properties = mapOf("a" to Schema.Int(), "b" to Schema.Int())),
      )
    val ask = Message.User("Use the add tool to add 2 and 3, then tell me the result.")
    val call =
      ActionRequest(
        ActionId("call_yhw658ts"),
        "add",
        buildJsonObject {
          put("a", 2)
          put("b", 3)
        },
      )
    fun liveRequest(messages: List<Message>, tools: List<ToolSpec> = emptyList()) =
      ModelRequest(
        instructions = "You are a terse assistant. Answer in as few words as possible.",
        messages = messages,
        tools = tools,
        limits = GenerationLimits(),
      )
    return Script(
      name = "ollama-add-round-trip",
      config = OpenAiChatConfig(baseUrl = "http://127.0.0.1:11434/v1", model = "qwen3.8:27b-mlx"),
      requests =
        listOf(
          liveRequest(listOf(Message.User("Reply with exactly the word PONG."))),
          liveRequest(listOf(ask), listOf(add)),
          liveRequest(
            listOf(
              ask,
              Message.Assistant("", listOf(call)),
              Message.ToolResult(
                call.id,
                "add",
                ToolOutcome.Success(kotlinx.serialization.json.JsonPrimitive(5)),
              ),
            ),
            listOf(add),
          ),
        ),
      responses = emptyList(),
      expected =
        listOf(
          ExpectedTerminal(finishReason = "STOP"),
          ExpectedTerminal(finishReason = "TOOL_CALLS", toolNames = listOf("add")),
          ExpectedTerminal(finishReason = "STOP"),
        ),
    )
  }

  // The bodies below carry accented text on purpose: `Chunking.SplitUtf8` cuts inside those
  // multi-byte sequences, which is the framing a naive decoder gets wrong.

  private fun textOnly() =
    Script(
      name = "text-only",
      config = config,
      requests = listOf(request(listOf(Message.User("Where can I eat tapas tonight?")))),
      responses =
        listOf(
          sseResponse(
            content("Hay tapas en el café "),
            content("de la esquina."),
            stop(),
            usage(),
            DONE,
          )
        ),
      expected = listOf(ExpectedTerminal(finishReason = "STOP")),
    )

  private fun toolCallAndFollowup(): Script {
    val first = Message.User("Find a tapas place for tonight.")
    val call =
      ActionRequest(
        id = ActionId("call_1"),
        toolName = "search",
        arguments = buildJsonObject { put("query", "tapas") },
      )
    val result =
      Message.ToolResult(
        actionId = ActionId("call_1"),
        toolName = "search",
        outcome =
          ToolOutcome.Success(
            buildJsonObject {
              put(
                "places",
                buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("Bar Tomate")) },
              )
            }
          ),
      )
    return Script(
      name = "tool-call-and-followup",
      config = config,
      requests =
        listOf(
          request(listOf(first), tools = listOf(searchTool)),
          request(
            listOf(first, Message.Assistant("", listOf(call)), result),
            tools = listOf(searchTool),
          ),
        ),
      responses =
        listOf(
          sseResponse(
            toolCallStart("call_1", "search", """{\"query\":"""),
            toolCallArguments("""\"tapas\"}"""),
            finish("tool_calls"),
            DONE,
          ),
          sseResponse(content("Bar Tomate está libre a las nueve."), stop(), DONE),
        ),
      expected =
        listOf(
          ExpectedTerminal(finishReason = "TOOL_CALLS", toolNames = listOf("search")),
          ExpectedTerminal(finishReason = "STOP"),
        ),
    )
  }

  private fun askUser() =
    Script(
      name = "ask-user",
      config = config,
      requests =
        listOf(request(listOf(Message.User("Book us a table.")), tools = listOf(searchTool))),
      responses =
        listOf(
          sseResponse(
            toolCallStart(
              "call_9",
              "ask_user",
              """{\"question\":\"¿Para cuántas personas?\"}""",
            ),
            finish("tool_calls"),
            DONE,
          )
        ),
      expected = listOf(ExpectedTerminal(finishReason = "ASK_USER")),
    )

  private fun lengthTruncation() =
    Script(
      name = "length-truncation",
      config = config,
      requests = listOf(request(listOf(Message.User("List every tapas bar in the city.")))),
      responses =
        listOf(
          sseResponse(content("Bodega Ángel, Casa Paco, La Venencia, El"), finish("length"), DONE)
        ),
      expected = listOf(ExpectedTerminal(finishReason = "LENGTH")),
    )

  private fun http429() =
    Script(
      name = "http-429",
      config = config,
      requests = listOf(request(listOf(Message.User("Where can I eat tapas tonight?")))),
      responses =
        listOf(
          RecordedResponse(
            status = 429,
            headers = mapOf("Content-Type" to "application/json", "Retry-After" to "20"),
            bodyBase64 = encode(RATE_LIMIT_BODY),
            chunkBoundaries = listOf(RATE_LIMIT_BODY.toByteArray().size),
          )
        ),
      expected = listOf(ExpectedTerminal(failureCode = "http_429")),
    )

  fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun imageParts(): Script {
    val ref = ImageRef("tiny-png", "image/png", TINY_PNG.size.toLong(), sha256Hex(TINY_PNG))
    val user =
      Message.User(listOf(UserPart.Text("What colour is this pixel?"), UserPart.Image(ref)))
    return Script(
      name = "image-parts",
      config = config,
      requests = listOf(request(listOf(user)).copy(images = mapOf(ref to TINY_PNG))),
      responses = listOf(sseResponse(content("Es un píxel transparente."), stop(), DONE)),
      expected = listOf(ExpectedTerminal(finishReason = "STOP")),
    )
  }

  private fun request(messages: List<Message>, tools: List<ToolSpec> = emptyList()) =
    ModelRequest(
      instructions = INSTRUCTIONS,
      messages = messages,
      tools = tools,
      limits = GenerationLimits(),
    )

  /** One SSE frame per payload, with the frame boundaries recorded as the chunk boundaries. */
  private fun sseResponse(vararg payloads: String): RecordedResponse {
    val frames = payloads.map { "data: $it\n\n".toByteArray() }
    val boundaries = frames.runningFold(0) { acc, frame -> acc + frame.size }.drop(1)
    val body = frames.reduce { a, b -> a + b }
    return RecordedResponse(
      status = 200,
      headers = mapOf("Content-Type" to "text/event-stream", "Cache-Control" to "no-cache"),
      bodyBase64 = Base64.getEncoder().encodeToString(body),
      chunkBoundaries = boundaries,
    )
  }

  private fun encode(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())

  private fun content(text: String) = """{"choices":[{"index":0,"delta":{"content":"$text"}}]}"""

  private fun finish(reason: String) =
    """{"choices":[{"index":0,"delta":{},"finish_reason":"$reason"}]}"""

  private fun stop() = finish("stop")

  private fun usage() = """{"choices":[],"usage":{"prompt_tokens":42,"completion_tokens":11}}"""

  private fun toolCallStart(id: String, name: String, arguments: String) =
    """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"$id","function":{"name":"$name","arguments":"$arguments"}}]}}]}"""

  private fun toolCallArguments(arguments: String) =
    """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"$arguments"}}]}}]}"""

  private const val INSTRUCTIONS = "You help plan dinner. Be brief."
  const val LIVE_INSTRUCTIONS = "You are a terse assistant. Answer in as few words as possible."
  private const val DONE = "[DONE]"
  private const val RATE_LIMIT_BODY =
    """{"error":{"message":"Rate limit reached. Try again in 20s.","type":"rate_limit_error"}}"""
}
