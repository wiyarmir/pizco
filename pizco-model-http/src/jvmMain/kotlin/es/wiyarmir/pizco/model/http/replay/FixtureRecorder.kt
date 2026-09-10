package es.wiyarmir.pizco.model.http.replay

import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineCapability
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.readAvailable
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
 * The response body is read to the end here and handed on as a fresh channel: a recording needs the
 * bytes, and the caller downstream needs them too. That makes the recorder unsuitable for an
 * unbounded stream, which is the right trade for capturing chat turns.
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
  ) : this(delegate, redactHeaders + config.extraHeaders.keys, maskBodyFields)

  private val recorded = CopyOnWriteArrayList<Interaction>()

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
    val body = response.body
    if (body !is ByteReadChannel) return response

    val bytes = java.io.ByteArrayOutputStream()
    val boundaries = mutableListOf<Int>()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
      val read = body.readAvailable(buffer, 0, buffer.size)
      if (read < 0) break
      if (read == 0) continue
      bytes.write(buffer, 0, read)
      boundaries += bytes.size()
    }
    val captured = bytes.toByteArray()

    recorded +=
      Interaction(
        request = data.sanitised(redactHeaders, maskBodyFields),
        response =
          RecordedResponse(
            status = response.statusCode.value,
            headers = HeaderSanitiser.response(response.headers, redactHeaders),
            bodyBase64 = Base64.getEncoder().encodeToString(captured),
            chunkBoundaries = boundaries,
          ),
      )

    return HttpResponseData(
      statusCode = response.statusCode,
      requestTime = response.requestTime,
      headers = response.headers,
      version = response.version,
      body = ByteReadChannel(captured),
      callContext = response.callContext,
    )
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
}
