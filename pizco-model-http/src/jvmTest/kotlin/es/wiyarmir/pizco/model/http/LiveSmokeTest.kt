package es.wiyarmir.pizco.model.http

import es.wiyarmir.pizco.ImageReader
import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.ImageSource
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.http.replay.Fixture
import es.wiyarmir.pizco.model.http.replay.FixtureJson
import es.wiyarmir.pizco.model.http.replay.FixtureRecorder
import es.wiyarmir.pizco.model.http.replay.FixtureScripts
import es.wiyarmir.pizco.model.http.replay.maskImageData
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolRegistry
import es.wiyarmir.pizco.tool.ToolSpec
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import java.nio.file.Files
import java.nio.file.Paths
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue

/**
 * The one test in the suite that talks to a real model, and therefore the one test that must never
 * pass by accident: without `PIZCO_HTTP_BASE_URL` and `PIZCO_HTTP_MODEL` it makes a JUnit
 * assumption fail, which is reported as skipped rather than green.
 *
 * The module's JVM tests run on JUnit 4 (`kotlin-test-junit`), so the assumption comes from
 * [org.junit.Assume], not `org.junit.jupiter.api.Assumptions`.
 *
 * Set `PIZCO_HTTP_RECORD_DIR` to also drop a sanitised fixture of the run into that directory;
 * committing one is a manual, reviewed step, never something a test run does for you.
 */
class LiveSmokeTest {

  @Test
  fun textAndToolRoundTripAgainstALiveServer() {
    val baseUrl = System.getenv("PIZCO_HTTP_BASE_URL")
    val model = System.getenv("PIZCO_HTTP_MODEL")
    assumeTrue(
      "PIZCO_HTTP_BASE_URL/PIZCO_HTTP_MODEL not set — live smoke skipped",
      !baseUrl.isNullOrBlank() && !model.isNullOrBlank(),
    )

    val recordDir = System.getenv("PIZCO_HTTP_RECORD_DIR")?.takeIf { it.isNotBlank() }
    val config =
      OpenAiChatConfig(
        baseUrl = baseUrl,
        model = model,
        apiKey = System.getenv("PIZCO_HTTP_API_KEY")?.takeIf { it.isNotBlank() },
        requestTimeout = 120.seconds,
      )
    // Kept together so the write below cannot outlive the decision to record at all.
    val recording = recordDir?.let { it to FixtureRecorder(CIO.create(), config) }
    val client = recording?.let { (_, engine) -> HttpClient(engine) } ?: HttpClient(CIO)

    try {
      runBlocking(Dispatchers.IO) {
        val adapter = OpenAiChatAdapter(client, config)

        // 1 + 3. A text round trip, streamed: at least one delta reaches the collector before the
        // terminal event.
        val pong =
          adapter
            .generate(
              request(
                listOf(Message.User("Reply with exactly the word PONG.")),
                tools = emptyList(),
              )
            )
            .toList()
        assertTrue(
          pong.dropLast(1).any { it is ModelEvent.TextDelta },
          "a streaming server sends at least one delta before completing: $pong",
        )
        val pongResponse = assertIs<ModelEvent.Complete>(pong.last(), "unexpected: $pong").response
        assertEquals(FinishReason.STOP, pongResponse.finishReason)
        assertContains(pongResponse.text.uppercase(), "PONG")

        // 2. A tool round trip: the model asks for `add`, we answer 5, it says 5 back.
        val ask = listOf(Message.User("Use the add tool to add 2 and 3, then tell me the result."))
        val first = adapter.generate(request(ask, tools = listOf(ADD))).toList()
        val firstResponse =
          assertIs<ModelEvent.Complete>(first.last(), "unexpected: $first").response
        assertEquals(FinishReason.TOOL_CALLS, firstResponse.finishReason)
        val call = firstResponse.actions.single()
        assertEquals("add", call.toolName)
        assertEquals(
          setOf(2, 3),
          setOf(
            call.arguments.getValue("a").jsonPrimitive.int,
            call.arguments.getValue("b").jsonPrimitive.int,
          ),
          "argument order is the model's business; the pair is not",
        )

        val second =
          adapter
            .generate(
              request(
                ask +
                  Message.Assistant(firstResponse.text, firstResponse.actions) +
                  Message.ToolResult(call.id, "add", ToolOutcome.Success(JsonPrimitive(5))),
                tools = listOf(ADD),
              )
            )
            .toList()
        val secondResponse =
          assertIs<ModelEvent.Complete>(second.last(), "unexpected: $second").response
        assertEquals(FinishReason.STOP, secondResponse.finishReason)
        assertContains(secondResponse.text, "5")
      }
    } finally {
      // Closing the client first is load-bearing, not tidiness: a turn that stopped at `[DONE]`
      // leaves its tee attached to a body the server has not closed, and closing the client is what
      // ends it. Awaiting the captures before this line would hang on exactly the turn worth
      // having.
      client.close()
      // In the `finally`: a live run that fails is exactly the run whose fixture is worth having.
      // A write failure must not replace the assertion failure that brought us here.
      runCatching { writeRecording(recording, config) }
        .onFailure { System.err.println("could not write the live recording: $it") }
    }
  }

