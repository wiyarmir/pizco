package es.wiyarmir.pizco.model.http

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.model.ModelRequest
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO as ClientCIO
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO as ServerCIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondText
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.utils.io.writeStringUtf8
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * The adapter against a real socket: an embedded Ktor server on an ephemeral port, a real CIO
 * client, and one deliberately broken behaviour per test.
 *
 * These are real network and real time, so every test is [runBlocking] on [Dispatchers.IO] rather
 * than `runTest`: virtual time would neither drive the server's own dispatcher nor the client's
 * socket, and the delays here are the point of the cases, not incidental waiting.
 *
 * The server hands each handler a `disconnected` [CompletableDeferred] completed in the handler's
 * `finally`, which is how the cancellation case observes that the client really went away rather
 * than merely stopping its own collection.
 */
class FaultServerTest {

  // ---- HTTP status before the stream -------------------------------------------------------

  @Test
  fun status429WithErrorBodyIsRetryableWithTheServersMessage() {
    val failure = failure {
      call.respondText(
        """{"error":{"message":"slow down"}}""",
        ContentType.Application.Json,
        HttpStatusCode.TooManyRequests,
      )
    }
    assertEquals("http_429", failure.code)
    assertEquals("slow down", failure.message)
    assertTrue(failure.retryable, "429 is the canonical retryable status")
  }

  @Test
  fun status500WithoutBodyIsRetryable() {
    val failure = failure { call.respondText("", status = HttpStatusCode.InternalServerError) }
    assertEquals("http_500", failure.code)
    assertTrue(failure.retryable, "a server error is retryable")
  }

  // ---- broken streams ------------------------------------------------------------------------

  @Test
  fun bodyCutAfterNBytesIsTruncated() {
    // Only the first event of a valid stream, and then the body ends. Aborting the response
    // instead of ending it is not expressible reliably through ktor-server-cio — roughly a third of
    // the time the socket stayed open and only the client's budget ended the turn — and the CIO
    // client cannot tell an aborted chunked body from a finished one anyway, so the deterministic
    // way to write the case is to stop the body where the disconnect would have cut it.
    val body = sse(contentChunk("Hel"), contentChunk("lo"), finishChunk("stop"), DONE)
    val failure = failure {
      call.respondBytesWriter(ContentType.Text.EventStream) {
        writeStringUtf8(body.take(sse(contentChunk("Hel")).length))
        flush()
      }
    }
    assertEquals("stream_truncated", failure.code)
    assertTrue(failure.retryable, "an interrupted answer is worth asking for again")
  }

  @Test
  fun bodyCutInsideAnSseEventIsTruncated() {
    // The cut falls in the middle of a `data:` line rather than on an event boundary. The half is
    // discarded rather than decoded, so this is the same retryable truncation and not a
    // `stream_malformed` verdict on debris the server never meant to send.
    val body = sse(contentChunk("Hel"), contentChunk("lo"), finishChunk("stop"), DONE)
    val failure = failure {
      call.respondBytesWriter(ContentType.Text.EventStream) {
        writeStringUtf8(body.take(sse(contentChunk("Hel")).length + "data: {\"choi".length))
        flush()
      }
    }
    assertEquals("stream_truncated", failure.code)
    assertTrue(failure.retryable)
  }

  @Test
  fun stallingServerTimesOut() {
    // No status, no bytes, ever. Only the adapter's own budget ends the turn.
    val failure = failure { awaitCancellation() }
    assertEquals("timeout", failure.code)
    assertTrue(failure.retryable)
  }

  @Test
  fun malformedSseIsNotRetryable() {
    val failure = failure { sseBody("data: {not json}\n\n") }
    assertEquals("stream_malformed", failure.code)
    assertTrue(!failure.retryable, "a server that speaks nonsense will speak it again")
  }

  @Test
  fun duplicateTerminalChunkIsMalformed() {
    val failure = failure {
      sseBody(sse(contentChunk("hi"), finishChunk("stop"), finishChunk("stop"), DONE))
    }
    assertEquals("stream_malformed", failure.code)
    assertTrue(!failure.retryable)
  }

  @Test
  fun bodyEndingWithoutDoneOrFinishReasonIsTruncated() {
    val failure = failure { sseBody(sse(contentChunk("half a th"))) }
    assertEquals("stream_truncated", failure.code)
    assertTrue(failure.retryable, "the server may well answer the same request properly")
  }

  // ---- streams that are merely rude ------------------------------------------------------------

  @Test
  fun bodyEndingWithoutDoneCompletesWhenTheFinishReasonArrived() {
    // [DONE] is a courtesy; a finish reason plus the end of the body is a complete answer.
    val events = collect { sseBody(sse(contentChunk("Hello"), finishChunk("stop"))) }
    val response = assertIs<ModelEvent.Complete>(events.last()).response
    assertEquals(FinishReason.STOP, response.finishReason)
    assertEquals("Hello", response.text)
  }

