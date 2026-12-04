package es.wiyarmir.pizco.interop.apple

import arrow.core.Either
import arrow.core.raise.catch
import arrow.core.raise.either
import arrow.core.raise.ensure
import es.wiyarmir.pizco.ImageReader as CoreImageReader
import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.ImageSource as CoreImageSource
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.model.ImageInput
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.posix.memcpy

/**
 * One ordered part of a user message a host sends with `SessionHandle.startRun(parts, sink)`: text,
 * or a reference to an image the host's [ImageSourceHandler] holds.
 *
 * The reference is checked when the run starts, not here: an image part whose [image] arguments
 * core would refuse (a blank id, a non-positive size, a digest that is not 64 lowercase hex
 * characters) fails that run as `invalid_argument`, and nothing throws into Swift.
 */
public class HostUserPart private constructor(internal val spec: Spec) {
  internal sealed interface Spec {
    class Text(val text: String) : Spec

    class Image(val id: String, val mediaType: String, val byteCount: Long, val sha256: String) :
      Spec
  }

  public companion object {
    public fun text(text: String): HostUserPart = HostUserPart(Spec.Text(text))

    /**
     * [byteCount] is the size of the compressed file and [sha256] its lowercase hex SHA-256: core
     * checks both against the bytes it reads.
     */
    public fun image(id: String, mediaType: String, byteCount: Long, sha256: String): HostUserPart =
      HostUserPart(Spec.Image(id, mediaType, byteCount, sha256))
  }
}

/**
 * What a model adapter accepts as image input. Core intersects it with its own limits (media types
 * intersected, every other limit the smaller of the two), so these can only narrow. A negative
 * limit is invalid: `Adapters.http` refuses it as an [AdapterOutcome] error; `Adapters.host`, which
 * has no error channel, reads it as 0, so every image sent through it fails `image_limit_exceeded`
 * (R-492).
 */
public class HostImageInput(
  public val mediaTypes: List<String>,
  public val maxImagesPerRequest: Int,
  public val maxBytesPerImage: Long,
  public val maxBytesPerRequest: Long,
)

/** Why core would refuse these limits, or null when it would accept them. */
internal fun HostImageInput.invalidReason(): String? =
  when {
    maxImagesPerRequest < 0 ->
      "imageInput.maxImagesPerRequest must not be negative, was $maxImagesPerRequest"
    maxBytesPerImage < 0 ->
      "imageInput.maxBytesPerImage must not be negative, was $maxBytesPerImage"
    maxBytesPerRequest < 0 ->
      "imageInput.maxBytesPerRequest must not be negative, was $maxBytesPerRequest"
    else -> null
  }

/** Core's [ImageInput]; a negative limit becomes 0 (only `Adapters.host` can reach that, R-492). */
internal fun HostImageInput.toCore(): ImageInput =
  ImageInput(
    mediaTypes = mediaTypes.toSet(),
    maxImagesPerRequest = maxImagesPerRequest.coerceAtLeast(0),
    maxBytesPerImage = maxBytesPerImage.coerceAtLeast(0),
    maxBytesPerRequest = maxBytesPerRequest.coerceAtLeast(0),
  )

/** How a host finishes one [ImageSourceHandler.startOpen]. Exactly one method decides the call. */
public interface ImageOpenCompletion {
  /**
   * The image is open. The facade owns [reader] from here and calls [ImageReaderHandler.close]
   * exactly once, also when the open is answered after the run gave up on it.
   */
  public fun opened(reader: ImageReaderHandler)

  /** The host no longer holds the image: the run fails `image_unavailable`. */
  public fun missing()

  /** The image could not be opened: the run fails `image_unavailable` with [message]. */
  public fun io(message: String)

  /** The host abandoned the call: the caller sees a genuine cancellation. */
  public fun cancelled()
}

/** How a host finishes one [ImageReaderHandler.startRead]. Exactly one method decides the call. */
public interface ImageChunkCompletion {
  /**
   * The next bytes of the image: at least one, and at most the `maxBytes` that read asked for. More
   * than that breaks the reader contract: nothing is copied and the run fails `image_unavailable`.
   */
  public fun chunk(data: NSData)

  /** The image has no more bytes. */
  public fun end()

  public fun io(message: String)

  public fun cancelled()
}

/**
 * Where the facade reads image bytes, implemented by the host (P-13). Core decides every read size;
 * the host only answers. Each method is start / completion / cancel token, like the store's: the
 * returned token is cancelled when the run no longer wants the answer.
 */
public interface ImageSourceHandler {
  public fun startOpen(id: String, completion: ImageOpenCompletion): HostCancelToken?
}

/** One open image. */
public interface ImageReaderHandler {
  /**
   * Reads at most [maxBytes] (at most 65 536) bytes of the image. One read is outstanding at most.
   */
  public fun startRead(maxBytes: Long, completion: ImageChunkCompletion): HostCancelToken?

  /**
   * Releases the reader. Called exactly once per opened reader, and never while a read is
   * outstanding, except after that read's token was cancelled: then `close()` may arrive before the
   * host has finished unwinding the read.
   */
  public fun close()
}

/** An image the host reported it could not read, or a reader that broke its contract. */
internal class HostImageException(message: String) : Exception(message)

