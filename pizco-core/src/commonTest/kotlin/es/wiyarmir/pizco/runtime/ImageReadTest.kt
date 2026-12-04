package es.wiyarmir.pizco.runtime

import arrow.core.Either
import es.wiyarmir.pizco.ImageLimits
import es.wiyarmir.pizco.ImageReader
import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.ImageSource
import es.wiyarmir.pizco.model.ImageInput
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

/** Bounded reading (P-11) and its failure mapping (P-9), one image at a time. */
class ImageReadTest {

  /**
   * A reader whose [read] is scripted by [onRead] (given the requested `maxBytes`, returning the
   * count to report). It records every requested `maxBytes` and counts [close].
   */
  private class FakeReader(
    private val onRead: suspend (buffer: ByteArray, offset: Int, maxBytes: Int) -> Int
  ) : ImageReader {
    val requested = mutableListOf<Int>()
    var closes = 0

    override suspend fun read(buffer: ByteArray, offset: Int, maxBytes: Int): Int {
      requested += maxBytes
      return onRead(buffer, offset, maxBytes)
    }

    override suspend fun close() {
      closes += 1
    }
  }

  private class FakeSource(private val reader: ImageReader?) : ImageSource {
    var opens = 0

    override suspend fun open(id: String): ImageReader? {
      opens += 1
      return reader
    }
  }

  /** A reader serving [bytes] in chunks of at most `maxBytes`, then -1. */
  private fun serving(bytes: ByteArray): FakeReader {
    var position = 0
    return FakeReader { buffer, offset, maxBytes ->
      if (position == bytes.size) -1
      else {
        val n = minOf(maxBytes, bytes.size - position)
        bytes.copyInto(buffer, offset, position, position + n)
        position += n
        n
      }
    }
  }

  private fun pattern(size: Int) = ByteArray(size) { (it % 251).toByte() }

  private fun ref(byteCount: Long, sha256: String = ZERO_DIGEST) =
    ImageRef("img", "image/png", byteCount, sha256)

  private val defaults = ImageLimits().effective(CORE_DEFAULT_INPUT)!!

  private fun codeOf(result: Either<RunFailure, ByteArray>): String? = result.leftOrNull()?.code

  @Test
  fun anEndlessSourceIsCutJustPastTheDeclaredSize() = runTest {
    val reader = FakeReader { _, _, maxBytes -> maxBytes }
    val result = readImage(FakeSource(reader), ref(3_000), defaults)
    assertEquals(FailureCodes.IMAGE_DIGEST_MISMATCH, codeOf(result))
    assertEquals(3_001, reader.requested.sum())
    assertTrue(reader.requested.all { it in 1..65_536 }, "requested ${reader.requested}")
    assertEquals(1, reader.closes)
  }

  @Test
  fun aLargeImageIsReadInBoundedChunks() = runTest {
    val bytes = pattern(200_000)
    val reader = serving(bytes)
    val result = readImage(FakeSource(reader), ref(200_000, PATTERN_200K_SHA256), defaults)
    assertContentEquals(bytes, result.getOrNull())
    assertTrue(reader.requested.all { it in 1..65_536 }, "requested ${reader.requested}")
    assertEquals(1, reader.closes)
  }

  @Test
  fun observedBytesPastTheCeilingAreLimitExceeded() = runTest {
    val limits = ImageLimits(maxBytesPerImage = 1_000).effective(CORE_DEFAULT_INPUT)!!
    val reader = FakeReader { _, _, maxBytes -> maxBytes }
    val result = readImage(FakeSource(reader), ref(1_000), limits)
    assertEquals(FailureCodes.IMAGE_LIMIT_EXCEEDED, codeOf(result))
    assertEquals(1_001, reader.requested.sum())
    assertEquals(1, reader.closes)
  }

  @Test
  fun earlyEndIsDigestMismatch() = runTest {
    val reader = serving(pattern(10))
    val result = readImage(FakeSource(reader), ref(20, PATTERN_20_SHA256), defaults)
    assertEquals(FailureCodes.IMAGE_DIGEST_MISMATCH, codeOf(result))
    assertEquals(1, reader.closes)
  }

  @Test
  fun aWrongDigestIsDigestMismatch() = runTest {
    val reader = serving(pattern(20))
    val result = readImage(FakeSource(reader), ref(20), defaults)
    assertEquals(FailureCodes.IMAGE_DIGEST_MISMATCH, codeOf(result))
    assertEquals(1, reader.closes)
  }

  @Test
  fun aReaderReturningMoreThanRequestedIsUnavailable() = runTest {
    val reader = FakeReader { _, _, maxBytes -> maxBytes + 1 }
    assertEquals(
      FailureCodes.IMAGE_UNAVAILABLE,
      codeOf(readImage(FakeSource(reader), ref(20), defaults)),
    )
    assertEquals(1, reader.closes)
  }

  @Test
  fun zeroReturnIsUnavailable() = runTest {
    val zero = FakeReader { _, _, _ -> 0 }
    assertEquals(
      FailureCodes.IMAGE_UNAVAILABLE,
      codeOf(readImage(FakeSource(zero), ref(20), defaults)),
    )
    assertEquals(1, zero.closes)
    val belowEnd = FakeReader { _, _, _ -> -2 }
    assertEquals(
      FailureCodes.IMAGE_UNAVAILABLE,
      codeOf(readImage(FakeSource(belowEnd), ref(20), defaults)),
    )
    assertEquals(1, belowEnd.closes)
  }

