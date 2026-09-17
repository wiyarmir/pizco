package es.wiyarmir.pizco.model.llama

/** The `PL_*` constants of `native/pizco_llama.h`, mirrored so Kotlin can name what it mapped. */
internal object PlCodes {
  const val OK = 0
  const val E_NATIVE = -1
  const val E_BUSY = -2
  const val E_CONTEXT_OVERFLOW = -3
  const val E_GRAMMAR = -4
  const val E_BUFFER_TOO_SMALL = -5

  const val STOP_EOS = 0
  const val STOP_LENGTH = 1
  const val STOP_DEADLINE = 2
  const val STOP_CANCELLED = 3

  const val GRAMMAR_REJECTED = 1

  /**
   * [Native.genStep] has no more tokens. A separate sentinel because a produced token's piece may
   * legitimately be zero bytes long, and 0 would otherwise read as "finished".
   */
  const val STEP_FINISHED = -100
}

/**
 * The C ABI of `native/pizco_llama.h`, one Kotlin function per C function.
 *
 * It is an interface rather than a set of `external` functions so the adapter's whole contract —
 * admission, cancellation, the decode mapping — is testable over a Kotlin fake that blocks exactly
 * where the real shim blocks. [JniNative] is the only production implementation.
 *
 * Every string crosses as UTF-8 bytes. JNI's `NewStringUTF`/`GetStringUTFChars` speak Java's
 * *modified* UTF-8, which encodes a supplementary character as a CESU-8 surrogate pair and U+0000
 * as two bytes; a prompt containing an emoji would reach the tokeniser malformed. Bytes avoid the
 * question entirely, and they are also what R-157 requires of a token piece, which may end
 * mid-character.
 *
 * Calls block; every caller is on `Dispatchers.IO`.
 */
internal interface Native {

  /**
   * The engine handle: the shim's pointer verbatim, or 0 when no engine was opened.
   *
   * [status] is a caller-allocated array of length 1 that receives [PlCodes.OK] or a `PL_E_*` code.
   * The status travels beside the handle rather than inside it because a pointer's sign says
   * nothing about success: Android tags the top byte of every heap pointer, so a live engine at
   * `0xb400…` is a negative `Long` (R-209). Only [status] decides whether the handle is owned, and
   * an out-parameter keeps that decision per-call and therefore thread-safe by construction.
   */
  fun engineOpen(
    modelPath: ByteArray,
    nCtx: Int,
    nBatch: Int,
    nThreads: Int,
    nGpuLayers: Int,
    vocabOnly: Boolean,
    status: IntArray,
  ): Long

  fun engineClose(engine: Long)

  /** The rendered prompt's UTF-8 bytes, or null when the shim could not render. */
  fun render(engine: Long, roles: Array<ByteArray>, contents: Array<ByteArray>): ByteArray?

  /**
   * The shim's own monotonic clock, so a deadline is built in the epoch the shim compares against.
   */
  fun nowNanos(): Long

  /**
   * The generation handle: the shim's pointer verbatim, or 0 when no generation was admitted.
   * [status] carries [PlCodes.OK] or a `PL_E_*` code, on the same terms as [engineOpen].
   */
  fun genStart(
    engine: Long,
    prompt: ByteArray,
    grammar: ByteArray?,
    maxTokens: Int,
    deadlineNanos: Long,
    temperature: Float,
    topP: Float,
    seed: Int,
    status: IntArray,
  ): Long

  /**
   * The number of piece bytes written into [piece] when a token was produced — **0 is a valid
   * length**, for a token that renders as nothing — or [PlCodes.STEP_FINISHED] when generation has
   * finished, or a negative `PL_E_*` code. Status and length are separate because collapsing them
   * would end the loop on an empty piece and report the stop as a clean end of turn. The first call
   * also processes the prompt.
   */
  fun genStep(gen: Long, piece: ByteArray): Int

  fun genCancel(gen: Long)

  fun genStopReason(gen: Long): Int

  /** How many tokens the rendered prompt tokenised to; known from [genStart] onwards. */
  fun genPromptTokens(gen: Long): Int

  fun genFree(gen: Long)

