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
