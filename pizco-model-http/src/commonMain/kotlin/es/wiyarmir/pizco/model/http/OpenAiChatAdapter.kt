package es.wiyarmir.pizco.model.http

import arrow.core.raise.catch
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.model.ModelIdentity
import es.wiyarmir.pizco.model.ModelRequest
import io.ktor.client.HttpClient
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Streaming adapter for OpenAI-compatible `/chat/completions` endpoints.
 *
 * The [client] is caller-owned: the adapter issues requests on it and never closes or reconfigures
 * it, so a host can share one client (and its connection pool) across adapters. Nothing is added to
 * the client either — the body is hand-encoded and the request bound with [withTimeoutOrNull] —
 * because a plugin the adapter needs might not be installed on a client it does not own.
 *
 * Every turn ends in exactly one terminal event, and nothing is emitted after it. Cancellation of
 * the collector cancels the request and rethrows: it is never reported as a [ModelEvent.Failed].
 *
 * The events travel over a rendezvous [channelFlow] rather than a plain `flow`: Ktor runs the
 * `execute` block on the engine's own dispatcher on some targets (Node.js among them), which a
 * plain flow rejects as an emission from another coroutine. The rendezvous capacity keeps the
 * backpressure of a plain flow, so the reader still stops as soon as the collector stops.
 */
