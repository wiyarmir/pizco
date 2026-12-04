package es.wiyarmir.pizco.runtime

import arrow.core.Either
import arrow.core.nonFatalOrThrow
import es.wiyarmir.pizco.ImageLimits
import es.wiyarmir.pizco.ImageReader
import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.ImageSource
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.internal.Sha256
import es.wiyarmir.pizco.model.ImageInput
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** The limits one request is held to: core's [ImageLimits] intersected with the adapter's. */
internal data class EffectiveImageLimits(
  val mediaTypes: Set<String>,
  val maxImagesPerMessage: Int,
  val maxBytesPerImage: Long,
  val maxImagesPerRequest: Int,
  val maxBytesPerRequest: Long,
)

/**
 * Media types intersected; per-request count and bytes and per-image bytes are the smaller of core
 * and adapter; the per-message count is core's. Null when the adapter takes no images.
 */
internal fun ImageLimits.effective(input: ImageInput?): EffectiveImageLimits? = input?.let {
  EffectiveImageLimits(
    mediaTypes = mediaTypes intersect it.mediaTypes,
    maxImagesPerMessage = maxImagesPerMessage,
    maxBytesPerImage = minOf(maxBytesPerImage, it.maxBytesPerImage),
    maxImagesPerRequest = minOf(maxImagesPerRequest, it.maxImagesPerRequest),
    maxBytesPerRequest = minOf(maxBytesPerRequest, it.maxBytesPerRequest),
  )
}

/**
 * Checks one new user message without I/O (R-485): image capability and media types
 * ([FailureCodes.UNSUPPORTED_INPUT]); then, with [FailureCodes.IMAGE_LIMIT_EXCEEDED], the
 * per-message count, the per-request count, every declared per-image size and the summed declared
 * size against the per-request bytes. The message alone is a lower bound on any request that
 * carries it, so a message failing a per-request limit can never be sent. Null when the message
 * passes or holds no image.
 */
internal fun validateMessage(parts: List<UserPart>, limits: EffectiveImageLimits?): RunFailure? {
  val refs = parts.filterIsInstance<UserPart.Image>().map { it.ref }
  if (refs.isEmpty()) return null
  if (limits == null) {
    return RunFailure(FailureCodes.UNSUPPORTED_INPUT, "the model adapter does not accept images")
  }
  refs
    .firstOrNull { it.mediaType !in limits.mediaTypes }
    ?.let {
      return RunFailure(
        FailureCodes.UNSUPPORTED_INPUT,
        "image ${it.id} has unsupported media type ${it.mediaType}",
      )
    }
  if (refs.size > limits.maxImagesPerMessage) {
    return RunFailure(
      FailureCodes.IMAGE_LIMIT_EXCEEDED,
      "${refs.size} images in one message, at most ${limits.maxImagesPerMessage}",
    )
  }
  if (refs.size > limits.maxImagesPerRequest) {
    return RunFailure(
      FailureCodes.IMAGE_LIMIT_EXCEEDED,
      "${refs.size} images in one message, at most ${limits.maxImagesPerRequest} per request",
    )
  }
  refs
    .firstOrNull { it.byteCount > limits.maxBytesPerImage }
    ?.let {
      return oversize(it)
    }
  val declaredBytes = refs.sumOf { it.byteCount }
  if (declaredBytes > limits.maxBytesPerRequest) {
    return RunFailure(
      FailureCodes.IMAGE_LIMIT_EXCEEDED,
      "images in one message declare $declaredBytes bytes, at most ${limits.maxBytesPerRequest} " +
        "per request",
    )
  }
  return null
}

/**
 * Resolves the images of a selected [context] for one request (P-9, P-18). A context without images
 * is an empty map and never touches [source]. Otherwise, in order: no image capability ([limits]
 * null) is [FailureCodes.UNSUPPORTED_INPUT]; every user message holding an image passes
 * [validateMessage] under the current limits, so restored messages are revalidated individually;
 * every occurrence counts against the per-request count, and every occurrence's declared size
 * against the per-request bytes ([FailureCodes.IMAGE_LIMIT_EXCEEDED], before any read); then each
 * distinct ref is read once with [readImage]. The map follows the refs' first occurrence.
 */