/** What an [ImageOpenCompletion] decided. */
private sealed interface HostOpenOutcome {
  class Opened(val reader: ImageReaderHandler) : HostOpenOutcome

  data object Missing : HostOpenOutcome

  class Io(val message: String) : HostOpenOutcome
}

/** What an [ImageChunkCompletion] decided. */
private sealed interface HostChunkOutcome {
  class Chunk(val bytes: ByteArray) : HostChunkOutcome

  class Oversized(val size: Long) : HostChunkOutcome

  data object End : HostChunkOutcome

  class Io(val message: String) : HostChunkOutcome
}

/**
 * Core's [CoreImageSource] over a Swift [ImageSourceHandler]. An opened reader nobody will see —
 * the open was answered after the run cancelled it — is closed at once, so every opened reader is
 * closed exactly once whoever wins the race.
 */
internal class HostImageSource(
  private val handler: ImageSourceHandler,
  private val lateCompletions: LateCompletionCounter,
) : CoreImageSource {
  override suspend fun open(id: String): CoreImageReader? {
    val outcome =
      hostCall<HostOpenOutcome>(
        lateCompletions,
        onUndelivered = { (it as? HostOpenOutcome.Opened)?.reader?.close() },
      ) { resume ->
        handler.startOpen(id, HostOpenCompletion(resume))
      }
    return when (outcome) {
      is HostOpenOutcome.Opened -> HostImageReader(outcome.reader, lateCompletions)
      HostOpenOutcome.Missing -> null
      is HostOpenOutcome.Io -> throw HostImageException(outcome.message)
    }
  }
}

/**
 * Core's [CoreImageReader] over a Swift [ImageReaderHandler]: each core `read` is one
 * [ImageReaderHandler.startRead] for exactly core's `maxBytes`. The chunk is copied into core's
 * buffer on core's coroutine, after the call is decided, never from the host's thread.
 */
internal class HostImageReader(
  private val handler: ImageReaderHandler,
  private val lateCompletions: LateCompletionCounter,
) : CoreImageReader {
  override suspend fun read(buffer: ByteArray, offset: Int, maxBytes: Int): Int {
    val outcome =
      hostCall<HostChunkOutcome>(lateCompletions) { resume ->
        handler.startRead(maxBytes.toLong(), HostChunkCompletion(resume, maxBytes))
      }
    return when (outcome) {
      is HostChunkOutcome.Chunk -> {
        outcome.bytes.copyInto(buffer, offset)
        outcome.bytes.size
      }
      is HostChunkOutcome.Oversized ->
        throw HostImageException(
          "the reader returned ${outcome.size} bytes for a read of $maxBytes"
        )
      HostChunkOutcome.End -> -1
      is HostChunkOutcome.Io -> throw HostImageException(outcome.message)
    }
  }

  override suspend fun close() {
    handler.close()
  }
}

private class HostOpenCompletion(private val resume: (HostResult<HostOpenOutcome>) -> Unit) :
  ImageOpenCompletion {
  override fun opened(reader: ImageReaderHandler) {
    resume(HostResult.Value(HostOpenOutcome.Opened(reader)))
  }

  override fun missing() {
    resume(HostResult.Value(HostOpenOutcome.Missing))
  }

  override fun io(message: String) {
    resume(HostResult.Value(HostOpenOutcome.Io(message)))
  }

  override fun cancelled() {
    resume(HostResult.Cancelled)
  }
}

private class HostChunkCompletion(
  private val resume: (HostResult<HostChunkOutcome>) -> Unit,
  private val maxBytes: Int,
) : ImageChunkCompletion {
  override fun chunk(data: NSData) {
    val size = data.length.toLong()
    // Checked before anything is copied: an oversized chunk is a contract violation, not data.
    resume(
      HostResult.Value(
        if (size > maxBytes) HostChunkOutcome.Oversized(size)
        else HostChunkOutcome.Chunk(data.toByteArray())
      )
    )
  }

  override fun end() {
    resume(HostResult.Value(HostChunkOutcome.End))
  }

  override fun io(message: String) {
    resume(HostResult.Value(HostChunkOutcome.Io(message)))
  }

  override fun cancelled() {
    resume(HostResult.Cancelled)
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
  val size = length.toInt()
  val bytes = ByteArray(size)
  if (size > 0) bytes.usePinned { memcpy(it.addressOf(0), this.bytes, length) }
  return bytes
}

/**
 * The host's parts as core's, or why the run must be refused before core: core `require`s a
 * non-empty message and a well-formed image reference, and neither may throw into Swift.
 */
internal fun List<HostUserPart>.toCore(): Either<String, List<UserPart>> = either {
  ensure(isNotEmpty()) { "parts must not be empty" }
  map { part ->
    when (val spec = part.spec) {
      is HostUserPart.Spec.Text -> UserPart.Text(spec.text)
      is HostUserPart.Spec.Image ->
        UserPart.Image(
          catch({ ImageRef(spec.id, spec.mediaType, spec.byteCount, spec.sha256) }) {
            failure: IllegalArgumentException ->
            raise(failure.message ?: "invalid image reference")
          }
        )
    }
  }
}
