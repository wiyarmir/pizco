package es.wiyarmir.pizco.model.http

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.content.TextContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeFully
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

class OpenAiChatAdapterTest {

  private val config = OpenAiChatConfig(baseUrl = "https://api.test/v1/", model = "m-1")

  // ---- happy paths -----------------------------------------------------------------------------

  @Test
  fun textRoundTrip() = runTest {
    val events =
      collect(
        sse(
          contentChunk("Hel"),
          contentChunk("lo"),
          finishChunk("stop"),
          usageChunk(),
          DONE,
        )
      )
    assertEquals(
      listOf(ModelEvent.TextDelta("Hel"), ModelEvent.TextDelta("lo")),
      events.dropLast(1),
    )
    val response = assertIs<ModelEvent.Complete>(events.last()).response
    assertEquals(FinishReason.STOP, response.finishReason)
    assertEquals("Hello", response.text)
    assertEquals(7, response.usage?.inputTokens)
  }

  @Test
  fun toolCallRoundTrip() = runTest {
    val events =
      collect(
        sse(
          """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"search","arguments":"{\"query\":"}}]}}]}""",
          """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"tapas\"}"}}]}}]}""",
          finishChunk("tool_calls"),
          DONE,
        )
      )
    val response = assertIs<ModelEvent.Complete>(events.single()).response
    assertEquals(FinishReason.TOOL_CALLS, response.finishReason)
    val action = response.actions.single()
    assertEquals("call_1", action.id.value)
    assertEquals("search", action.toolName)
    assertEquals("""{"query":"tapas"}""", action.arguments.toString())
  }

  @Test
  fun askUserRoundTrip() = runTest {
    val events =
      collect(
        sse(
          """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_9","function":{"name":"ask_user","arguments":"{\"question\":\"Which night?\"}"}}]}}]}""",
          finishChunk("tool_calls"),
          DONE,
        )
      )
    val response = assertIs<ModelEvent.Complete>(events.single()).response
    assertEquals(FinishReason.ASK_USER, response.finishReason)
    assertEquals("Which night?", response.text)
    assertEquals(emptyList(), response.actions)
  }

  @Test
  fun stopsReadingAfterTerminalEvent() = runTest {
    // A server that keeps talking past [DONE]: nothing after the terminal event reaches the flow.
    val events =
      collect(sse(contentChunk("hi"), finishChunk("stop"), DONE, contentChunk("more"), DONE))
    assertEquals(2, events.size)
    assertIs<ModelEvent.Complete>(events.last())
  }

  // ---- request shape ---------------------------------------------------------------------------

  @Test
  fun headersCarryCredentialsBodyDoesNot() = runTest {
    val requests = mutableListOf<HttpRequestData>()
    val secret = config.copy(apiKey = "sk-test-key", extraHeaders = mapOf("X-Tenant" to "acme"))
    val client = client(requests) { respondSse(sse(finishChunk("stop"), DONE)) }
    OpenAiChatAdapter(client, secret).generate(request()).toList()

    val sent = requests.single()
    assertEquals("https://api.test/v1/chat/completions", sent.url.toString())
    assertEquals("Bearer sk-test-key", sent.headers[HttpHeaders.Authorization])
    assertEquals("acme", sent.headers["X-Tenant"])
    assertEquals("text/event-stream", sent.headers[HttpHeaders.Accept])
    val body = assertIs<TextContent>(sent.body)
    assertEquals("application/json", body.contentType.toString().substringBefore(";"))
    assertFalse("sk-test-key" in body.text, "the credential must never reach the body")
    assertContains(body.text, "\"stream\":true")
  }

  @Test
  fun extraHeadersOverrideRatherThanDuplicate() = runTest {
    val requests = mutableListOf<HttpRequestData>()
    val shaped =
      config.copy(
        apiKey = "sk-generated",
        extraHeaders = mapOf(HttpHeaders.Authorization to "Bearer sk-caller"),
      )
    val client = client(requests) { respondSse(sse(finishChunk("stop"), DONE)) }
    OpenAiChatAdapter(client, shaped).generate(request()).toList()

    assertEquals(
      listOf("Bearer sk-caller"),
      requests.single().headers.getAll(HttpHeaders.Authorization),
      "an extra header replaces the adapter's own, it is never sent twice",
    )
  }