  @Test
  fun throwingReadIsUnavailable() = runTest {
    val reader = FakeReader { _, _, _ -> throw IllegalStateException("disk gone") }
    val result = readImage(FakeSource(reader), ref(20), defaults)
    assertEquals(FailureCodes.IMAGE_UNAVAILABLE, codeOf(result))
    assertEquals("disk gone", result.leftOrNull()?.cause?.message)
    assertEquals(1, reader.closes)
  }

  @Test
  fun throwingCloseAfterAGoodReadIsUnavailable() = runTest {
    val bytes = pattern(20)
    val inner = serving(bytes)
    var closes = 0
    val reader =
      object : ImageReader {
        override suspend fun read(buffer: ByteArray, offset: Int, maxBytes: Int): Int =
          inner.read(buffer, offset, maxBytes)

        override suspend fun close() {
          closes += 1
          throw IllegalStateException("close failed")
        }
      }
    val result = readImage(FakeSource(reader), ref(20, PATTERN_20_SHA256), defaults)
    assertEquals(FailureCodes.IMAGE_UNAVAILABLE, codeOf(result))
    assertEquals(1, closes)
  }

  @Test
  fun throwingCloseAfterAFailedReadKeepsTheReadFailure() = runTest {
    val inner = serving(pattern(20))
    var closes = 0
    val reader =
      object : ImageReader {
        override suspend fun read(buffer: ByteArray, offset: Int, maxBytes: Int): Int =
          inner.read(buffer, offset, maxBytes)

        override suspend fun close() {
          closes += 1
          throw IllegalStateException("close failed")
        }
      }
    val result = readImage(FakeSource(reader), ref(20), defaults)
    assertEquals(FailureCodes.IMAGE_DIGEST_MISMATCH, codeOf(result))
    assertEquals(1, closes)
  }

  @Test
  fun throwingOpenIsUnavailable() = runTest {
    val source = ImageSource { throw IllegalStateException("no such volume") }
    val result = readImage(source, ref(20), defaults)
    assertEquals(FailureCodes.IMAGE_UNAVAILABLE, codeOf(result))
    assertEquals("no such volume", result.leftOrNull()?.cause?.message)
  }

  @Test
  fun nullReaderAndMissingSourceAreUnavailable() = runTest {
    val source = FakeSource(null)
    assertEquals(FailureCodes.IMAGE_UNAVAILABLE, codeOf(readImage(source, ref(20), defaults)))
    assertEquals(1, source.opens)
    assertEquals(FailureCodes.IMAGE_UNAVAILABLE, codeOf(readImage(null, ref(20), defaults)))
  }

  @Test
  fun cancellationPropagatesAndCloses() = runTest {
    var reading = false
    val reader = FakeReader { _, _, _ ->
      reading = true
      awaitCancellation()
    }
    val job =
      async(start = CoroutineStart.UNDISPATCHED) {
        readImage(FakeSource(reader), ref(20), defaults)
      }
    while (!reading) yield()
    job.cancel()
    val thrown = runCatching { job.await() }.exceptionOrNull()
    assertTrue(thrown is CancellationException, "expected cancellation, got $thrown")
    assertEquals(1, reader.closes)
  }

  @Test
  fun declaredOversizeNeverOpens() = runTest {
    val source = FakeSource(serving(pattern(20)))
    val result = readImage(source, ref(5_242_881), defaults)
    assertEquals(FailureCodes.IMAGE_LIMIT_EXCEEDED, codeOf(result))
    assertEquals(0, source.opens)
  }

  @Test
  fun effectiveLimitsTakeTheTighterOfCoreAndAdapter() {
    val adapter =
      ImageInput(
        mediaTypes = setOf("image/png", "image/gif"),
        maxImagesPerRequest = 2,
        maxBytesPerImage = 1_000,
        maxBytesPerRequest = 30_000_000,
      )
    val effective = ImageLimits(maxImagesPerMessage = 3).effective(adapter)!!
    assertEquals(setOf("image/png"), effective.mediaTypes)
    assertEquals(3, effective.maxImagesPerMessage)
    assertEquals(1_000, effective.maxBytesPerImage)
    assertEquals(2, effective.maxImagesPerRequest)
    assertEquals(20_971_520, effective.maxBytesPerRequest)
    assertEquals(null, ImageLimits().effective(null))
  }

  @Test
  fun imageInputRejectsNegativeLimits() {
    val types = ImageLimits.DEFAULT_MEDIA_TYPES
    assertFailsWith<IllegalArgumentException> { ImageInput(types, -1, 1, 1) }
    assertFailsWith<IllegalArgumentException> { ImageInput(types, 1, -1, 1) }
    assertFailsWith<IllegalArgumentException> { ImageInput(types, 1, 1, -1) }
    ImageInput(types, 0, 0, 0)
  }

  private companion object {
    val CORE_DEFAULT_INPUT =
      ImageInput(
        mediaTypes = ImageLimits.DEFAULT_MEDIA_TYPES,
        maxImagesPerRequest = 8,
        maxBytesPerImage = 5_242_880,
        maxBytesPerRequest = 20_971_520,
      )
    const val ZERO_DIGEST = "0000000000000000000000000000000000000000000000000000000000000000"
    const val PATTERN_20_SHA256 = "e7aebf577f60412f0312d442c70a1fa6148c090bf5bab404caec29482ae779e8"
    const val PATTERN_200K_SHA256 =
      "e24bc62381f1224fbbb74688663f8f9743b9680b193edd666835e97b06e730eb"
  }
}
