package es.wiyarmir.pizco.model.http

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.http.replay.Fixture
import es.wiyarmir.pizco.model.http.replay.FixtureJson
import es.wiyarmir.pizco.model.http.replay.FixtureRecorder
import es.wiyarmir.pizco.schema.Schema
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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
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
