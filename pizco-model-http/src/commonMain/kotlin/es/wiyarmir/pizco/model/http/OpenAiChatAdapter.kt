package es.wiyarmir.pizco.model.http

import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.model.ModelIdentity
import es.wiyarmir.pizco.model.ModelRequest
import io.ktor.client.HttpClient
import io.ktor.client.request.accept
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withTimeoutOrNull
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
) : ModelAdapter {

  override val identity: ModelIdentity =
    ModelIdentity("openai-chat:${config.model}@${config.baseUrl}")

  override val capabilities: ModelCapabilities =
    ModelCapabilities(structuredActions = true, streaming = true)

  private val url = config.baseUrl.trimEnd('/') + "/chat/completions"

  /** Terminal-event bookkeeping shared between the streaming loop and the failure handlers. */
  private class Turn {
    var terminated = false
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
    try {
      if (budget == null) {
        stream(scope, body, turn)
      } else if (withTimeoutOrNull(budget) { stream(scope, body, turn) } == null) {
        scope.failWith(turn, "timeout", "no complete response within $budget", retryable = true)
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: SseParser.EventTooLarge) {
      scope.failWith(turn, "stream_too_large", e.message ?: "SSE event too large", cause = e)
    } catch (e: Exception) {
      scope.failWith(turn, "transport", e.message ?: e.toString(), retryable = true, cause = e)
    }
  }

  private suspend fun SendChannel<ModelEvent>.failWith(
    turn: Turn,
    code: String,
    message: String,
    retryable: Boolean = false,
    cause: Throwable? = null,
  ) {
    if (turn.terminated) return
    turn.terminated = true
    send(ModelEvent.Failed(ModelFailure(code, message, retryable, cause)))
  }

  private suspend fun stream(out: SendChannel<ModelEvent>, body: String, turn: Turn) {
    client
      .preparePost(url) {
        config.apiKey?.let { header(HttpHeaders.Authorization, "Bearer $it") }
        config.extraHeaders.forEach { (name, value) -> header(name, value) }
        contentType(ContentType.Application.Json)
        accept(ContentType.Text.EventStream)
        setBody(body)
      }
      .execute { response ->
        if (response.status.value >= 400) {
          out.httpFailure(response, turn)
          return@execute
        }
        out.consume(response, turn)
      }
  }

  private suspend fun SendChannel<ModelEvent>.httpFailure(response: HttpResponse, turn: Turn) {
    val status = response.status.value
    val text =
      try {
        response.bodyAsText()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        ""
      }
    failWith(
      turn,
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
      if (read == 0) continue
      if (dispatch(parser.feed(buffer.copyOf(read)), assembler, turn)) return
    }
    if (dispatch(parser.finish(), assembler, turn)) return
    for (event in assembler.onEnd()) send(event)
    turn.terminated = true
  }

  /** Feeds parsed events to the assembler; true once the terminal event has been emitted. */
  private suspend fun SendChannel<ModelEvent>.dispatch(
    events: List<SseParser.Event>,
    assembler: ChatStreamAssembler,
    turn: Turn,
  ): Boolean {
    for (event in events) {
      val produced =
        when (event) {
          is SseParser.Event.Data -> assembler.onData(event.payload)
          SseParser.Event.Done -> assembler.onDone()
        }
      for (single in produced) send(single)
      if (assembler.terminated) {
        turn.terminated = true
        return true
      }
    }
    return false
  }

  /** `error.message` from a provider error body, when it has one. */
  private fun errorMessage(body: String): String? =
    try {
      (ChunkJson.parseToJsonElement(body) as? JsonObject)
        ?.get("error")
        ?.let { it as? JsonObject }
        ?.get("message")
        ?.jsonPrimitive
        ?.contentOrNull
    } catch (_: Exception) {
      null
    }

  private companion object {
    const val READ_BUFFER_BYTES = 8 * 1024
    const val TOO_MANY_REQUESTS = 429
    const val INTERNAL_SERVER_ERROR = 500
  }
}