public class OpenAiChatAdapter(
  private val client: HttpClient,
  private val config: OpenAiChatConfig,
  private val metadataSink: ResponseMetadataSink? = null,
) : ModelAdapter {

  override val identity: ModelIdentity =
    ModelIdentity("openai-chat:${config.model}@${config.baseUrl}")

  override val capabilities: ModelCapabilities =
    ModelCapabilities(structuredActions = true, streaming = true)

  private val url = config.baseUrl.trimEnd('/') + "/chat/completions"

  /**
   * The turn's single terminal event, held back until the request is over.
   *
   * The terminal event is recorded here instead of being sent where it is produced, and is sent
   * once, at the end, outside [withTimeoutOrNull]. Sending it in place would race the deadline: a
   * rendezvous `send` suspends until the collector takes the element, and prompt cancellation can
   * cut that `send` either before delivery (the collector would then see no terminal at all) or
   * just after it (the timeout handler would then append a second one). Recording first and sending
   * outside the timed section removes both windows: after this point nothing can cancel the send
   * except the collector itself, which is entitled to stop listening.
   */
  private class Turn {
    var terminal: ModelEvent? = null
    var metadataReported = false

    /** Records the first terminal event only; later ones are dropped. */
    fun fail(code: String, message: String, retryable: Boolean = false, cause: Throwable? = null) {
      if (terminal == null) {
        terminal = ModelEvent.Failed(ModelFailure(code, message, retryable, cause))
      }
    }
  }

  override fun generate(request: ModelRequest): Flow<ModelEvent> = channelFlow {
    generate(request, this)
  }
    .buffer(Channel.RENDEZVOUS)

  /** The turn itself, confined to the producer coroutine that owns [scope]'s channel. */
  private suspend fun generate(request: ModelRequest, scope: ProducerScope<ModelEvent>) {
    if (request.tools.any { it.name == config.askUserToolName }) {
      scope.send(
        ModelEvent.Failed(
          ModelFailure(
            code = "reserved_tool_name",
            message =
              "'${config.askUserToolName}' is reserved for the adapter's synthetic question tool",
            retryable = false,
          )
        )
      )
      return
    }

    val body = RequestEncoder.body(request, config).toString()
    val budget = listOfNotNull(config.requestTimeout, request.limits.deadline).minOrNull()
    val turn = Turn()
    // Arrow's `catch` owns the filtering: it rethrows everything Arrow classifies as fatal —
    // `CancellationException`, `InterruptedException`, `LinkageError`, `VirtualMachineError` —
    // so a hand-maintained list of types cannot drift out of date (ADR 0003, rule (d)).
    catch({
      if (budget == null) {
        stream(scope, body, turn)
      } else if (withTimeoutOrNull(budget) { stream(scope, body, turn) } == null) {
        turn.fail("timeout", "no complete response within $budget", retryable = true)
      }
    }) { e ->
      when (e) {
        is SseParser.EventTooLarge ->
          turn.fail("stream_too_large", e.message ?: "SSE event too large", cause = e)
        else -> turn.fail("transport", e.message ?: e.toString(), retryable = true, cause = e)
      }
    }
    turn.terminal?.let { scope.send(it) }
  }

  private suspend fun stream(out: SendChannel<ModelEvent>, body: String, turn: Turn) {
    client
      .preparePost(url) {
        // Set, not append: an extra header repeating a name the adapter already wrote (an
        // Authorization the caller wants to shape itself, say) must replace it, never be sent
        // alongside it.
        // Status handling belongs to the adapter, which reads the error body under its own bound
        // and produces `http_<status>`. A caller-owned client configured with
        // `expectSuccess = true` would otherwise throw before `execute`'s block runs and every
        // status would arrive here as an opaque `transport` failure. Set on the request, not the
        // client: the client is the caller's and is never reconfigured.
        expectSuccess = false
        config.apiKey?.let { headers[HttpHeaders.Authorization] = "Bearer $it" }
        config.extraHeaders.forEach { (name, value) -> headers[name] = value }
        contentType(ContentType.Application.Json)
        accept(ContentType.Text.EventStream)
        setBody(body)
      }
      .execute { response ->
        if (response.status.value >= 400) {
          httpFailure(response, turn)
          return@execute
        }
        out.consume(response, turn)
      }
  }

  /**
   * Turns a >= 400 response into the turn's terminal failure.
   *
   * At most [OpenAiChatConfig.maxEventBytes] of the body are read before `error.message` is looked
   * for: an error body is provider-controlled and unbounded, and buffering all of it to quote one
   * field would let a misbehaving server exhaust the host's memory. A body cut short by the bound
   * stops parsing as JSON, so the failure falls back to the status line.
   */
  private suspend fun httpFailure(response: HttpResponse, turn: Turn) {
    val status = response.status.value
    val text = catch({ response.boundedBody(config.maxEventBytes) }) { "" }
    turn.fail(
      code = "http_$status",
      message = errorMessage(text) ?: "HTTP $status ${response.status.description}",
      retryable = status == TOO_MANY_REQUESTS || status >= INTERNAL_SERVER_ERROR,
    )
  }

  /**
   * Reads the response body until the assembler produces its terminal event, then returns without
   * draining the rest: the connection is released by `execute`, and a server that keeps the stream
   * open past its own terminal chunk must not hold the turn.
   */
  private suspend fun SendChannel<ModelEvent>.consume(response: HttpResponse, turn: Turn) {
    val parser = SseParser(config.maxEventBytes)
    val assembler = ChatStreamAssembler(config.askUserToolName, config.maxToolArgumentBytes)
    val channel = response.bodyAsChannel()
    val buffer = ByteArray(READ_BUFFER_BYTES)
    while (true) {
      val read = channel.readAvailable(buffer, 0, buffer.size)
      if (read < 0) break
      // Ktor answers 0 only for a zero-length request, so this cannot spin: a non-empty request
      // either suspends for bytes or reports the end of the body with -1.
      if (read == 0) {
        yield()
        continue
      }
      if (dispatch(parser.feed(buffer.copyOf(read)), assembler, turn)) {
        reportMissingMetadata(turn)
        return
      }
    }
    if (dispatch(parser.finish(), assembler, turn)) {
      reportMissingMetadata(turn)
      return
    }
    assembler.onEnd().forEach { turn.terminal = it }
    reportMissingMetadata(turn)
  }

  /**
   * Reports [ResponseMetadata] with both fields null once the response has ended without any chunk
   * carrying a `system_fingerprint` or `model`, so a caller can record their absence as
   * "unavailable" rather than confuse it with never having received a response at all.
   */
  private fun reportMissingMetadata(turn: Turn) {
    if (turn.metadataReported) return
    turn.metadataReported = true
    metadataSink?.onMetadata(ResponseMetadata(systemFingerprint = null, model = null))
  }

  /**
   * Feeds parsed events to the assembler, sending text deltas as they come and recording the
   * terminal event without sending it. True once the terminal event has been recorded, which is the
   * signal to stop reading.
   */
  private suspend fun SendChannel<ModelEvent>.dispatch(
    events: List<SseParser.Event>,
    assembler: ChatStreamAssembler,
    turn: Turn,
  ): Boolean {
    for (event in events) {
      if (event is SseParser.Event.Data) reportMetadata(event.payload, turn)
      val produced =
        when (event) {
          is SseParser.Event.Data -> assembler.onData(event.payload)
          SseParser.Event.Done -> assembler.onDone()
        }
      for (single in produced) {
        if (single is ModelEvent.TextDelta) send(single) else turn.terminal = single
      }
      if (assembler.terminated) return true
    }
    return false
  }

  /**
   * Reports [ResponseMetadata] from the first chunk carrying a `system_fingerprint` or `model`,
   * before any [ModelEvent] for that chunk is sent. A chunk that fails to parse is left to the
   * assembler, which produces the `stream_malformed` failure for it.
   */
  private fun reportMetadata(payload: String, turn: Turn) {
    if (metadataSink == null || turn.metadataReported) return
    val chunk =
      try {
        ChunkJson.decodeFromString(ChatChunk.serializer(), payload)
      } catch (_: Exception) {
        return
      }
    if (chunk.systemFingerprint != null || chunk.model != null) {
      turn.metadataReported = true
      metadataSink.onMetadata(ResponseMetadata(chunk.systemFingerprint, chunk.model))
    }
  }

  /** The first [limit] bytes of the body, decoded; the rest is never read. */
  private suspend fun HttpResponse.boundedBody(limit: Int): String {
    val channel = bodyAsChannel()
    val buffer = ByteArray(minOf(limit, READ_BUFFER_BYTES))
    var body = ByteArray(0)
    while (body.size < limit) {
      val read = channel.readAvailable(buffer, 0, minOf(buffer.size, limit - body.size))
      if (read < 0) break
      if (read == 0) {
        yield()
        continue
      }
      val grown = body.copyOf(body.size + read)
      buffer.copyInto(grown, body.size, 0, read)
      body = grown
    }
    return body.decodeToString()
  }

  /** `error.message` from a provider error body, when it has one. */
  private fun errorMessage(body: String): String? =
    catch({
      (ChunkJson.parseToJsonElement(body) as? JsonObject)
        ?.get("error")
        ?.let { it as? JsonObject }
        ?.get("message")
        ?.jsonPrimitive
        ?.contentOrNull
    }) {
      null
    }

  private companion object {
    const val READ_BUFFER_BYTES = 8 * 1024
    const val TOO_MANY_REQUESTS = 429
    const val INTERNAL_SERVER_ERROR = 500
  }
}
