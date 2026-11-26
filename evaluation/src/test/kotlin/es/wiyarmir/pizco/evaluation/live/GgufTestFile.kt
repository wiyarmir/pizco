package es.wiyarmir.pizco.evaluation.live

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path

/**
 * Writes a valid GGUF v3 header and no tensor data, for tests of what reads one.
 *
 * Values map to GGUF types as: [Int] to uint32, [Long] to uint64, [Float] to float32, [Double] to
 * float64, [Boolean] to bool, [String] to string, and a non-empty [List] of one of those to an
 * array.
 */
object GgufTestFile {

  fun write(path: Path, kv: Map<String, Any>, tensorCount: Long = 0) {
    val out = ByteArrayOutputStream()
    out.write("GGUF".encodeToByteArray())
    out.write(le(4).putInt(3).array())
    out.write(le(8).putLong(tensorCount).array())
    out.write(le(8).putLong(kv.size.toLong()).array())
    for ((key, value) in kv) {
      string(out, key)
      out.write(le(4).putInt(typeOf(value)).array())
      value(out, value)
    }
    Files.write(path, out.toByteArray())
  }

  private fun le(bytes: Int): ByteBuffer = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)

  private fun string(out: ByteArrayOutputStream, text: String) {
    val bytes = text.encodeToByteArray()
    out.write(le(8).putLong(bytes.size.toLong()).array())
    out.write(bytes)
  }

  private fun typeOf(value: Any): Int =
    when (value) {
      is Int -> 4
      is Float -> 6
      is Boolean -> 7
      is String -> 8
      is List<*> -> 9
      is Long -> 10
      is Double -> 12
      else -> error("unsupported test value ${value::class}")
    }

  private fun value(out: ByteArrayOutputStream, value: Any) {
    when (value) {
      is Int -> out.write(le(4).putInt(value).array())
      is Float -> out.write(le(4).putFloat(value).array())
      is Boolean -> out.write(if (value) 1 else 0)
      is String -> string(out, value)
      is Long -> out.write(le(8).putLong(value).array())
      is Double -> out.write(le(8).putDouble(value).array())
      is List<*> -> {
        out.write(le(4).putInt(typeOf(value.first()!!)).array())
        out.write(le(8).putLong(value.size.toLong()).array())
        value.forEach { value(out, it!!) }
      }
      else -> error("unsupported test value ${value::class}")
    }
  }
}
