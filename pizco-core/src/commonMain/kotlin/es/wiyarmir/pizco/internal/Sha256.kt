package es.wiyarmir.pizco.internal

/**
 * Incremental SHA-256 (FIPS 180-4) in pure Kotlin, so image digests need no platform dependency
 * (P-10). Single use: [digestHex] finishes the computation.
 */
internal class Sha256 {
  private val state =
    intArrayOf(
      0x6a09e667,
      -0x4498517b,
      0x3c6ef372,
      -0x5ab00ac6,
      0x510e527f,
      -0x64fa9774,
      0x1f83d9ab,
      0x5be0cd19,
    )
  private val block = ByteArray(64)
  private var blockLength = 0
  private var totalBytes = 0L
  private val schedule = IntArray(64)
  private var finished = false

  fun update(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
    check(!finished) { "digest already computed" }
    require(offset >= 0 && length >= 0 && offset + length <= bytes.size) {
      "range $offset+$length outside 0..${bytes.size}"
    }
    totalBytes += length
    var position = offset
    val end = offset + length
    while (position < end) {
      val n = minOf(64 - blockLength, end - position)
      bytes.copyInto(block, blockLength, position, position + n)
      blockLength += n
      position += n
      if (blockLength == 64) {
        compress()
        blockLength = 0
      }
    }
  }

  /** Pads, finishes and returns the digest as 64 lowercase hex characters. */
  fun digestHex(): String {
    check(!finished) { "digest already computed" }
    val bitLength = totalBytes * 8
    block[blockLength++] = 0x80.toByte()
    if (blockLength > 56) {
      block.fill(0, blockLength, 64)
      compress()
      blockLength = 0
    }
    block.fill(0, blockLength, 56)
    for (i in 0 until 8) block[56 + i] = (bitLength ushr (56 - 8 * i)).toByte()
    compress()
    finished = true
    return buildString(64) {
      for (word in state) {
        for (shift in 28 downTo 0 step 4) append(HEX[(word ushr shift) and 0xf])
      }
    }
  }

  private fun compress() {
    val w = schedule
    for (i in 0 until 16) {
      val j = i * 4
      w[i] =
        ((block[j].toInt() and 0xff) shl 24) or
          ((block[j + 1].toInt() and 0xff) shl 16) or
          ((block[j + 2].toInt() and 0xff) shl 8) or
          (block[j + 3].toInt() and 0xff)
    }
    for (i in 16 until 64) {
      val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
      val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
      w[i] = w[i - 16] + s0 + w[i - 7] + s1
    }
    var a = state[0]
    var b = state[1]
    var c = state[2]
    var d = state[3]
    var e = state[4]
    var f = state[5]
    var g = state[6]
    var h = state[7]
    for (i in 0 until 64) {
      val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
      val ch = (e and f) xor (e.inv() and g)
      val t1 = h + s1 + ch + K[i] + w[i]
      val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
      val maj = (a and b) xor (a and c) xor (b and c)
      val t2 = s0 + maj
      h = g
      g = f
      f = e
      e = d + t1
      d = c
      c = b
      b = a
      a = t1 + t2
    }
    state[0] += a
    state[1] += b
    state[2] += c
    state[3] += d
    state[4] += e
    state[5] += f
    state[6] += g
    state[7] += h
  }

  private companion object {
    const val HEX = "0123456789abcdef"

    val K =
      longArrayOf(
          0x428a2f98,
          0x71374491,
          0xb5c0fbcf,
          0xe9b5dba5,
          0x3956c25b,
          0x59f111f1,
          0x923f82a4,
          0xab1c5ed5,
          0xd807aa98,
          0x12835b01,
          0x243185be,
          0x550c7dc3,
          0x72be5d74,
          0x80deb1fe,
          0x9bdc06a7,
          0xc19bf174,
          0xe49b69c1,
          0xefbe4786,
          0x0fc19dc6,
          0x240ca1cc,
          0x2de92c6f,
          0x4a7484aa,
          0x5cb0a9dc,
          0x76f988da,
          0x983e5152,
          0xa831c66d,
          0xb00327c8,
          0xbf597fc7,
          0xc6e00bf3,
          0xd5a79147,
          0x06ca6351,
          0x14292967,
          0x27b70a85,
          0x2e1b2138,
          0x4d2c6dfc,
          0x53380d13,
          0x650a7354,
          0x766a0abb,
          0x81c2c92e,
          0x92722c85,
          0xa2bfe8a1,
          0xa81a664b,
          0xc24b8b70,
          0xc76c51a3,
          0xd192e819,
          0xd6990624,
          0xf40e3585,
          0x106aa070,
          0x19a4c116,
          0x1e376c08,
          0x2748774c,
          0x34b0bcb5,
          0x391c0cb3,
          0x4ed8aa4a,
          0x5b9cca4f,
          0x682e6ff3,
          0x748f82ee,
          0x78a5636f,
          0x84c87814,
          0x8cc70208,
          0x90befffa,
          0xa4506ceb,
          0xbef9a3f7,
          0xc67178f2,
        )
        .let { longs -> IntArray(longs.size) { longs[it].toInt() } }
  }
}