internal suspend fun resolveContext(
  context: List<Message>,
  source: ImageSource?,
  limits: EffectiveImageLimits?,
): Either<RunFailure, Map<ImageRef, ByteArray>> {
  val messages =
    context.filterIsInstance<Message.User>().filter { user ->
      user.content.any { it is UserPart.Image }
    }
  if (messages.isEmpty()) return Either.Right(emptyMap())
  if (limits == null) {
    return Either.Left(
      RunFailure(FailureCodes.UNSUPPORTED_INPUT, "the model adapter does not accept images")
    )
  }
  messages
    .firstNotNullOfOrNull { validateMessage(it.content, limits) }
    ?.let {
      return Either.Left(it)
    }
  // Flattened first: on Kotlin/Native 2.4.10 a `filterIsInstance` nested in this `flatMap`, after
  // the `validateMessage` scan above, let text parts through (macosArm64 and iosSimulatorArm64;
  // JVM,
  // JS and Android correct). See the Milestone 5 follow-ups in docs/roadmap.md.
  val refs = messages.flatMap { it.content }.filterIsInstance<UserPart.Image>().map { it.ref }
  if (refs.size > limits.maxImagesPerRequest) {
    return Either.Left(
      RunFailure(
        FailureCodes.IMAGE_LIMIT_EXCEEDED,
        "${refs.size} images in the request, at most ${limits.maxImagesPerRequest}",
      )
    )
  }
  val declaredBytes = refs.sumOf { it.byteCount }
  if (declaredBytes > limits.maxBytesPerRequest) {
    return Either.Left(
      RunFailure(
        FailureCodes.IMAGE_LIMIT_EXCEEDED,
        "images in the request declare $declaredBytes bytes, at most ${limits.maxBytesPerRequest}",
      )
    )
  }
  val images = LinkedHashMap<ImageRef, ByteArray>()
  for (ref in refs.distinct()) {
    when (val read = readImage(source, ref, limits)) {
      is Either.Left -> return read
      is Either.Right -> images[ref] = read.value
    }
  }
  return Either.Right(images)
}

/** Largest single `read` request core makes (P-11). */
private const val READ_CHUNK = 65_536

/**
 * Reads image [ref] from [source] into one buffer of `byteCount + 1` bytes, never asking for more
 * than [READ_CHUNK] bytes per call nor past the buffer, and checks its length and SHA-256 (P-11,
 * P-9). The reader is closed exactly once, also after failure or cancellation; cancellation
 * propagates unchanged.
 */
internal suspend fun readImage(
  source: ImageSource?,
  ref: ImageRef,
  limits: EffectiveImageLimits,
): Either<RunFailure, ByteArray> {
  if (ref.byteCount > limits.maxBytesPerImage) return Either.Left(oversize(ref))
  val reader =
    try {
      source?.open(ref.id)
    } catch (e: Throwable) {
      return Either.Left(unavailable(ref, "could not be opened", e.nonFatalOrThrow()))
    } ?: return Either.Left(unavailable(ref, "is not available", null))
  var closeFailure: Throwable? = null
  val outcome =
    try {
      drain(reader, ref, limits)
    } finally {
      withContext(NonCancellable) {
        try {
          reader.close()
        } catch (e: Throwable) {
          closeFailure = e.nonFatalOrThrow()
        }
      }
    }
  val failedClose = closeFailure
  return if (failedClose != null && outcome.isRight()) {
    Either.Left(unavailable(ref, "could not be closed", failedClose))
  } else {
    outcome
  }
}

private suspend fun drain(
  reader: ImageReader,
  ref: ImageRef,
  limits: EffectiveImageLimits,
): Either<RunFailure, ByteArray> {
  // byteCount <= maxBytesPerImage <= 5 MiB, so the buffer size fits an Int.
  val buffer = ByteArray((ref.byteCount + 1).toInt())
  var total = 0
  while (total < buffer.size) {
    val maxBytes = minOf(READ_CHUNK, buffer.size - total)
    val count =
      try {
        reader.read(buffer, total, maxBytes)
      } catch (e: Throwable) {
        return Either.Left(unavailable(ref, "could not be read", e.nonFatalOrThrow()))
      }
    if (count == -1) break
    if (count < 1 || count > maxBytes) {
      return Either.Left(
        unavailable(ref, "reader returned $count for a request of $maxBytes bytes", null)
      )
    }
    total += count
  }
  if (total == buffer.size) {
    return Either.Left(
      if (total > limits.maxBytesPerImage) {
        RunFailure(
          FailureCodes.IMAGE_LIMIT_EXCEEDED,
          "image ${ref.id} is larger than ${limits.maxBytesPerImage} bytes",
        )
      } else {
        mismatch(ref, "is longer than its declared ${ref.byteCount} bytes")
      }
    )
  }
  if (total < ref.byteCount) {
    return Either.Left(mismatch(ref, "ended after $total of ${ref.byteCount} bytes"))
  }
  val digest = Sha256().apply { update(buffer, 0, total) }.digestHex()
  if (digest != ref.sha256) return Either.Left(mismatch(ref, "has SHA-256 $digest"))
  return Either.Right(buffer.copyOf(total))
}

private fun oversize(ref: ImageRef) =
  RunFailure(
    FailureCodes.IMAGE_LIMIT_EXCEEDED,
    "image ${ref.id} declares ${ref.byteCount} bytes, over the per-image limit",
  )

private fun unavailable(ref: ImageRef, what: String, cause: Throwable?) =
  RunFailure(FailureCodes.IMAGE_UNAVAILABLE, "image ${ref.id} $what", cause)

private fun mismatch(ref: ImageRef, what: String) =
  RunFailure(FailureCodes.IMAGE_DIGEST_MISMATCH, "image ${ref.id} $what")
