package es.wiyarmir.pizco.testing

import arrow.core.raise.either
import es.wiyarmir.pizco.ImageLimits
import es.wiyarmir.pizco.ImageReader
import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.ImageSource
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.model.ImageInput
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.RunState
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStateCodec
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

/**
 * Send-time image validation (P-8, P-9, P-11): every rejection happens before any store access, so
 * it leaves no load, no compare-and-set, no event and no model call behind.
 */
class ImageSendTest {
  private val id = SessionId("images")

  /**
   * Serves [images] by id in chunks of at most the requested size. [opens], [closes] and [reads]
   * (readers drained to their end) count what core did; with [stallAfterFirstChunk] every reader
   * suspends until cancelled once it has served one chunk.
   */
  private class CountingSource(
    private val images: Map<String, ByteArray>,
    private val stallAfterFirstChunk: Boolean = false,
  ) : ImageSource {
    var opens = 0
    var closes = 0
    var reads = 0
    var stalled = false

    override suspend fun open(id: String): ImageReader? {
      opens += 1
      val bytes = images[id] ?: return null
      return object : ImageReader {
        private var position = 0

        override suspend fun read(buffer: ByteArray, offset: Int, maxBytes: Int): Int {
          if (stallAfterFirstChunk && position > 0) {
            stalled = true
            awaitCancellation()
          }
          if (position == bytes.size) {
            reads += 1
            return -1
          }
          val n = minOf(maxBytes, bytes.size - position)
          bytes.copyInto(buffer, offset, position, position + n)
          position += n
          return n
        }

        override suspend fun close() {
          closes += 1
        }
      }
    }
  }

  private fun adapter(
    vararg steps: ScriptedStep,
    imageInput: ImageInput? = CORE_DEFAULT_INPUT,
  ): ScriptedModelAdapter =
    ScriptedModelAdapter(
      steps.toList(),
      capabilities =
        ModelCapabilities(structuredActions = true, streaming = true, imageInput = imageInput),
    )

  private fun config(
    adapter: ScriptedModelAdapter,
    store: CountingStore,
    source: ImageSource?,
    limits: ImageLimits = ImageLimits(),
    cap: Int = 200,
  ): SessionConfig =
    SessionConfig(
      adapter = adapter,
      tools = ToolRegistry.build {},
      instructions = "describe images",
      store = store,
      budgets = Budgets(maxTurns = 4, maxToolCalls = 4),
      maxTranscriptMessages = cap,
      imageSource = source,
      imageLimits = limits,
    )

  private suspend fun seeded(state: SessionState? = seed()): CountingStore {
    val inner = InMemorySessionStore()
    if (state != null) either { inner.compareAndSet(id, null, state) }
    return CountingStore(inner)
  }

  private fun seed(): SessionState =
    SessionState(
      sessionId = id,
      modelId = "scripted",
      transcript = listOf(Message.User("earlier"), Message.Assistant("noted")),
    )

  private fun image(
    imageId: String = "small",
    mediaType: String = "image/png",
    byteCount: Long = SMALL.size.toLong(),
    sha256: String = SMALL_SHA256,
  ) = UserPart.Image(ImageRef(imageId, mediaType, byteCount, sha256))

  /**
   * Sends [parts] and asserts a rejection with [code] that touched nothing: no model call, no store
   * load, no compare-and-set, no event, and a durable record equal (revision and encoding) to the
   * one before.
   */
  private suspend fun assertRejected(
    parts: List<UserPart>,
    code: String,
    source: ImageSource?,
    adapter: ScriptedModelAdapter = adapter(ScriptedModelAdapter.text("unused")),
    limits: ImageLimits = ImageLimits(),
    seededStore: CountingStore? = null,
    cap: Int = 200,
  ) {
    val store = seededStore ?: seeded()
    val before = store.durable(id)
    val recorder = EventRecorder()
    val session = Session(id, config(adapter, store, source, limits, cap))

    val result = session.send(parts, recorder)

    val failed = assertIs<RunResult.Failed>(result)
    assertEquals(code, failed.failure.code)
    assertEquals(BudgetUsage(), failed.usage)
    assertEquals(0, adapter.requests.size, "model called")
    assertEquals(0, store.loadCount, "store loaded")
    assertEquals(0, store.casCalls, "store written")
    assertTrue(recorder.events.isEmpty(), "events ${recorder.events}")
    val after = store.durable(id)
    assertEquals(before?.revision, after?.revision)
    assertEquals(
      before?.value?.let(SessionStateCodec::encodeToString),
      after?.value?.let(SessionStateCodec::encodeToString),
    )
    assertNull(session.snapshots.value)
  }

  private fun sourceOfSmall() = CountingSource(mapOf("small" to SMALL))

  @Test
  fun fiveImagesInOneMessageExceedTheLimit() = runTest {
    val source = sourceOfSmall()
    assertRejected(List(5) { image() }, FailureCodes.IMAGE_LIMIT_EXCEEDED, source)
    assertEquals(0, source.opens)
  }