  /**
   * The image smoke: the one turn of [FixtureScripts.ollamaImageRoundTrip], sent through a
   * [Session] whose [ImageSource] serves [FixtureScripts.SMOKE_PNG] from memory, so core's
   * image-source path (send-time validation, the read before the request) is what puts the bytes on
   * the wire. Gated on `PIZCO_HTTP_IMAGE_INPUT=1` as well: a server without vision must not turn a
   * plain live run red.
   *
   * Transport only (R-444): the run ends without failing, one interaction went out and came back
   * 200 with one `image_url` part, and that request, masked, is the encoder's masked body for the
   * script's request, which is what lets the recording replay. Nothing is asserted about the
   * answer.
   */
  @Test
  fun imageRoundTripAgainstALiveServer() {
    val baseUrl = System.getenv("PIZCO_HTTP_BASE_URL")
    val model = System.getenv("PIZCO_HTTP_MODEL")
    assumeTrue(
      "PIZCO_HTTP_BASE_URL/PIZCO_HTTP_MODEL/PIZCO_HTTP_IMAGE_INPUT=1 not set — image smoke skipped",
      !baseUrl.isNullOrBlank() &&
        !model.isNullOrBlank() &&
        System.getenv("PIZCO_HTTP_IMAGE_INPUT") == "1",
    )

    val script = FixtureScripts.ollamaImageRoundTrip()
    val request = script.requests.single()
    val config =
      script.config.copy(
        baseUrl = baseUrl,
        model = model,
        apiKey = System.getenv("PIZCO_HTTP_API_KEY")?.takeIf { it.isNotBlank() },
        requestTimeout = 300.seconds,
      )
    val recordDir = System.getenv("PIZCO_HTTP_RECORD_DIR")?.takeIf { it.isNotBlank() }
    val recorder = FixtureRecorder(CIO.create(), config)
    val client = HttpClient(recorder)

    try {
      runBlocking(Dispatchers.IO) {
        val session =
          Session(
            SessionId("live-image-smoke"),
            SessionConfig(
              adapter = OpenAiChatAdapter(client, config),
              tools = ToolRegistry.build {},
              instructions = request.instructions,
              budgets = Budgets(wallDeadline = 300.seconds),
              imageSource = MemoryImageSource(request.images),
            ),
          )
        val user = assertIs<Message.User>(request.messages.single())

        val result = session.send(user.content)

        assertTrue(
          result is RunResult.Completed || result is RunResult.AwaitingInput,
          "the image turn must not fail: $result",
        )
        val interaction = recorder.interactions.single()
        assertEquals(200, interaction.response.status)
        val parts =
          interaction.request.body.getValue("messages").jsonArray.flatMap {
            (it.jsonObject["content"] as? JsonArray).orEmpty()
          }
        assertEquals(1, parts.count { it.jsonObject["type"] == JsonPrimitive("image_url") })
        assertEquals(maskImageData(RequestEncoder.body(request, config)), interaction.request.body)
      }
    } finally {
      // As in the text smoke: close the client before awaiting the captures, and never let a write
      // failure replace the assertion failure.
      client.close()
      runCatching { writeRecording(recordDir?.let { it to recorder }, config) }
        .onFailure { System.err.println("could not write the live recording: $it") }
    }
  }

  /** Serves each image's bytes from memory, in reads of at most the size core asks for. */
  private class MemoryImageSource(private val images: Map<ImageRef, ByteArray>) : ImageSource {
    override suspend fun open(id: String): ImageReader? {
      val bytes = images.entries.firstOrNull { it.key.id == id }?.value ?: return null
      var position = 0
      return object : ImageReader {
        override suspend fun read(buffer: ByteArray, offset: Int, maxBytes: Int): Int {
          if (position == bytes.size) return -1
          val count = minOf(maxBytes, bytes.size - position)
          bytes.copyInto(buffer, offset, position, position + count)
          position += count
          return count
        }

        override suspend fun close() = Unit
      }
    }
  }

  private fun writeRecording(
    recording: Pair<String, FixtureRecorder>?,
    config: OpenAiChatConfig,
  ) {
    recording?.let { (dirName, recorder) ->
      // A turn that ended at `[DONE]` leaves its tee still attached to an open body; the capture
      // lands when the tee stops, which is after the call returned.
      runBlocking { recorder.awaitCaptures() }
      val dir = Paths.get(dirName).also(Files::createDirectories)
      val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now())
      val file = dir.resolve("live-$stamp.json")
      Files.writeString(
        file,
        FixtureJson.encodeToString(
          Fixture.serializer(),
          recorder.toFixture(name = "live-$stamp", serverKind = "other", model = config.model),
        ),
      )
      println("recorded $file")
    }
  }

  private fun request(messages: List<Message>, tools: List<ToolSpec>) =
    ModelRequest(
      instructions = "You are a terse assistant. Answer in as few words as possible.",
      messages = messages,
      tools = tools,
      limits = GenerationLimits(),
    )

  private companion object {
    val ADD =
      ToolSpec(
        name = "add",
        version = 1,
        description = "Add two integers and return their sum.",
        inputSchema = Schema.Obj(properties = mapOf("a" to Schema.Int(), "b" to Schema.Int())),
      )
  }
}
