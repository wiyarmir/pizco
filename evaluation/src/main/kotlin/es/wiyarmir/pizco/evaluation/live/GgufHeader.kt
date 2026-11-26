package es.wiyarmir.pizco.evaluation.live

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/**
 * What a GGUF file says about itself, from its header alone.
 *
 * A run set's record names the model from this, not from constants pinned for some other file: the
 * 1.7B and the 2B differ in template, and a record that carries the wrong one would be confidently
 * wrong. [kv] holds the scalar (non-array) metadata as text; arrays are skipped, and so is the chat
 * template, which has its own fields.
 */
data class GgufMetadata(
  val architecture: String,
  val fileType: Int,
  val name: String?,
  val basename: String?,
  val sizeLabel: String?,
  val finetune: String?,
  val quantizedBy: String?,
  val chatTemplate: String?,
  val chatTemplateSha256: String?,
  val tensorCount: Long,
  val kv: Map<String, String>,
)

/** The quantisation `general.file_type` names, or `file_type_<n>` for a value this table lacks. */
fun quantizationName(fileType: Int): String =
  when (fileType) {
    0 -> "F32"
    1 -> "F16"
    2 -> "Q4_0"
    3 -> "Q4_1"
    7 -> "Q8_0"
    8 -> "Q5_0"
    9 -> "Q5_1"
    10 -> "Q2_K"
    12 -> "Q3_K_M"
    15 -> "Q4_K_M"
    17 -> "Q5_K_M"
    18 -> "Q6_K"
    else -> "file_type_$fileType"
  }

/** Reads GGUF v2/v3 metadata. Only the header is read; tensor data is never touched. */
object GgufHeader {

  private const val MAX_STRING_BYTES = 64L * 1024 * 1024

  fun read(path: Path): GgufMetadata =
    BufferedInputStream(Files.newInputStream(path)).use { read(it) }

  private fun read(input: InputStream): GgufMetadata {
    val magic = input.readNBytes(4)
    require(magic.contentEquals("GGUF".encodeToByteArray())) { "not a GGUF file" }
    val version = u32(input)
    require(version == 2L || version == 3L) { "unsupported GGUF version $version" }
    val tensorCount = u64(input)
    val kvCount = u64(input)

    val kv = LinkedHashMap<String, String>()
    var template: String? = null
    for (i in 0 until kvCount) {
      val key = string(input)
      val value = value(input, u32(input).toInt())
      when {
        key == CHAT_TEMPLATE -> template = value
        value != null -> kv[key] = value
      }
    }
    return GgufMetadata(
      architecture = kv["general.architecture"] ?: error("GGUF has no general.architecture"),
      fileType = kv["general.file_type"]?.toInt() ?: error("GGUF has no general.file_type"),
      name = kv["general.name"],
      basename = kv["general.basename"],
      sizeLabel = kv["general.size_label"],
      finetune = kv["general.finetune"],
      quantizedBy = kv["general.quantized_by"],
      chatTemplate = template,
      chatTemplateSha256 = template?.let { sha256(it.encodeToByteArray()) },
      tensorCount = tensorCount,
      kv = kv,
    )
  }

  private const val CHAT_TEMPLATE = "tokenizer.chat_template"

  /** The scalar as text, or null for an array, which is consumed and discarded. */
  private fun value(input: InputStream, type: Int): String? =
    when (type) {
      9 -> {
        val elementType = u32(input).toInt()
        val count = u64(input)
        for (i in 0 until count) value(input, elementType)
        null
      }
      8 -> string(input)
      else -> scalar(input, type)
    }

  private fun scalar(input: InputStream, type: Int): String =
    when (type) {
      0 -> buffer(input, 1).get().toUByte().toString()
      1 -> buffer(input, 1).get().toString()
      2 -> buffer(input, 2).short.toUShort().toString()
      3 -> buffer(input, 2).short.toString()
      4 -> buffer(input, 4).int.toUInt().toString()
      5 -> buffer(input, 4).int.toString()
      6 -> buffer(input, 4).float.toString()
      7 -> (buffer(input, 1).get().toInt() != 0).toString()
      10 -> buffer(input, 8).long.toULong().toString()
      11 -> buffer(input, 8).long.toString()
      12 -> buffer(input, 8).double.toString()
      else -> throw IllegalArgumentException("unknown GGUF value type $type")
    }

  private fun buffer(input: InputStream, size: Int): ByteBuffer {
    val bytes = input.readNBytes(size)
    if (bytes.size < size) throw EOFException("GGUF header ends early")
    return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
  }

  private fun u32(input: InputStream): Long = buffer(input, 4).int.toUInt().toLong()

  private fun u64(input: InputStream): Long = buffer(input, 8).long

  private fun string(input: InputStream): String {
    val length = u64(input)
    require(length in 0..MAX_STRING_BYTES) { "implausible GGUF string length $length" }
    val bytes = input.readNBytes(length.toInt())
    if (bytes.size < length) throw EOFException("GGUF header ends early")
    return bytes.decodeToString()
  }

  /** Lower-case hex SHA-256, the form every digest in a record uses. */
  internal fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