  /** `[rssCurrent, rssHighWater]` in bytes; either is -1 where the host does not expose it. */
  fun footprint(): LongArray

  /** `PL_OK`, `PL_GRAMMAR_REJECTED` or `PL_E_GRAMMAR`. Needs only a vocabulary. */
  fun grammarAccepts(engine: Long, grammar: ByteArray, candidate: ByteArray): Int
}

/** The JNI implementation, over `libpizco_llama_jni`. */
internal object JniNative : Native {

  init {
    loadPizcoLlamaLibrary()
  }

  external override fun engineOpen(
    modelPath: ByteArray,
    nCtx: Int,
    nBatch: Int,
    nThreads: Int,
    nGpuLayers: Int,
    vocabOnly: Boolean,
    status: IntArray,
  ): Long

  external override fun engineClose(engine: Long)

  external override fun render(
    engine: Long,
    roles: Array<ByteArray>,
    contents: Array<ByteArray>,
  ): ByteArray?

  external override fun nowNanos(): Long

  external override fun genStart(
    engine: Long,
    prompt: ByteArray,
    grammar: ByteArray?,
    maxTokens: Int,
    deadlineNanos: Long,
    temperature: Float,
    topP: Float,
    seed: Int,
    status: IntArray,
  ): Long

  external override fun genStep(gen: Long, piece: ByteArray): Int

  external override fun genCancel(gen: Long)

  external override fun genStopReason(gen: Long): Int

  external override fun genPromptTokens(gen: Long): Int

  external override fun genFree(gen: Long)

  external override fun footprint(): LongArray

  external override fun grammarAccepts(engine: Long, grammar: ByteArray, candidate: ByteArray): Int
}

/** Android loads the packaged `.so`; the JVM extracts the `.dylib` from its own resources. */
internal expect fun loadPizcoLlamaLibrary()

/**
 * Reassembles the shim's token pieces into whole code points (R-157).
 *
 * `llama_token_to_piece` returns raw bytes and does split a multi-byte character across two tokens.
 * [LlamaProtocol.Extractor] takes a `String`, so a binding that decoded each piece on its own would
 * stream replacement characters into the user's reply and corrupt the accumulated output. This
 * holds an incomplete trailing sequence back until its continuation bytes arrive.
 *
 * One instance per generation; the generation loop is its only caller.
 */
internal class Utf8Assembler {
  private var pending = ByteArray(0)

  /** The text the first [length] bytes of [chunk] completed; "" when they completed nothing. */
  fun feed(chunk: ByteArray, length: Int): String {
    val all = if (pending.isEmpty()) chunk.copyOf(length) else pending + chunk.copyOf(length)
    val cut = completeEnd(all)
    pending = if (cut == all.size) EMPTY else all.copyOfRange(cut, all.size)
    return if (cut == 0) "" else all.decodeToString(0, cut)
  }

  /**
   * Whatever is still held back. A sequence left incomplete when generation ends is malformed
   * output, not text withheld in error, so it is decoded (as replacement characters) rather than
   * dropped: the terminal decode must see every byte the model produced.
   */
  fun finish(): String {
    val left = pending
    pending = EMPTY
    return if (left.isEmpty()) "" else left.decodeToString()
  }

  /** The end of the longest prefix of [bytes] that contains no truncated sequence. */
  private fun completeEnd(bytes: ByteArray): Int {
    var index = bytes.size
    var back = 0
    while (index > 0 && back < 4) {
      index--
      back++
      val byte = bytes[index].toInt() and 0xFF
      if (byte and 0xC0 == 0x80) continue // continuation byte: keep looking for its lead
      val needed =
        when {
          byte and 0x80 == 0x00 -> 1
          byte and 0xE0 == 0xC0 -> 2
          byte and 0xF0 == 0xE0 -> 3
          byte and 0xF8 == 0xF0 -> 4
          // Not a lead byte at all: malformed, and waiting cannot repair it.
          else -> 1
        }
      return if (back >= needed) bytes.size else index
    }
    // Four bytes without a lead: malformed too; hand it all to the decoder.
    return bytes.size
  }

  private companion object {
    val EMPTY = ByteArray(0)
  }
}
