package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.runtime.FailureCodes
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.Foundation.NSData
import platform.Foundation.create

/**
 * The facade's image bridge (P-13): a Swift-style pull reader behind core's `ImageReader`, reached
 * through `SessionHandle.startRun(parts, sink)`.
 */
class ImageBridgeTest {

  private val png = HostImageInput(listOf("image/png"), 8, 5_242_880, 20_971_520)
  private val bytes = Random(42).nextBytes(100_000)
  private val part = HostUserPart.image("img-1", "image/png", bytes.size.toLong(), sha256(bytes))

  @Test
  fun runWithPartsPersistsOrderedContent() = runBlocking {
    val source = ScriptedImageSource(bytes)
    val model = ChainHandler(listOf(complete("""{"text":"a cat","finishReason":"STOP"}""")))
    val store = RecordingStore()
    val session = handleOf(hostAdapter(model, png), store = store, imageSource = source)

    val outcome = session.startRun(listOf(HostUserPart.text("what is this?"), part), null).await()

    assertEquals(RunOutcomeKind.COMPLETED, outcome.kind, outcome.failure?.message)
    assertEquals(1, model.starts)
    val request = PizcoJson.parseToJsonElement(assertNotNull(model.requestJson)).jsonObject
    val user = request.getValue("messages").jsonArray.last().jsonObject
    assertEquals(
      listOf("text", "image"),
      user.getValue("content").jsonArray.map {
        it.jsonObject.getValue("type").jsonPrimitive.content
      },
    )
    val image = request.getValue("images").jsonArray.single().jsonObject
    assertEquals("img-1", image.getValue("id").jsonPrimitive.content)
    assertContentEquals(bytes, Base64.decode(image.getValue("data").jsonPrimitive.content))

    assertTrue(source.requested.isNotEmpty())
    assertTrue(source.requested.all { it in 1..65_536 }, "${source.requested}")
    val state = assertNotNull(store.latest)
    assertTrue("\"formatVersion\":2" in state, state)
    assertTrue(Base64.encode(bytes.copyOf(48)) !in state, "the stored state carries image bytes")
    // One open at send (validation) and one at request build, each closed exactly once.
    assertEquals(2, source.opens)
    assertEquals(2, source.closes)
    session.close()
  }

  @Test
  fun anOversizedChunkIsUnavailableAndClosed() = runBlocking {
    val source = ScriptedImageSource(bytes, oversize = true)
    val model = ChainHandler(emptyList())
    val session = handleOf(hostAdapter(model, png), imageSource = source)

    val outcome = session.startRun(listOf(part), null).await()

    assertFailed(FailureCodes.IMAGE_UNAVAILABLE, outcome)
    assertEquals(1, source.closes)
    assertEquals(0, model.starts)
    session.close()
  }

  @Test
  fun earlyEndIsDigestMismatch() = runBlocking {
    val source = ScriptedImageSource(bytes.copyOf(bytes.size / 2))
    val model = ChainHandler(emptyList())
    val session = handleOf(hostAdapter(model, png), imageSource = source)

    val outcome = session.startRun(listOf(part), null).await()

    assertFailed(FailureCodes.IMAGE_DIGEST_MISMATCH, outcome)
    assertEquals(1, source.closes)
    assertEquals(0, model.starts)
    session.close()
  }

  @Test
  fun missingIsUnavailable() = runBlocking {
    val source = ScriptedImageSource(bytes, open = Open.MISSING)
    val model = ChainHandler(emptyList())
    val session = handleOf(hostAdapter(model, png), imageSource = source)

    assertFailed(FailureCodes.IMAGE_UNAVAILABLE, session.startRun(listOf(part), null).await())
    assertEquals(1, source.opens)
    assertEquals(0, source.closes)
    assertEquals(0, model.starts)
    session.close()
  }

  @Test
  fun ioIsUnavailable() = runBlocking {
    val source = ScriptedImageSource(bytes, open = Open.IO)
    val model = ChainHandler(emptyList())
    val session = handleOf(hostAdapter(model, png), imageSource = source)

    val outcome = session.startRun(listOf(part), null).await()

    assertFailed(FailureCodes.IMAGE_UNAVAILABLE, outcome)
    assertEquals(0, model.starts)
    session.close()
  }

  @Test
  fun cancellationReachesTheHostAndCloses() = runBlocking {
    val source = ScriptedImageSource(bytes, hangReads = true)
    val model = ChainHandler(emptyList())
    val store = RecordingStore()
    val session = handleOf(hostAdapter(model, png), store = store, imageSource = source)

    val run = session.startRun(listOf(part), null)
    withTimeout(5_000) { source.readStarted.await() }
    run.cancel()
    val outcome = withTimeout(5_000) { run.await() }

    assertEquals(RunOutcomeKind.CANCELLED, outcome.kind)
    assertEquals(1, source.token.cancellations)
    assertEquals(1, source.closes)
    assertEquals(0, store.loads)
    assertEquals(0, store.writes)
    assertEquals(0, model.starts)
    session.close()
  }

