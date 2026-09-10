package es.wiyarmir.pizco.model.http.replay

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
import io.ktor.utils.io.ByteReadChannel
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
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

  private fun recorder(
    maskBodyFields: Set<String> = emptySet(),
    handler:
      suspend io.ktor.client.engine.mock.MockRequestHandleScope.(
        io.ktor.client.request.HttpRequestData
      ) -> io.ktor.client.request.HttpResponseData,
  ) =
    FixtureRecorder(
      delegate = MockEngine { handler(it) },
      redactHeaders = setOf("x-secret"),
      maskBodyFields = maskBodyFields,
    )

  private companion object {
    const val SSE = "data: {\"choices\":[]}\n\ndata: [DONE]\n\n"
    val RESPONSE_HEADERS =
      headersOf(
        HttpHeaders.ContentType to listOf("text/event-stream"),
        HttpHeaders.SetCookie to listOf("session=abc; Path=/"),
        "X-Request-Id" to listOf("req-1"),
      )
  }
}