  @Test
  fun aDeclaredOversizeImageExceedsTheLimit() = runTest {
    val source = sourceOfSmall()
    assertRejected(
      listOf(UserPart.Text("big"), image(byteCount = 5_242_881)),
      FailureCodes.IMAGE_LIMIT_EXCEEDED,
      source,
    )
    assertEquals(0, source.opens)
  }

  @Test
  fun gifIsUnsupported() = runTest {
    val source = sourceOfSmall()
    assertRejected(listOf(image(mediaType = "image/gif")), FailureCodes.UNSUPPORTED_INPUT, source)
    assertEquals(0, source.opens)
  }

  @Test
  fun mediaTypesAreCaseSensitive() = runTest {
    val source = sourceOfSmall()
    assertRejected(listOf(image(mediaType = "image/PNG")), FailureCodes.UNSUPPORTED_INPUT, source)
    assertEquals(0, source.opens)
  }

  @Test
  fun aDigestMismatchIsRejected() = runTest {
    val source = sourceOfSmall()
    assertRejected(
      listOf(image(sha256 = "0".repeat(64))),
      FailureCodes.IMAGE_DIGEST_MISMATCH,
      source,
    )
    assertEquals(1, source.opens)
    assertEquals(1, source.closes)
  }

  @Test
  fun aMissingImageIsUnavailable() = runTest {
    val source = sourceOfSmall()
    assertRejected(listOf(image(imageId = "gone")), FailureCodes.IMAGE_UNAVAILABLE, source)
    assertEquals(1, source.opens)
  }

  @Test
  fun noImageSourceIsUnavailable() = runTest {
    assertRejected(listOf(image()), FailureCodes.IMAGE_UNAVAILABLE, source = null)
  }

  @Test
  fun rejectionOnANeverOpenedSessionCreatesNothing() = runTest {
    val store = seeded(state = null)
    assertRejected(
      listOf(image()),
      FailureCodes.IMAGE_UNAVAILABLE,
      source = null,
      seededStore = store,
    )
    assertNull(store.durable(id))
  }

  @Test
  fun rejectionDoesNotNormaliseADanglingRun() = runTest {
    val crashed =
      seed()
        .copy(
          transcript =
            (0 until 3).flatMap { listOf(Message.User("q$it"), Message.Assistant("a$it")) },
          activeRun =
            RunState(
              runId = RunId("crashed"),
              phase = RunPhase.GENERATING,
              budgets = Budgets(),
              usage = BudgetUsage(),
              turn = 1,
            ),
        )
    val store = seeded(crashed)
    assertRejected(
      listOf(image(sha256 = "0".repeat(64))),
      FailureCodes.IMAGE_DIGEST_MISMATCH,
      sourceOfSmall(),
      seededStore = store,
      cap = 4,
    )
    val stored = assertNotNull(store.durable(id)).value
    assertEquals(RunId("crashed"), stored.activeRun?.runId)
    assertEquals(6, stored.transcript.size)
    assertEquals(0, stored.droppedMessages)
  }

  @Test
  fun boundariesAreInclusive() = runTest {
    val big = ByteArray(5_242_880) { (it % 251).toByte() }
    val source = CountingSource((0 until 4).associate { "b$it" to big })
    val adapter = adapter(ScriptedModelAdapter.text("four images"))
    val store = seeded()
    val session = Session(id, config(adapter, store, source))
    fun bigImage(n: Int) = image(imageId = "b$n", byteCount = 5_242_880, sha256 = BIG_SHA256)
    val parts =
      listOf(
        UserPart.Text("first two"),
        bigImage(0),
        bigImage(1),
        UserPart.Text("then two more"),
        bigImage(2),
        bigImage(3),
      )

    val result = session.send(parts)

    assertIs<RunResult.Completed>(result)
    assertEquals(1, adapter.requests.size)
    // Four at send, four at request build.
    assertEquals(8, source.reads)
    assertEquals(8, source.closes)
    val transcript = assertNotNull(store.durable(id)).value.transcript
    assertEquals(parts, transcript.filterIsInstance<Message.User>().last().content)
  }

  @Test
  fun limitsConfigurableDownwardOnly() = runTest {
    assertFailsWith<IllegalArgumentException> { ImageLimits(maxImagesPerMessage = 5) }
    assertFailsWith<IllegalArgumentException> { ImageLimits(maxBytesPerImage = 5_242_881) }
    assertFailsWith<IllegalArgumentException> { ImageLimits(mediaTypes = setOf("image/gif")) }
    val source = sourceOfSmall()
    assertRejected(
      listOf(image(), image()),
      FailureCodes.IMAGE_LIMIT_EXCEEDED,
      source,
      limits = ImageLimits(maxImagesPerMessage = 1),
    )
    assertEquals(0, source.opens)
  }

  @Test
  fun anAdapterWithoutImageInputRejectsAtSend() = runTest {
    val source = sourceOfSmall()
    assertRejected(
      listOf(image()),
      FailureCodes.UNSUPPORTED_INPUT,
      source,
      adapter = adapter(ScriptedModelAdapter.text("unused"), imageInput = null),
    )
    assertEquals(0, source.opens)
  }

