package es.wiyarmir.pizco.model.http.replay

import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headers
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.yield

/**
 * Serves a [Fixture]'s recorded responses in order and validates every outbound request first.
 *
 * A mismatch does not throw. A thrown mismatch would reach the adapter as a transport failure and a
 * test that expects a failure would pass on the wrong one, so the engine still serves the recorded
 * response — the adapter proceeds exactly as it did when the fixture was made — and appends the
 * diff to [violations]. Replay tests assert `violations.isEmpty()` and `consumed` against the
 * fixture's own interaction count, independently of whatever the adapter emitted.
 *
 * [chunking] decides how the recorded bytes reach the reader. The recorded boundaries reproduce the
 * capture; the others re-cut the same bytes to prove the parser owns no framing assumption —
 * [Chunking.Fixed] at an arbitrary size, [Chunking.SplitUtf8] straight through multi-byte
 * sequences. Chunks are written and flushed one at a time with a yield between, which offers the
 * reader every boundary; a reader that is slower than the writer may still coalesce two of them,
 * which is exactly what a real socket does too.
 */
public class FixtureReplayEngine(
  private val fixture: Fixture,
  private val chunking: Chunking = Chunking.Recorded,
  private val redactHeaders: Set<String> = emptySet(),
) : HttpClientEngineBase("fixture-replay") {

  /** How the recorded body is cut into writes on the way out. */
  public sealed interface Chunking {
    /** The boundaries the recorder observed. */
    public data object Recorded : Chunking

    /** Fixed-size writes; 1 byte is the pathological case a parser must survive. */
    public data class Fixed(val bytes: Int) : Chunking {
      init {
        require(bytes > 0) { "chunk size must be positive, was $bytes" }
      }
    }

    /** Cuts inside multi-byte UTF-8 sequences, and at least every 16 bytes. */
    public data object SplitUtf8 : Chunking
  }

  private val problems = CopyOnWriteArrayList<String>()
  private val served = AtomicInteger()
  private val cursor = AtomicInteger()

  /** Every outbound request that did not match its recording, as a diff. Empty is the pass. */
  public val violations: List<String>
    get() = problems.toList()

  /** How many recorded interactions have been served. */
  public val consumed: Int
    get() = served.get()

  override val config: HttpClientEngineConfig = HttpClientEngineConfig()

  @InternalAPI
  override suspend fun execute(data: HttpRequestData): HttpResponseData {
    val callContext = callContext()
    val index = cursor.getAndIncrement()
    val actual = data.sanitised(redactHeaders)
    if (index >= fixture.interactions.size) {
      problems +=
        "fixture '${fixture.name}' has ${fixture.interactions.size} interactions but a " +
          "request #${index + 1} was made to ${actual.method} ${actual.path}"
      return HttpResponseData(
        statusCode = HttpStatusCode.NotImplemented,
        requestTime = GMTDate(),
        headers = headers {},
        version = HttpProtocolVersion.HTTP_1_1,
        body = ByteReadChannel(ByteArray(0)),
        callContext = callContext,
      )
    }

    val interaction = fixture.interactions[index]
    RequestMatcher.diff(interaction.request, actual)?.let {
      problems += "fixture '${fixture.name}' interaction #${index + 1}:\n$it"
    }

    val recorded = interaction.response
    val bytes = Base64.getDecoder().decode(recorded.bodyBase64)
    val chunks = cut(bytes, recorded.chunkBoundaries)
    val body =
      writer(callContext) {
          chunks.forEach {
            channel.writeFully(it)
            channel.flush()
            yield()
          }
        }
        .channel
    served.incrementAndGet()

    return HttpResponseData(
      statusCode = HttpStatusCode.fromValue(recorded.status),
      requestTime = GMTDate(),
      headers = headers { recorded.headers.forEach { (name, value) -> append(name, value) } },
      version = HttpProtocolVersion.HTTP_1_1,
      body = body,
      callContext = callContext,
    )
  }

  private fun cut(bytes: ByteArray, boundaries: List<Int>): List<ByteArray> =
    when (chunking) {
      Chunking.Recorded -> slice(bytes, boundaries)
      is Chunking.Fixed -> slice(bytes, (chunking.bytes..bytes.size step chunking.bytes).toList())
      Chunking.SplitUtf8 -> slice(bytes, utf8Cuts(bytes))
    }

  /** [boundaries] are cumulative end offsets; anything past the last one is the final chunk. */
  private fun slice(bytes: ByteArray, boundaries: List<Int>): List<ByteArray> {
    val cuts = (boundaries.filter { it in 1..<bytes.size } + bytes.size).distinct().sorted()
    if (bytes.isEmpty()) return emptyList()
    var start = 0
    return cuts.map { end -> bytes.copyOfRange(start, end).also { start = end } }
  }

  /** Cut points that land on UTF-8 continuation bytes, so a code point spans two writes. */
  private fun utf8Cuts(bytes: ByteArray): List<Int> {
    val cuts = mutableListOf<Int>()
    var last = 0
    for (i in 1..<bytes.size) {
      if ((bytes[i].toInt() and 0xC0) == 0x80 || i - last >= MAX_RUN) {
        cuts += i
        last = i
      }
    }
    return cuts
  }

  private companion object {
    const val MAX_RUN = 16
  }
}
