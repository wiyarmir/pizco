package es.wiyarmir.pizco

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One ordered part of a [Message.User]: text, or a reference to an image the host holds. */
@Serializable
public sealed interface UserPart {
  @Serializable @SerialName("text") public data class Text(val text: String) : UserPart

  @Serializable @SerialName("image") public data class Image(val ref: ImageRef) : UserPart
}

/**
 * A reference to an image the host holds. Only the reference is persisted; the bytes are resolved
 * from the host when a request is built. [byteCount] is the size of the compressed file and
 * [sha256] its lowercase hex SHA-256 digest.
 */
@Serializable
public data class ImageRef(
  val id: String,
  val mediaType: String,
  val byteCount: Long,
  val sha256: String,
) {
  init {
    require(id.isNotBlank()) { "image id must not be blank" }
    require(byteCount > 0) { "image byteCount must be positive, was $byteCount" }
    require(SHA256_HEX.matches(sha256)) { "image sha256 must be 64 lowercase hex characters" }
  }
}

private val SHA256_HEX = Regex("[0-9a-f]{64}")

/** Where core reads the bytes of an [ImageRef]; the host keeps the images. */
public fun interface ImageSource {
  /** Opens image [id] for reading, or returns null when the host no longer has it. */
  public suspend fun open(id: String): ImageReader?
}

/** One open image. Core decides the buffer and every read size (P-11). */
public interface ImageReader {
  /**
   * Copies at most [maxBytes] (> 0) bytes into [buffer] at [offset], suspending until at least one
   * byte is available; returns the count copied (1..maxBytes), or -1 at the end of the image. Must
   * honour cancellation.
   */
  public suspend fun read(buffer: ByteArray, offset: Int, maxBytes: Int): Int

  /** Releases the reader; core calls it exactly once, also after failure or cancellation. */
  public suspend fun close()
}

/**
 * Core's image limits. The defaults are the ceilings: every value may only be lowered, and
 * [mediaTypes] may only be narrowed. Sizes are compressed file bytes, before any encoding.
 */
public data class ImageLimits(
  val mediaTypes: Set<String> = DEFAULT_MEDIA_TYPES,
  val maxImagesPerMessage: Int = 4,
  val maxBytesPerImage: Long = 5_242_880,
  val maxImagesPerRequest: Int = 8,
  val maxBytesPerRequest: Long = 20_971_520,
) {
  init {
    require(DEFAULT_MEDIA_TYPES.containsAll(mediaTypes)) {
      "mediaTypes must be a subset of $DEFAULT_MEDIA_TYPES, was $mediaTypes"
    }
    require(maxImagesPerMessage in 0..4) {
      "maxImagesPerMessage must be in 0..4, was $maxImagesPerMessage"
    }
    require(maxBytesPerImage in 0..5_242_880L) {
      "maxBytesPerImage must be in 0..5242880, was $maxBytesPerImage"
    }
    require(maxImagesPerRequest in 0..8) {
      "maxImagesPerRequest must be in 0..8, was $maxImagesPerRequest"
    }
    require(maxBytesPerRequest in 0..20_971_520L) {
      "maxBytesPerRequest must be in 0..20971520, was $maxBytesPerRequest"
    }
  }

  public companion object {
    public val DEFAULT_MEDIA_TYPES: Set<String> = setOf("image/jpeg", "image/png", "image/webp")
  }
}