  @Test
  fun reservedToolNameFailsBeforeNetwork() = runTest {
    val requests = mutableListOf<HttpRequestData>()
    val client = client(requests) { respondSse(sse(finishChunk("stop"), DONE)) }
    val reserved = ToolSpec("ask_user", 1, "shadowing tool", Schema.Obj(properties = emptyMap()))
    val events =
      OpenAiChatAdapter(client, config).generate(request(tools = listOf(reserved))).toList()

    val failure = assertIs<ModelEvent.Failed>(events.single()).failure
    assertEquals("reserved_tool_name", failure.code)
    assertFalse(failure.retryable)
    assertEquals(emptyList(), requests, "no request may be issued for a reserved tool name")
  }

  @Test
  fun neverClosesInjectedClient() = runTest {
    val requests = mutableListOf<HttpRequestData>()
    val client = client(requests) { respondSse(sse(contentChunk("hi"), finishChunk("stop"), DONE)) }
    val adapter = OpenAiChatAdapter(client, config)

    assertIs<ModelEvent.Complete>(adapter.generate(request()).toList().last())
    assertIs<ModelEvent.Complete>(adapter.generate(request()).toList().last())

    assertEquals(2, requests.size)
    assertTrue(client.coroutineContext.job.isActive, "the injected client must stay usable")
  }

  @Test
  fun identityNamesModelAndEndpoint() {
    assertEquals(
      "openai-chat:m-1@https://api.test/v1/",
      OpenAiChatAdapter(HttpClient(MockEngine { respond("") }), config).identity.id,
    )
  }

  // ---- response metadata -----------------------------------------------------------------------

