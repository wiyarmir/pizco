package es.wiyarmir.pizco.model.http.replay

import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineCapability
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.WriterJob
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineDispatcher

/**
 * An engine that forwards every call to [delegate] and keeps a sanitised recording of it.
 *
 * It is an engine of its own rather than a `by delegate` decorator because `HttpClientEngine`
 * installs itself into the client's send pipeline, and a delegated `install` would wire the client
 * straight to the wrapped engine — the recorder's `execute` would never run. Extending
 * [HttpClientEngineBase] puts the recorder in the pipeline and leaves the delegate reachable only
 * through it.
 *
 * The response body is **teed**, not buffered: each chunk the delegate produces is appended to the
 * capture and written straight on to the consumer before the next read, so a recording adapter sees
 * its deltas exactly when it would without the recorder, and a provider that sends `[DONE]` and
 * keeps the connection open does not stall the turn waiting for an EOF that never comes. The tee
 * never reads more than one buffer ahead of the consumer.
 *
 * A capture therefore ends in one of two ways, and [RecordedResponse.complete] says which: the
 * delegate closed the body (`true`), or the consumer stopped first — it read its own terminal
 * event, or was cancelled — while the body was still open (`false`). A partial capture is kept and
 * written to the fixture: the fact is data a reviewer needs, and a replay of it ends the body where
 * the capture stopped, which is exactly what the consumer saw. Because the capture finishes with
 * the tee rather than with the call, [awaitCaptures] exists for a caller that wants to read
 * [interactions] or build a fixture straight after a partial read.
 *
 * At most [maxCaptureBytes] of a body are kept. Past the bound the tee keeps forwarding — the
 * consumer is never throttled by the recorder's memory budget — and marks the interaction
 * [RecordedResponse.truncatedCapture].
 *
 * Credentials never enter a recording: see [HeaderSanitiser]. [redactHeaders] carries the names the
 * host chose itself. Prefer the [OpenAiChatConfig] constructor: it adds the config's `extraHeaders`
 * keys to the redaction set on its own, so a header the adapter sends can never be recorded because
 * the caller forgot to name it. [maskBodyFields] replaces top-level body fields with
 * `"<redacted>"`; it defaults to none because a chat-completions body carries the conversation and
 * nothing else.
 */
public class FixtureRecorder(
  private val delegate: HttpClientEngine,
  private val redactHeaders: Set<String> = emptySet(),
  private val maskBodyFields: Set<String> = emptySet(),
  private val maxCaptureBytes: Int = DEFAULT_MAX_CAPTURE_BYTES,
) : HttpClientEngineBase("fixture-recorder") {

  /**
   * The documented way to build a recorder: every header the adapter sends from [config] is
   * redacted whether or not the caller names it in [redactHeaders].
   */
  public constructor(
    delegate: HttpClientEngine,
    config: OpenAiChatConfig,
    redactHeaders: Set<String> = emptySet(),
    maskBodyFields: Set<String> = emptySet(),
    maxCaptureBytes: Int = DEFAULT_MAX_CAPTURE_BYTES,
  ) : this(delegate, redactHeaders + config.extraHeaders.keys, maskBodyFields, maxCaptureBytes)

  private val recorded = CopyOnWriteArrayList<Interaction>()
  private val captures = CopyOnWriteArrayList<WriterJob>()

  override val config: HttpClientEngineConfig
    get() = delegate.config

  override val dispatcher: CoroutineDispatcher
    get() = delegate.dispatcher

  override val supportedCapabilities: Set<HttpClientEngineCapability<*>>
    get() = delegate.supportedCapabilities

  /** The interactions captured so far, in the order their responses completed. */
  public val interactions: List<Interaction>
    get() = recorded.toList()

  @InternalAPI
  override suspend fun execute(data: HttpRequestData): HttpResponseData {
    val response = delegate.execute(data)
    val source = response.body
    if (source !is ByteReadChannel) return response

    val request = data.sanitised(redactHeaders, maskBodyFields)
    val headers = HeaderSanitiser.response(response.headers, redactHeaders)
    val callContext = callContext()
    val tee =
      writer(callContext) {
        val capture = Capture(maxCaptureBytes)
        try {
          val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
          while (true) {
            val read = source.readAvailable(buffer, 0, buffer.size)
            if (read < 0) {
              capture.complete = true
              break
            }
            if (read == 0) continue
            capture.append(buffer, read)
            // Written before the next read: the tee is never more than one buffer ahead of the
            // consumer, so the consumer's backpressure is still the delegate's backpressure.
            channel.writeFully(buffer, 0, read)
            channel.flush()
          }
        } finally {
          // The consumer stopping is an ordinary end of a recording, not a failure: whatever it
          // read is stored, marked partial. Cancelling the delegate here releases the connection
          // under the request's own lifetime rather than leaving it draining.
          if (!capture.complete) source.cancel(null)
          recorded +=
            Interaction(
              request = request,
              response =
                RecordedResponse(
                  status = response.statusCode.value,
                  headers = headers,
                  bodyBase64 = Base64.getEncoder().encodeToString(capture.bytes()),
                  chunkBoundaries = capture.boundaries.toList(),
                  complete = capture.complete,
                  truncatedCapture = capture.truncated,
                ),
            )
        }
      }
    captures.add(tee)

    return HttpResponseData(
      statusCode = response.statusCode,
      requestTime = response.requestTime,
      headers = response.headers,
      version = response.version,
      body = tee.channel,
      callContext = callContext,
    )
  }

  /**
   * Suspends until every tee started so far has finished capturing.
   *
   * A capture ends with the body, which for a partial read outlives the call that made it. Await
   * before reading [interactions] or calling [toFixture] on anything but a body read to its end.
   */
  public suspend fun awaitCaptures() {
    captures.toList().forEach { it.job.join() }
  }

  /** The growing capture of one response body, owned by that response's tee coroutine. */
  private class Capture(private val limit: Int) {
    private val buffer = java.io.ByteArrayOutputStream()
    val boundaries = mutableListOf<Int>()
    var complete: Boolean = false
    var truncated: Boolean = false

    fun append(chunk: ByteArray, length: Int) {
      val room = limit - buffer.size()
      if (room <= 0) {
        truncated = true
        return
      }
      buffer.write(chunk, 0, minOf(room, length))
      if (length > room) truncated = true
      // Boundaries index the capture, so once it stops growing there is nothing to mark.
      boundaries += buffer.size()
    }

    fun bytes(): ByteArray = buffer.toByteArray()
  }

  /** A fixture over everything captured so far. */
  public fun toFixture(name: String, serverKind: String, model: String): Fixture =
    Fixture(
      name = name,
      recordedAt =
        DateTimeFormatter.ISO_INSTANT.format(Instant.now().truncatedTo(ChronoUnit.SECONDS)),
      adapter = "openai-chat",
      server = FixtureServer(kind = serverKind, model = model),
      synthetic = false,
      interactions = interactions,
    )

  override fun close() {
    super.close()
    delegate.close()
  }

  private companion object {
    /**
     * 4 MiB: far past any chat turn, and small enough that a runaway stream cannot exhaust a host.
     */
    const val DEFAULT_MAX_CAPTURE_BYTES = 4 * 1024 * 1024
  }
}
