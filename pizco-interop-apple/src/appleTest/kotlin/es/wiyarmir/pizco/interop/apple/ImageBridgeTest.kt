package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.runtime.FailureCodes
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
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
    // The outstanding read's token first, then the reader's close: once each, in that order.
    assertEquals(listOf("cancel", "close"), source.events.all)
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

  @Test
  fun aReaderOpenedAfterTheRunGaveUpIsClosedOnce() = runBlocking {
    val source = ScriptedImageSource(bytes, open = Open.HOLD)
    val model = ChainHandler(emptyList())
    val store = RecordingStore()
    val session = handleOf(hostAdapter(model, png), store = store, imageSource = source)

    val run = session.startRun(listOf(part), null)
    val completion = withTimeout(5_000) { source.held.await() }
    run.cancel()
    assertEquals(RunOutcomeKind.CANCELLED, withTimeout(5_000) { run.await() }.kind)

    // The host answers the open only now: nobody will ever read this reader, so the facade
    // closes it at once.
    completion.opened(source.reader())

    assertEquals(listOf("cancel", "close"), source.events.all)
    assertEquals(1, source.closes)
    assertEquals(0, store.loads)
    assertEquals(0, store.writes)
    assertEquals(0, model.starts)
    session.close()
  }

  @Test
  fun aLateOpenIsCountedAndOnlyAnOpenedReaderIsClosed() = runBlocking {
    val counter = LateCompletionCounter()
    val source = ScriptedImageSource(bytes, open = Open.HOLD)
    val images = HostImageSource(source, counter)

    val open = launch(Dispatchers.Default) { images.open("img-1") }
    val completion = withTimeout(5_000) { source.held.await() }
    open.cancelAndJoin()

    completion.opened(source.reader())
    completion.missing()
    completion.io("late")

    assertEquals(3, counter.value)
    assertEquals(1, source.closes)
    assertEquals(listOf("cancel", "close"), source.events.all)
  }

  @OptIn(ExperimentalAtomicApi::class)
  @Test
  fun onUndeliveredSeesOnlyLateValues() = runBlocking {
    val counter = LateCompletionCounter()
    val undelivered = AtomicLog<Int>()
    val resume = CompletableDeferred<(HostResult<Int>) -> Unit>()

    val call =
      launch(Dispatchers.Default) {
        hostCall<Int>(counter, onUndelivered = { undelivered.add(it) }) {
          resume.complete(it)
          null
        }
      }
    val answer = withTimeout(5_000) { resume.await() }
    call.cancelAndJoin()

    answer(HostResult.Cancelled)
    answer(HostResult.Failure(IllegalStateException("late")))
    answer(HostResult.Value(7))

    assertEquals(listOf(7), undelivered.all)
    assertEquals(3, counter.value)
  }

  @Test
  fun theHttpAdapterRefusesANegativeImageLimit() {
    listOf(
        HostImageInput(listOf("image/png"), -1, 10, 10) to "imageInput.maxImagesPerRequest",
        HostImageInput(listOf("image/png"), 1, -1, 10) to "imageInput.maxBytesPerImage",
        HostImageInput(listOf("image/png"), 1, 10, -1) to "imageInput.maxBytesPerRequest",
      )
      .forEach { (input, field) ->
        val outcome = Adapters.http("http://127.0.0.1:1", "m", null, null, null, input)
        assertNull(outcome.handle, field)
        assertEquals("$field must not be negative, was -1", outcome.error)
      }
    val accepted = Adapters.http("http://127.0.0.1:1", "m", null, null, null, png)
    assertNull(accepted.error)
    assertNotNull(accepted.handle).close()
  }

  @Test
  fun aHostAdapterReadsANegativeImageLimitAsZero() = runBlocking {
    val source = ScriptedImageSource(bytes)
    val model = ChainHandler(emptyList())
    val adapter = hostAdapter(model, HostImageInput(listOf("image/png"), -1, 5_242_880, 20_971_520))
    assertEquals(0, adapter.core.capabilities.imageInput?.maxImagesPerRequest)
    val session = handleOf(adapter, imageSource = source)

    val outcome = session.startRun(listOf(HostUserPart.text("look"), part), null).await()

    assertFailed(FailureCodes.IMAGE_LIMIT_EXCEEDED, outcome)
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
  /** Keeps the completion for the test to answer later, and hands back a token. */
  HOLD,
}