  @Test
  fun aMessageOverTheAdapterPerRequestCountNeverReads() = runTest {
    val source = sourceOfSmall()
    assertRejected(
      listOf(image(), image()),
      FailureCodes.IMAGE_LIMIT_EXCEEDED,
      source,
      adapter =
        adapter(
          ScriptedModelAdapter.text("unused"),
          imageInput = CORE_DEFAULT_INPUT.copy(maxImagesPerRequest = 1),
        ),
    )
    assertEquals(0, source.opens)
    assertEquals(0, source.reads)
  }

  @Test
  fun aMessageOverTheAdapterPerRequestBytesNeverReads() = runTest {
    val source = sourceOfSmall()
    // Two 16-byte images, each within the per-image limit, together 32 > 31 bytes.
    assertRejected(
      listOf(image(), image()),
      FailureCodes.IMAGE_LIMIT_EXCEEDED,
      source,
      adapter =
        adapter(
          ScriptedModelAdapter.text("unused"),
          imageInput = CORE_DEFAULT_INPUT.copy(maxBytesPerImage = 16, maxBytesPerRequest = 31),
        ),
    )
    assertEquals(0, source.opens)
    assertEquals(0, source.reads)
  }

  @Test
  fun anUnsupportedMediaTypeIsReportedBeforeTheCount() = runTest {
    val source = sourceOfSmall()
    assertRejected(
      List(4) { image() } + image(mediaType = "image/gif"),
      FailureCodes.UNSUPPORTED_INPUT,
      source,
    )
    assertEquals(0, source.opens)
  }

  @Test
  fun theFirstImageThatFailsToReadWins() = runTest {
    val source = sourceOfSmall()
    assertRejected(
      listOf(image(sha256 = "0".repeat(64)), image(imageId = "gone")),
      FailureCodes.IMAGE_DIGEST_MISMATCH,
      source,
    )
    assertEquals(1, source.opens)
    val reversed = sourceOfSmall()
    assertRejected(
      listOf(image(imageId = "gone"), image(sha256 = "0".repeat(64))),
      FailureCodes.IMAGE_UNAVAILABLE,
      reversed,
    )
    assertEquals(1, reversed.opens)
  }

  @Test
  fun cancellingWhileReadingLeavesNoTrace() = runTest {
    val source = CountingSource(mapOf("small" to SMALL), stallAfterFirstChunk = true)
    val adapter = adapter(ScriptedModelAdapter.text("hello"))
    val store = seeded()
    val before = store.durable(id)
    val session = Session(id, config(adapter, store, source))

    val job = launch { session.send(listOf(image())) }
    while (!source.stalled) yield()
    job.cancel()
    job.join()

    assertTrue(job.isCancelled)
    assertEquals(0, store.loadCount)
    assertEquals(0, store.casCalls)
    assertEquals(0, adapter.requests.size)
    assertEquals(1, source.closes)
    assertEquals(before, store.durable(id))

    assertIs<RunResult.Completed>(session.send("hi"))
    assertEquals(1, adapter.requests.size)
    assertEquals(
      Message.User("hi"),
      assertNotNull(store.durable(id)).value.transcript.filterIsInstance<Message.User>().last(),
    )
  }

  @Test
  fun sendTextIsUnchanged() = runTest {
    val source = sourceOfSmall()
    val withImages = seeded()
    Session(id, config(adapter(ScriptedModelAdapter.text("hello")), withImages, source))
      .send("hi")
      .let { assertIs<RunResult.Completed>(it) }
    val without = seeded()
    Session(
        id,
        SessionConfig(
          adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("hello"))),
          tools = ToolRegistry.build {},
          instructions = "describe images",
          store = without,
          budgets = Budgets(maxTurns = 4, maxToolCalls = 4),
        ),
      )
      .send("hi")
      .let { assertIs<RunResult.Completed>(it) }

    val transcript = assertNotNull(withImages.durable(id)).value.transcript
    assertEquals(assertNotNull(without.durable(id)).value.transcript, transcript)
    assertEquals(Message.User("hi"), transcript.filterIsInstance<Message.User>().last())
    assertEquals(0, source.opens)
  }

  private companion object {
    val CORE_DEFAULT_INPUT =
      ImageInput(
        mediaTypes = ImageLimits.DEFAULT_MEDIA_TYPES,
        maxImagesPerRequest = 8,
        maxBytesPerImage = 5_242_880,
        maxBytesPerRequest = 20_971_520,
      )

    /** `ByteArray(n) { (it % 251).toByte() }` for n = 16, and its SHA-256. */
    val SMALL = ByteArray(16) { (it % 251).toByte() }
    const val SMALL_SHA256 = "be45cb2605bf36bebde684841a28f0fd43c69850a3dce5fedba69928ee3a8991"

    /** SHA-256 of `ByteArray(5_242_880) { (it % 251).toByte() }`. */
    const val BIG_SHA256 = "16b632f11cf950dda67dc4c184a3f9e0aa1ffa4c18927bb8977e7da97ca25bca"
  }
}
