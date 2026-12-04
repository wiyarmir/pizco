package es.wiyarmir.pizco.internal

import kotlin.test.Test
import kotlin.test.assertEquals

/** FIPS 180-4 known-answer vectors (P-10) and chunk-boundary independence. */
class Sha256Test {

  private fun digest(bytes: ByteArray): String = Sha256().apply { update(bytes) }.digestHex()

  @Test
  fun fipsVectors() {
    assertEquals(
      "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
      digest(ByteArray(0)),
    )
    assertEquals(
      "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
      digest("abc".encodeToByteArray()),
    )
    assertEquals(
      "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
      digest(VECTOR_448.encodeToByteArray()),
    )
    assertEquals(
      "cf5b16a778af8380036ce59e7b0492370b249b11e8f07a51afac45037afee9d1",
      digest(VECTOR_896.encodeToByteArray()),
    )
    assertEquals(
      "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
      digest(ByteArray(1_000_000) { 'a'.code.toByte() }),
    )
  }

  @Test
  fun chunkingDoesNotChangeTheDigest() {
    val message = VECTOR_896.encodeToByteArray()
    val whole = digest(message)
    for (chunk in listOf(1, 55, 56, 63, 64, 65, 997)) {
      val sha = Sha256()
      var offset = 0
      while (offset < message.size) {
        val length = minOf(chunk, message.size - offset)
        sha.update(message, offset, length)
        offset += length
      }
      assertEquals(whole, sha.digestHex(), "chunk size $chunk")
    }
  }

  private companion object {
    const val VECTOR_448 = "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"
    const val VECTOR_896 =
      "abcdefghbcdefghicdefghijdefghijkefghijklfghijklmghijklmnhijklmnoijklmnopjklmnopqklmnopqr" +
        "lmnopqrsmnopqrstnopqrstu"
  }
}