/** An append-only log several threads may write: a copy-on-write list behind an atomic. */
@OptIn(ExperimentalAtomicApi::class)
private class AtomicLog<T> {
  private val items = AtomicReference<List<T>>(emptyList())

  fun add(item: T) {
    while (true) {
      val current = items.load()
      if (items.compareAndSet(current, current + item)) return
    }
  }

  val all: List<T>
    get() = items.load()
}

/** A token that writes `"cancel"` into [events] each time it is cancelled. */
private class LoggingToken(private val events: AtomicLog<String>) : HostCancelToken {
  override fun cancel() {
    events.add("cancel")
  }
}

/**
 * A Swift-style image source over one byte array, written in Kotlin. Each opened reader serves
 * [bytes] in chunks of exactly the requested size; [oversize] answers every read with one byte more
 * than was asked, and [hangReads] never answers a read at all. Every counter is atomic: the facade
 * calls in from the session's dispatcher, and a late completion from the test thread.
 */
@OptIn(ExperimentalAtomicApi::class)
private class ScriptedImageSource(
  private val bytes: ByteArray,
  private val open: Open = Open.READER,
  private val oversize: Boolean = false,
  private val hangReads: Boolean = false,
) : ImageSourceHandler {
  private val openCount = AtomicInt(0)
  private val closeCount = AtomicInt(0)
  private val reads = AtomicLog<Long>()

  /** `"cancel"` for every token cancellation and `"close"` for every reader close, in order. */
  val events = AtomicLog<String>()

  val opens: Int
    get() = openCount.load()

  val closes: Int
    get() = closeCount.load()

  /** Every `maxBytes` a reader was asked for, in order. */
  val requested: List<Long>
    get() = reads.all

  val readStarted = CompletableDeferred<Unit>()

  /** The completion of the first [Open.HOLD] open. */
  val held = CompletableDeferred<ImageOpenCompletion>()

  fun reader(): ImageReaderHandler = Reader()

  override fun startOpen(id: String, completion: ImageOpenCompletion): HostCancelToken? {
    openCount.addAndFetch(1)
    when (open) {
      Open.READER -> completion.opened(Reader())
      Open.MISSING -> completion.missing()
      Open.IO -> completion.io("the disk is gone")
      Open.HOLD -> {
        held.complete(completion)
        return LoggingToken(events)
      }
    }
    return null
  }

  private inner class Reader : ImageReaderHandler {
    private val position = AtomicInt(0)

    override fun startRead(maxBytes: Long, completion: ImageChunkCompletion): HostCancelToken? {
      reads.add(maxBytes)
      readStarted.complete(Unit)
      val from = position.load()
      when {
        hangReads -> return LoggingToken(events)
        oversize -> completion.chunk(ByteArray(maxBytes.toInt() + 1).toNSData())
        from >= bytes.size -> completion.end()
        else -> {
          val end = minOf(bytes.size, from + maxBytes.toInt())
          position.store(end)
          completion.chunk(bytes.copyOfRange(from, end).toNSData())
        }
      }
      return null
    }

    override fun close() {
      closeCount.addAndFetch(1)
      events.add("close")
    }
  }
}

/** A host store that answers at once and keeps the latest state text it was given. */
@OptIn(ExperimentalAtomicApi::class)
private class RecordingStore : SessionStoreHandler {
  private val revision = AtomicLong(0L)
  private val state = AtomicReference<String?>(null)
  private val loadCount = AtomicInt(0)
  private val writeCount = AtomicInt(0)

  val latest: String?
    get() = state.load()

  val loads: Int
    get() = loadCount.load()

  val writes: Int
    get() = writeCount.load()

  override fun startLoad(sessionId: String, completion: LoadCompletion): HostCancelToken? {
    loadCount.addAndFetch(1)
    val current = state.load()
    if (current == null) completion.missing() else completion.found(revision.load(), current)
    return null
  }

  override fun startCompareAndSet(
    sessionId: String,
    expectedRevision: Long?,
    stateJson: String,
    completion: CasCompletion,
  ): HostCancelToken? {
    writeCount.addAndFetch(1)
    val expected = expectedRevision ?: 0L
    if (revision.compareAndSet(expected, expected + 1)) {
      state.store(stateJson)
      completion.stored(expected + 1)
    } else {
      completion.conflict(revision.load(), state.load())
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