  @Test
  fun metadataSinkReceivesFingerprintOnce() = runTest {
    val received = mutableListOf<ResponseMetadata>()
    val client = client {
      respondSse(
        sse(
          """{"system_fingerprint":"fp_test","model":"m","choices":[{"index":0,"delta":{"content":"Hi"}}]}""",
          """{"system_fingerprint":"fp_test","model":"m","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
          DONE,
        )
      )
    }
    OpenAiChatAdapter(client, config, ResponseMetadataSink { received += it })
      .generate(request())
      .toList()

    assertEquals(listOf(ResponseMetadata("fp_test", "m")), received)
  }

  @Test
  fun metadataSinkAbsentFingerprintIsNull() = runTest {
    // The response still completes: the sink fires once, on Complete, with nulls.
    val received = mutableListOf<ResponseMetadata>()
    val client = client { respondSse(sse(contentChunk("hi"), finishChunk("stop"), DONE)) }
    OpenAiChatAdapter(client, config, ResponseMetadataSink { received += it })
      .generate(request())
      .toList()

    assertEquals(listOf(ResponseMetadata(null, null)), received)
  }

  @Test
  fun metadataSinkNotCalledOnHttpError() = runTest {
    val received = mutableListOf<ResponseMetadata>()
    val client = client {
      respond(
        """{"error":{"message":"slow down"}}""",
        HttpStatusCode.TooManyRequests,
        headersOf(HttpHeaders.ContentType, "application/json"),
      )
    }
    OpenAiChatAdapter(client, config, ResponseMetadataSink { received += it })
      .generate(request())
      .toList()

    assertEquals(emptyList(), received)
  }

  @Test
  fun metadataSinkNotCalledOnStreamFailure() = runTest {
    val received = mutableListOf<ResponseMetadata>()
    val malformed = client { respondSse(sse("{not json")) }
    OpenAiChatAdapter(malformed, config, ResponseMetadataSink { received += it })
      .generate(request())
      .toList()
    assertEquals(emptyList(), received, "a malformed stream never reaches Complete")

    val truncated = client { respondSse(sse(contentChunk("half"))) }
    OpenAiChatAdapter(truncated, config, ResponseMetadataSink { received += it })
      .generate(request())
      .toList()
    assertEquals(emptyList(), received, "a truncated stream never reaches Complete")
  }

  @Test
  fun fingerprintOnLaterChunkStillReportedOnce() = runTest {
    val received = mutableListOf<ResponseMetadata>()
    val client = client {
      respondSse(
        sse(
          contentChunk("Hel"),
          contentChunk("lo"),
          """{"system_fingerprint":"fp_late","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
          DONE,
        )
      )
    }
    OpenAiChatAdapter(client, config, ResponseMetadataSink { received += it })
      .generate(request())
      .toList()

    assertEquals(listOf(ResponseMetadata("fp_late", null)), received)
  }

  @Test
  fun doneAfterFingerprintDoesNotDoubleFire() = runTest {
    val received = mutableListOf<ResponseMetadata>()
    val client = client {
      respondSse(
        sse(
          """{"system_fingerprint":"fp_test","choices":[{"index":0,"delta":{"content":"hi"}}]}""",
          finishChunk("stop"),
          DONE,
        )
      )
    }
    OpenAiChatAdapter(client, config, ResponseMetadataSink { received += it })
      .generate(request())
      .toList()

    assertEquals(listOf(ResponseMetadata("fp_test", null)), received)
  }

  // ---- failure rows ----------------------------------------------------------------------------

  @Test
  fun http429IsRetryableWithErrorMessage() = runTest {
    val failure = failure(HttpStatusCode.TooManyRequests, """{"error":{"message":"slow down"}}""")
    assertEquals("http_429", failure.code)
    assertEquals("slow down", failure.message)
    assertTrue(failure.retryable)
  }

  @Test
  fun http500Retryable() = runTest {
    val failure = failure(HttpStatusCode.InternalServerError, "upstream exploded")
    assertEquals("http_500", failure.code)
    assertTrue(failure.retryable)
  }

  @Test
  fun http400NotRetryable() = runTest {
    val failure = failure(HttpStatusCode.BadRequest, """{"error":{"message":"bad model"}}""")
    assertEquals("http_400", failure.code)
    assertEquals("bad model", failure.message)
    assertFalse(failure.retryable)
  }

  @Test
  fun injectedExpectSuccessClientStillYieldsAdapterStatusFailures() = runTest {
    // A caller-owned client configured with `expectSuccess = true` makes Ktor throw
    // ClientRequestException/ServerResponseException before `execute`'s block runs. The adapter
    // must still own status handling: it disables the check on its own request only, and never
    // reconfigures the shared client.
    val badRequest =
      strictFailure(HttpStatusCode.BadRequest, """{"error":{"message":"bad model"}}""")
    assertEquals("http_400", badRequest.code)
    assertEquals("bad model", badRequest.message)
    assertFalse(badRequest.retryable, "a 400 is not retryable, even behind expectSuccess")

    val throttled =
      strictFailure(HttpStatusCode.TooManyRequests, """{"error":{"message":"slow down"}}""")
    assertEquals("http_429", throttled.code)
    assertEquals("slow down", throttled.message)
    assertTrue(throttled.retryable)
  }

  @Test
  fun oversizedErrorBodyIsTruncatedNotBuffered() = runTest {
    // An error body far larger than the bound: only the first maxEventBytes bytes are read, so the
    // giant `error.message` never reaches the failure. The truncated prefix no longer parses as
    // JSON, so the status line is the message.
    val giant = """{"error":{"message":"${"x".repeat(100_000)}"}}"""
    val bound = 64
    val failure =
      assertIs<ModelEvent.Failed>(
          OpenAiChatAdapter(
              client {
                respond(
                  giant,
                  HttpStatusCode.InternalServerError,
                  headersOf(HttpHeaders.ContentType, "application/json"),
                )
              },
              config.copy(maxEventBytes = bound),
            )
            .generate(request())
            .toList()
            .single()
        )
        .failure

    assertEquals("http_500", failure.code)
    assertTrue(failure.message.isNotEmpty(), "a message or the status fallback is always present")
    assertTrue(
      failure.message.length <= bound,
      "the message cannot exceed the bytes the adapter is allowed to read: ${failure.message.length}",
    )
  }

  @Test
  fun prematureEofIsTruncated() = runTest {
    val events = collect(sse(contentChunk("half")))
    val failure = assertIs<ModelEvent.Failed>(events.last()).failure
    assertEquals(
      "stream_truncated",
      failure.code,
      "DIAG: $failure / ${failure.cause?.stackTraceToString()}",
    )
    assertTrue(failure.retryable)
  }

  @Test
  fun cutInsideAnSseEventIsTruncatedRetryable() = runTest {
    // The body stops halfway through a chunk. The half is not an event and is never handed to the
    // decoder, so this is a truncated stream — worth retrying — not a malformed one.
    val events = collect(sse(contentChunk("Hel")) + """data: {"choices":[{"index":0,"del""")
    val failure = assertIs<ModelEvent.Failed>(events.last()).failure
    assertEquals("stream_truncated", failure.code, "DIAG: $failure")
    assertTrue(failure.retryable)
  }

  @Test
  fun cutAfterFinishInsideTrailingEventStillCompletes() = runTest {
    // The answer was already whole when the connection died: the debris after it changes nothing.
    val events =
      collect(
        sse(contentChunk("Hello"), finishChunk("stop")) + """data: {"choices":[{"index":0,"del"""
      )
    val response = assertIs<ModelEvent.Complete>(events.last()).response
    assertEquals(FinishReason.STOP, response.finishReason)
    assertEquals("Hello", response.text)
  }

  @Test
  fun malformedSseIsMalformed() = runTest {
    val events = collect(sse("{not json"))
    val failure = assertIs<ModelEvent.Failed>(events.single()).failure
    assertEquals("stream_malformed", failure.code)
    assertFalse(failure.retryable)
  }

  @Test
  fun oversizedEventIsStreamTooLarge() = runTest {
    val client = client { respondSse(sse(contentChunk("x".repeat(200)))) }
    val events =
      OpenAiChatAdapter(client, config.copy(maxEventBytes = 64)).generate(request()).toList()
    val failure = assertIs<ModelEvent.Failed>(events.single()).failure
    assertEquals("stream_too_large", failure.code)
    assertFalse(failure.retryable)
  }

  @Test
  fun transportFailureIsRetryable() = runTest {
    val client = client { throw IllegalStateException("connection reset") }
    val events = OpenAiChatAdapter(client, config).generate(request()).toList()
    val failure = assertIs<ModelEvent.Failed>(events.single()).failure
    assertEquals("transport", failure.code)
    assertTrue(failure.retryable)
  }

  @Test
  fun timeoutFromDeadline() = runTest {
    // The server accepts the request and then never sends a byte.
    val client = client { respondSse(ByteChannel()) }
    val events =
      OpenAiChatAdapter(client, config)
        .generate(request(limits = GenerationLimits(deadline = 50.milliseconds)))
        .toList()
    val failure = assertIs<ModelEvent.Failed>(events.single()).failure
    assertEquals("timeout", failure.code)
    assertTrue(failure.retryable)
  }

  @Test
  fun timeoutFromRequestTimeout() = runTest {
    val client = client { respondSse(ByteChannel()) }
    val events =
      OpenAiChatAdapter(client, config.copy(requestTimeout = 30.milliseconds))
        .generate(request(limits = GenerationLimits(deadline = 10.seconds)))
        .toList()
    assertEquals("timeout", assertIs<ModelEvent.Failed>(events.single()).failure.code)
  }

  // The two tests below run on the real clock (`Dispatchers.Default`, real `delay`s): a deadline on
  // virtual time races the engine's real-threaded call context — the scheduler finds nothing
  // runnable while the request is in flight and jumps straight to the deadline, so the stream never
  // gets a chance to deliver. Real millisecond budgets with a wide margin are deterministic here.

  @Test
  fun timeoutAfterDeltasYieldsExactlyOneFailed() = runTest {
    withContext(Dispatchers.Default) {
      coroutineScope {
        // One delta straight away, then the server stalls: the deadline lands while the reader
        // waits for the next bytes.
        val stalling =
          dripping(listOf(sse(contentChunk("partial"))), gap = Duration.ZERO, close = false)
        val events =
          OpenAiChatAdapter(client { respondSse(stalling) }, config)
            .generate(request(limits = GenerationLimits(deadline = 3.seconds)))
            .toList()

        assertEquals(ModelEvent.TextDelta("partial"), events.first())
        assertEquals("timeout", assertIs<ModelEvent.Failed>(events.last()).failure.code)
        assertEquals(2, events.size, "exactly one terminal event: $events")
      }
    }
  }

  @Test
  fun terminalEventIsNeverFollowedByAnother() = runTest {
    withContext(Dispatchers.Default) {
      // The whole stream arrives at once but the collector is slower than the deadline, so the
      // deadline elapses while the terminal event is still on its way to it.
      val client = client { respondSse(sse(contentChunk("hi"), finishChunk("stop"), DONE)) }
      val events = mutableListOf<ModelEvent>()
      OpenAiChatAdapter(client, config)
        .generate(request(limits = GenerationLimits(deadline = 500.milliseconds)))
        .collect {
          events += it
          delay(1.seconds)
        }

      assertEquals(
        1,
        events.count { it is ModelEvent.Complete || it is ModelEvent.Failed },
        "a terminal event must never be followed by another: $events",
      )
      assertIs<ModelEvent.Complete>(events.last())
    }
  }

  @Test
  fun cancellationStopsStreamAndRethrows() = runTest {
    // A fixed drip gap raced the cancellation on Kotlin/Native, where the mock engine's body is
    // read on a real-threaded dispatcher decoupled from this test's virtual clock: the second
    // chunk could land before the cancellation took effect (CI flake on iosSimulatorArm64,
    // 57f3ab6). A gate the test never completes makes the second chunk's absence deterministic.
    val gate = CompletableDeferred<Unit>()
    val second = sse(contentChunk("second"), finishChunk("stop"), DONE)
    val client = client { respondSse(gated(sse(contentChunk("first")), listOf(second), gate)) }
    val events = mutableListOf<ModelEvent>()
    var thrown: Throwable? = null

    val job = launch {
      try {
        OpenAiChatAdapter(client, config).generate(request()).collect { event ->
          events += event
          if (event is ModelEvent.TextDelta) cancel("collector is done")
        }
      } catch (e: CancellationException) {
        thrown = e
        throw e
      }
    }
    job.join()

    try {
      assertTrue(job.isCancelled)
      assertTrue(
        thrown is CancellationException,
        "cancellation must propagate, never become a Failed",
      )
      assertEquals<List<ModelEvent>>(listOf(ModelEvent.TextDelta("first")), events)
      assertTrue(events.none { it is ModelEvent.Complete || it is ModelEvent.Failed })
      // The gate is provably never released by the test itself: this documents that the second
      // chunk was withheld deliberately, not raced away by a lucky cancellation.
      assertTrue(gate.isActive, "the second chunk's gate must never be released")
    } finally {
      // The mock engine's body-writing coroutine is not a structured child of `job`: cancelling
      // the collector does not reach it, so left gated it would leak past runTest. Only now, after
      // every assertion above has already observed the gate untouched, release it so the writer
      // can run to completion (writing into an already-cancelled response channel, which it treats
      // the same as any other cancellation-induced write failure) instead of leaking.
      gate.completeExceptionally(CancellationException("test finished"))
    }
  }

  // ---- helpers ---------------------------------------------------------------------------------

  private suspend fun collect(body: String): List<ModelEvent> =
    OpenAiChatAdapter(client { respondSse(body) }, config).generate(request()).toList()

  private suspend fun failure(status: HttpStatusCode, body: String) =
    assertIs<ModelEvent.Failed>(
        OpenAiChatAdapter(
            client {
              respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
            },
            config,
          )
          .generate(request())
          .toList()
          .single()
      )
      .failure

  /** The same failure path, but over a client the caller configured with `expectSuccess = true`. */
  private suspend fun strictFailure(status: HttpStatusCode, body: String) =
    assertIs<ModelEvent.Failed>(
        OpenAiChatAdapter(
            HttpClient(
              MockEngine {
                respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
              }
            ) {
              expectSuccess = true
            },
            config,
          )
          .generate(request())
          .toList()
          .single()
      )
      .failure

  private fun client(
    captured: MutableList<HttpRequestData>? = null,
    handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
  ) =
    HttpClient(
      MockEngine { request ->
        captured?.add(request)
        handler(request)
      }
    )

  private fun MockRequestHandleScope.respondSse(body: String) =
    respondSse(ByteReadChannel(body.encodeToByteArray()))

  private fun MockRequestHandleScope.respondSse(channel: ByteReadChannel) =
    respond(
      content = channel,
      status = HttpStatusCode.OK,
      headers = headersOf(HttpHeaders.ContentType, "text/event-stream"),
    )

  /**
   * A body delivered piece by piece, with virtual-time gaps between the pieces. With [close] false
   * the channel stays open and silent after the last piece: a server that stalls mid-stream.
   */
  private fun CoroutineScope.dripping(
    pieces: List<String>,
    gap: Duration,
    close: Boolean = true,
  ): ByteReadChannel {
    val channel = ByteChannel()
    launch {
      try {
        pieces.forEach {
          delay(gap)
          channel.writeFully(it.encodeToByteArray())
          channel.flush()
        }
        if (close) channel.flushAndClose()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // A cancelled collector closes the response channel under this writer; that is the point
        // of the test, not a failure of it.
      }
    }
    return channel
  }

  /**
   * Writes [first] immediately, then suspends on [gate] before writing anything in [rest]. The gate
   * is meant to be released only once the test has finished observing what arrived, so the second
   * write is deterministically withheld until then, independent of any clock — virtual or real.
   * This writer is not a structured child of the collector's job (the mock engine runs it on its
   * own scope), so the caller must complete [gate] itself once done, or the coroutine leaks past
   * `runTest`.
   */
  private fun CoroutineScope.gated(
    first: String,
    rest: List<String>,
    gate: CompletableDeferred<Unit>,
  ): ByteReadChannel {
    val channel = ByteChannel()
    launch {
      try {
        channel.writeFully(first.encodeToByteArray())
        channel.flush()
        gate.await()
        rest.forEach {
          channel.writeFully(it.encodeToByteArray())
          channel.flush()
        }
        channel.flushAndClose()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // A cancelled collector closes the response channel under this writer; that is the point
        // of the test, not a failure of it.
      }
    }
    return channel
  }

  private fun request(
    tools: List<ToolSpec> = emptyList(),
    limits: GenerationLimits = GenerationLimits(),
  ) =
    ModelRequest(
      instructions = "be brief",
      messages = listOf(Message.User("hi")),
      tools = tools,
      limits = limits,
    )

  private fun sse(vararg payloads: String) = payloads.joinToString("") { "data: $it\n\n" }

  private fun contentChunk(text: String) =
    """{"choices":[{"index":0,"delta":{"content":"$text"}}]}"""

  private fun finishChunk(reason: String) =
    """{"choices":[{"index":0,"delta":{},"finish_reason":"$reason"}]}"""

  private fun usageChunk() = """{"choices":[],"usage":{"prompt_tokens":7,"completion_tokens":3}}"""

  private companion object {
    const val DONE = "[DONE]"
  }
}