  @Test
  fun noImageInputRejectsAtSend() = runBlocking {
    val source = ScriptedImageSource(bytes)
    val model = ChainHandler(emptyList())
    val session = handleOf(hostAdapter(model, imageInput = null), imageSource = source)

    val outcome = session.startRun(listOf(HostUserPart.text("look"), part), null).await()

    assertFailed(FailureCodes.UNSUPPORTED_INPUT, outcome)
    assertEquals(0, model.starts)
    assertEquals(0, source.opens)
    session.close()
  }

  @Test
  fun anInvalidImageReferenceIsAnInvalidArgument() = runBlocking {
    val source = ScriptedImageSource(bytes)
    val model = ChainHandler(emptyList())
    val session = handleOf(hostAdapter(model, png), imageSource = source)

    val bad = HostUserPart.image("img-1", "image/png", 10, "not-a-digest")
    assertFailed("invalid_argument", session.startRun(listOf(bad), null).await())
    assertFailed("invalid_argument", session.startRun(emptyList(), null).await())
    assertEquals(0, source.opens)
    assertEquals(0, model.starts)
    session.close()
  }

  private fun hostAdapter(handler: ModelAdapterHandler, imageInput: HostImageInput?) =
    Adapters.host(handler, "host:images", true, true, emptyList(), imageInput)

  private fun assertFailed(code: String, outcome: RunOutcome) {
    assertEquals(RunOutcomeKind.FAILED, outcome.kind)
    assertEquals(code, outcome.failure?.code, outcome.failure?.message)
  }
}

private enum class Open {
  READER,
  MISSING,
  IO,
}

/**
 * A Swift-style image source over one byte array, written in Kotlin. Each opened reader serves
 * [bytes] in chunks of exactly the requested size; [oversize] answers every read with one byte more
 * than was asked, and [hangReads] never answers a read at all.
 */
private class ScriptedImageSource(
  private val bytes: ByteArray,
  private val open: Open = Open.READER,
  private val oversize: Boolean = false,
  private val hangReads: Boolean = false,
) : ImageSourceHandler {
  var opens = 0
    private set

  var closes = 0
    private set

  /** Every `maxBytes` a reader was asked for, in order. */
  val requested: MutableList<Long> = mutableListOf()

  val token = EmissionToken()
  val readStarted = CompletableDeferred<Unit>()

  override fun startOpen(id: String, completion: ImageOpenCompletion): HostCancelToken? {
    opens++
    when (open) {
      Open.READER -> completion.opened(Reader())
      Open.MISSING -> completion.missing()
      Open.IO -> completion.io("the disk is gone")
    }
    return null
  }

  private inner class Reader : ImageReaderHandler {
    private var position = 0

    override fun startRead(maxBytes: Long, completion: ImageChunkCompletion): HostCancelToken? {
      requested += maxBytes
      readStarted.complete(Unit)
      when {
        hangReads -> return token
        oversize -> completion.chunk(ByteArray(maxBytes.toInt() + 1).toNSData())
        position >= bytes.size -> completion.end()
        else -> {
          val end = minOf(bytes.size, position + maxBytes.toInt())
          completion.chunk(bytes.copyOfRange(position, end).toNSData())
          position = end
        }
      }
      return null
    }

    override fun close() {
      closes++
    }
  }
}

/** A host store that answers at once and keeps the latest state text it was given. */
private class RecordingStore : SessionStoreHandler {
  private var revision = 0L
  var latest: String? = null
    private set

  var loads = 0
    private set

  var writes = 0
    private set

  override fun startLoad(sessionId: String, completion: LoadCompletion): HostCancelToken? {
    loads++
    val state = latest
    if (state == null) completion.missing() else completion.found(revision, state)
    return null
  }

  override fun startCompareAndSet(
    sessionId: String,
    expectedRevision: Long?,
    stateJson: String,
    completion: CasCompletion,
  ): HostCancelToken? {
    writes++
    if ((expectedRevision ?: 0L) != revision) {
      completion.conflict(revision, latest)
    } else {
      revision++
      latest = stateJson
      completion.stored(revision)
    }
    return null
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun ByteArray.toNSData(): NSData =
  if (isEmpty()) NSData()
  else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }

@OptIn(ExperimentalForeignApi::class)
private fun sha256(bytes: ByteArray): String {
  val digest = UByteArray(CC_SHA256_DIGEST_LENGTH)
  bytes.usePinned { input ->
    digest.usePinned { output ->
      CC_SHA256(input.addressOf(0), bytes.size.convert(), output.addressOf(0))
    }
  }
  return digest.joinToString("") { it.toString(16).padStart(2, '0') }
}
