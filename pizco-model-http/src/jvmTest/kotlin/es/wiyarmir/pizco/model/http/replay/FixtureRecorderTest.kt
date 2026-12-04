package es.wiyarmir.pizco.model.http.replay

import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeFully
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class FixtureRecorderTest {

  private val requestBody = """{"model":"m-1","messages":[{"role":"user","content":"hi"}]}"""

  @Test
  fun capturesRequestAndResponseWithoutCredentials() = runTest {
    val recorder = recorder { respond(ByteReadChannel(SSE), HttpStatusCode.OK, RESPONSE_HEADERS) }
    val echoed =
      HttpClient(recorder).post("https://api.test/v1/chat/completions") {
        header("AUTHORIZATION", "Bearer sk-secret")
        header("X-Secret", "tenant-token")
        header("X-Trace", "keep-me")
        contentType(ContentType.Application.Json)
        setBody(requestBody)
      }

    assertEquals(SSE, echoed.bodyAsText(), "the caller still receives the whole body")

    val interaction = recorder.interactions.single()
    assertEquals("POST", interaction.request.method)
    assertEquals("/v1/chat/completions", interaction.request.path)
    assertEquals(
      Json.parseToJsonElement(requestBody),
      interaction.request.body,
      "the body is recorded unchanged",
    )
    assertEquals("keep-me", interaction.request.headers["X-Trace"])
    assertEquals("application/json", interaction.request.headers[HttpHeaders.ContentType])

    assertNull(
      interaction.request.headers.keys.firstOrNull { it.equals("authorization", true) },
      "a mixed-case Authorization is still a credential: ${interaction.request.headers}",
    )
    assertNull(
      interaction.request.headers.keys.firstOrNull { it.equals("x-secret", true) },
      "a custom credential header named in the redaction list is removed",
    )
    assertNull(
      interaction.response.headers.keys.firstOrNull { it.equals("set-cookie", true) },
      "Set-Cookie is a credential on the way back: ${interaction.response.headers}",
    )
    assertEquals("text/event-stream", interaction.response.headers[HttpHeaders.ContentType])
    assertEquals(200, interaction.response.status)
    assertContentEquals(
      SSE.encodeToByteArray(),
      Base64.getDecoder().decode(interaction.response.bodyBase64),
    )
  }

  @Test
  fun recordsChunkBoundariesAsObserved() = runTest {
    // A body several reads long: how a live server happens to flush is a race, but a body larger
    // than the recorder's read buffer forces more than one read whatever the timing does.
    val long = "data: " + "x".repeat(20_000) + "\n\n"
    val recorder = recorder { respond(ByteReadChannel(long), HttpStatusCode.OK, RESPONSE_HEADERS) }
    HttpClient(recorder).post("https://api.test/v1/chat/completions") {
      contentType(ContentType.Application.Json)
      setBody(requestBody)
    }

    val boundaries = recorder.interactions.single().response.chunkBoundaries
    assertTrue(boundaries.size > 1, "a multi-read body records every read: $boundaries")
    assertEquals(boundaries.sorted().distinct(), boundaries, "boundaries are cumulative offsets")
    assertEquals(long.length, boundaries.last(), "the last boundary is the end of the body")
  }

  @Test
  fun maskedBodyFieldsAreReplaced() = runTest {
    val recorder =
      recorder(maskBodyFields = setOf("model")) {
        respond(ByteReadChannel(SSE), HttpStatusCode.OK, RESPONSE_HEADERS)
      }
    HttpClient(recorder).post("https://api.test/v1/chat/completions") {
      contentType(ContentType.Application.Json)
      setBody(requestBody)
    }

    val recorded = recorder.interactions.single().request.body
    assertEquals("<redacted>", recorded.getValue("model").jsonPrimitive.content)
    assertTrue("messages" in recorded, "only the named fields are masked")
  }

  @Test
  fun fixtureRoundTripsThroughJson() = runTest {
    val recorder = recorder { respond(ByteReadChannel(SSE), HttpStatusCode.OK, RESPONSE_HEADERS) }
    HttpClient(recorder).post("https://api.test/v1/chat/completions") {
      contentType(ContentType.Application.Json)
      setBody(requestBody)
    }

    val fixture = recorder.toFixture("round-trip", serverKind = "other", model = "m-1")
    assertTrue(
      Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z""").matches(fixture.recordedAt),
      "recordedAt is a well-formed second-precision instant: ${fixture.recordedAt}",
    )
    val text = FixtureJson.encodeToString(Fixture.serializer(), fixture)
    assertEquals(fixture, FixtureJson.decodeFromString(Fixture.serializer(), text))
    assertTrue("\"synthetic\": false" in text, "defaults are written out: $text")
  }

  @Test
  fun configConstructorRedactsExtraHeadersAutomatically() = runTest {
    // The caller names no header at all: the config's own extraHeaders keys are redacted because
    // the recorder was built from the config.
    val config =
      OpenAiChatConfig(
        baseUrl = "https://api.test/v1",
        model = "m-1",
        extraHeaders = mapOf("X-Secret" to "tenant-token"),
      )
    val recorder =
      FixtureRecorder(
        delegate =
          MockEngine { respond(ByteReadChannel(SSE), HttpStatusCode.OK, RESPONSE_HEADERS) },
        config = config,
      )
    HttpClient(recorder).post("https://api.test/v1/chat/completions") {
      header("X-Secret", "tenant-token")
      header("X-Trace", "keep-me")
      contentType(ContentType.Application.Json)
      setBody(requestBody)
    }

    val headers = recorder.interactions.single().request.headers
    assertNull(
      headers.keys.firstOrNull { it.equals("x-secret", true) },
      "a header the config sends is a credential the caller never has to name: $headers",
    )
    assertEquals("keep-me", headers["X-Trace"])
  }

  @Test
  fun imagePayloadsAreMaskedToDigestAndSize() = runTest {
    val bytes = ByteArray(300) { (it * 37 + 11).toByte() }
    val ref = ImageRef("img-1", "image/png", bytes.size.toLong(), FixtureScripts.sha256Hex(bytes))
    val recorder = recorder { respond(ByteReadChannel(SSE), HttpStatusCode.OK, RESPONSE_HEADERS) }
    val request =
      chatRequest()
        .copy(
          messages = listOf(Message.User(listOf(UserPart.Text("look"), UserPart.Image(ref)))),
          images = mapOf(ref to bytes),
        )
    adapter(recorder).generate(request).toList()
    recorder.awaitCaptures()

    val content =
      recorder.interactions
        .single()
        .request
        .body
        .getValue("messages")
        .jsonArray[1]
        .jsonObject
        .getValue("content")
        .jsonArray
    assertEquals(
      "data:image/png;sha256=${FixtureScripts.sha256Hex(bytes)};bytes=300",
      content[1].jsonObject.getValue("image_url").jsonObject.getValue("url").jsonPrimitive.content,
    )
    val text =
      FixtureJson.encodeToString(
        Fixture.serializer(),
        recorder.toFixture("image", serverKind = "other", model = "m-1"),
      )
    val payload = Base64.getEncoder().encodeToString(bytes)
    val leaked = payload.windowed(17).firstOrNull { it in text }
    assertNull(leaked, "the fixture holds a piece of the image payload: $leaked")
  }

  // ---- the tee: bytes reach the consumer as they arrive, not at EOF -----------------------------

  @Test
  fun earlyDeltasAreForwardedBeforeEof() = runBlocking {
    // The recorder must forward each chunk as it reads it. If it buffered to EOF, no delta could
    // reach the adapter until the body closed — and it never closes inside this test.
    val body = ByteChannel(autoFlush = true)
    val recorder = recorder { respond(body, HttpStatusCode.OK, RESPONSE_HEADERS) }
    val events = Channel<ModelEvent>(Channel.UNLIMITED)
    val collector =
      launch(Dispatchers.Default) {
        adapter(recorder).generate(chatRequest()).collect(events::send)
      }

    body.writeFully(CONTENT_CHUNK.toByteArray())
    body.flush()
    assertEquals(
      ModelEvent.TextDelta("Hel"),
      withTimeout(10.seconds) { events.receive() },
      "the first delta arrives before the second chunk is even written",
    )

    body.writeFully((FINISH_CHUNK + DONE_CHUNK).toByteArray())
    body.flushAndClose()
    assertIs<ModelEvent.Complete>(withTimeout(10.seconds) { events.receive() })
    collector.join()
  }

  @Test
  fun doneWithoutEofCompletes() = runBlocking {
    // A provider that sends a valid finish chunk and `[DONE]` and then keeps the connection open.
    // The adapter stops at its terminal event; the recorder must not be waiting for an EOF that
    // never comes. The capture that results is partial by definition and says so.
    val body = ByteChannel(autoFlush = true)
    val recorder = recorder { respond(body, HttpStatusCode.OK, RESPONSE_HEADERS) }
    val whole = CONTENT_CHUNK + FINISH_CHUNK + DONE_CHUNK
    launch(Dispatchers.Default) {
      body.writeFully(whole.toByteArray())
      body.flush()
    }

    val events = withTimeout(10.seconds) { adapter(recorder).generate(chatRequest()).toList() }
    assertIs<ModelEvent.Complete>(events.last(), "unexpected: $events")

    recorder.awaitCaptures()
    val recorded = recorder.interactions.single().response
    assertFalse(
      recorded.complete,
      "the consumer stopped while the body was still open, so the capture is partial",
    )
    assertFalse(recorded.truncatedCapture, "nothing hit the capture bound")
    assertContentEquals(
      whole.toByteArray(),
      Base64.getDecoder().decode(recorded.bodyBase64),
      "everything the consumer read is in the capture",
    )
  }

  @Test
  fun captureBoundMarksTruncation() = runTest {
    val long = "data: " + "x".repeat(20_000) + "\n\n"
    val recorder =
      recorder(maxCaptureBytes = 1_024) {
        respond(ByteReadChannel(long), HttpStatusCode.OK, RESPONSE_HEADERS)
      }
    val echoed =
      HttpClient(recorder).post("https://api.test/v1/chat/completions") {
        contentType(ContentType.Application.Json)
        setBody(requestBody)
      }

    assertEquals(long, echoed.bodyAsText(), "forwarding continues past the capture bound")

    recorder.awaitCaptures()
    val recorded = recorder.interactions.single().response
    assertTrue(recorded.truncatedCapture, "the bound was hit and the recording says so")
    assertTrue(recorded.complete, "the body was read to its end even though the capture was not")
    assertEquals(1_024, Base64.getDecoder().decode(recorded.bodyBase64).size)
    assertEquals(
      1_024,
      recorded.chunkBoundaries.last(),
      "boundaries stop where the capture does: $recorded",
    )
  }

  @Test
  fun interactionsAreInRequestOrderEvenWhenCapturesFinishOutOfOrder() = runBlocking {
    // Turn 1's body is held open while turn 2 runs end to end, so turn 2's capture finishes first.
    // A fixture is replayed positionally, so the recording must still read 1 then 2.
    val held = ByteChannel(autoFlush = true)
    val firstStarted = CompletableDeferred<Unit>()
    val recorder = recorder { request ->
      if (request.headers["X-Turn"] == "1") {
        firstStarted.complete(Unit)
        respond(held, HttpStatusCode.OK, RESPONSE_HEADERS)
      } else {
        respond(ByteReadChannel(SSE), HttpStatusCode.OK, RESPONSE_HEADERS)
      }
    }
    val client = HttpClient(recorder)

    val first = async(Dispatchers.Default) { client.turn("1").bodyAsText() }
    withTimeout(10.seconds) { firstStarted.await() }
    assertEquals(SSE, withTimeout(10.seconds) { client.turn("2") }.bodyAsText())

    held.writeFully(SSE.toByteArray())
    held.flushAndClose()
    withTimeout(10.seconds) { first.await() }
    recorder.awaitCaptures()

    assertEquals(
      listOf("1", "2"),
      recorder.toFixture("order", serverKind = "other", model = "m-1").interactions.map {
        it.request.headers["X-Turn"]
      },
      "interactions are in request order, not in the order their captures finished",
    )
  }

  private suspend fun HttpClient.turn(number: String) =
    post("https://api.test/v1/chat/completions") {
      header("X-Turn", number)
      contentType(ContentType.Application.Json)
      setBody(requestBody)
    }

  private fun adapter(recorder: FixtureRecorder) =
    OpenAiChatAdapter(
      HttpClient(recorder),
      OpenAiChatConfig(baseUrl = "https://api.test/v1", model = "m-1"),
    )

  private fun chatRequest() =
    ModelRequest(
      instructions = "be brief",
      messages = listOf(Message.User("hi")),
      tools = emptyList(),
      limits = GenerationLimits(),
    )

  private fun recorder(
    maskBodyFields: Set<String> = emptySet(),
    maxCaptureBytes: Int = DEFAULT_MAX_CAPTURE_BYTES,
    handler:
      suspend io.ktor.client.engine.mock.MockRequestHandleScope.(
        io.ktor.client.request.HttpRequestData
      ) -> io.ktor.client.request.HttpResponseData,
  ) =
    FixtureRecorder(
      delegate = MockEngine { handler(it) },
      redactHeaders = setOf("x-secret"),
      maskBodyFields = maskBodyFields,
      maxCaptureBytes = maxCaptureBytes,
    )

  private companion object {
    const val DEFAULT_MAX_CAPTURE_BYTES = 4 * 1024 * 1024
    const val CONTENT_CHUNK =
      "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hel\"}}]}\n\n"
    const val FINISH_CHUNK =
      "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
    const val DONE_CHUNK = "data: [DONE]\n\n"
    const val SSE = "data: {\"choices\":[]}\n\ndata: [DONE]\n\n"
    val RESPONSE_HEADERS =
      headersOf(
        HttpHeaders.ContentType to listOf("text/event-stream"),
        HttpHeaders.SetCookie to listOf("session=abc; Path=/"),
        "X-Request-Id" to listOf("req-1"),
      )
  }
}