  @Test
  fun slowDripCompletes() {
    val events = collect {
      drip(
        listOf(sse(contentChunk("Hel")), sse(contentChunk("lo")), sse(finishChunk("stop"), DONE)),
        perChunk = 20.milliseconds,
      )
    }
    assertEquals(
      listOf(ModelEvent.TextDelta("Hel"), ModelEvent.TextDelta("lo")),
      events.dropLast(1),
    )
    assertEquals("Hello", assertIs<ModelEvent.Complete>(events.last()).response.text)
  }

  // ---- cancellation ----------------------------------------------------------------------------

  @Test
  fun cancellationClosesTheConnection() =
    withServer({ disconnected ->
      try {
        drip(
          // Long enough that the handler can only reach its `finally` because the client went
          // away, never because the stream ran out.
          List(2_000) { sse(contentChunk("tick")) } + sse(finishChunk("stop"), DONE),
          perChunk = 20.milliseconds,
        )
      } finally {
        disconnected.complete(Unit)
      }
    }) { port, disconnected ->
      val client = HttpClient(ClientCIO)
      val events = mutableListOf<ModelEvent>()
      var thrown: Throwable? = null
      try {
        // A generous budget: what ends this turn must be the collector, not the deadline.
        val adapter = OpenAiChatAdapter(client, config(port, timeout = 30.seconds))
        val job = launch {
          try {
            adapter.generate(request()).collect { event ->
              events += event
              if (event is ModelEvent.TextDelta) cancel("the collector has seen enough")
            }
          } catch (e: CancellationException) {
            thrown = e
            throw e
          }
        }
        job.join()

        assertTrue(job.isCancelled)
        assertIs<CancellationException>(thrown, "cancellation propagates, it is never a Failed")
        assertTrue(
          events.none { it is ModelEvent.Complete || it is ModelEvent.Failed },
          "no terminal event after cancellation: $events",
        )
        withTimeout(5.seconds) { disconnected.await() }
      } finally {
        client.close()
      }
    }

  // ---- helpers ---------------------------------------------------------------------------------

  /**
   * Runs [behaviour] as the only route of a server on an ephemeral port, then [block] against it.
   */
  private fun <T> withServer(
    behaviour: suspend RoutingContext.(disconnected: CompletableDeferred<Unit>) -> Unit,
    block: suspend CoroutineScope.(port: Int, disconnected: CompletableDeferred<Unit>) -> T,
  ): T =
    runBlocking(Dispatchers.IO) {
      val disconnected = CompletableDeferred<Unit>()
      val server =
        // Bound to loopback only: a wildcard bind makes macOS raise the "accept incoming network
        // connections" firewall prompt, which blocks an unattended run on the self-hosted runner.
        embeddedServer(ServerCIO, host = "127.0.0.1", port = 0) {
            routing { post("/v1/chat/completions") { behaviour(disconnected) } }
          }
          // startSuspend, not start: `start(wait = false)` returns once the socket is bound but
          // before the application module has necessarily finished installing, and a request that
          // wins that race is answered with a 404 by a server that has no routes yet.
          .startSuspend(wait = false)
      try {
        val port = server.engine.resolvedConnectors().first().port
        block(port, disconnected)
      } finally {
        server.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)
      }
    }

  private fun collect(behaviour: suspend RoutingContext.() -> Unit): List<ModelEvent> =
    withServer({ behaviour() }) { port, _ ->
      val client = HttpClient(ClientCIO)
      try {
        OpenAiChatAdapter(client, config(port)).generate(request()).toList()
      } finally {
        client.close()
      }
    }

  private fun failure(behaviour: suspend RoutingContext.() -> Unit): ModelFailure {
    val events = collect(behaviour)
    return assertIs<ModelEvent.Failed>(events.last(), "expected a failure, got $events").failure
  }

  private suspend fun RoutingContext.sseBody(body: String) =
    call.respondBytesWriter(ContentType.Text.EventStream) {
      writeStringUtf8(body)
      flush()
    }

  private suspend fun RoutingContext.drip(pieces: List<String>, perChunk: Duration) =
    call.respondBytesWriter(ContentType.Text.EventStream) {
      for (piece in pieces) {
        delay(perChunk)
        writeStringUtf8(piece)
        flush()
      }
    }

  private fun config(port: Int, timeout: Duration = 2.seconds) =
    OpenAiChatConfig(
      baseUrl = "http://127.0.0.1:$port/v1",
      model = "fault",
      requestTimeout = timeout,
    )

  private fun request() =
    ModelRequest(
      instructions = "be brief",
      messages = listOf(Message.User("hi")),
      tools = emptyList(),
      limits = GenerationLimits(),
    )

  private fun sse(vararg payloads: String) = payloads.joinToString("") { "data: $it\n\n" }

  private fun contentChunk(text: String) =
    """{"choices":[{"index":0,"delta":{"content":"$text"}}]}"""

  private fun finishChunk(reason: String) =
    """{"choices":[{"index":0,"delta":{},"finish_reason":"$reason"}]}"""

  private companion object {
    const val DONE = "[DONE]"
  }
}
