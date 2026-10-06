package es.wiyarmir.pizco.model.llama

/**
 * The state machine behind [LlamaProtocol.Extractor].
 *
 * It matches the `respond` envelope's prefix — `{"action":"respond","text":"` with whitespace
 * allowed between tokens — and then emits the decoded contents of that one JSON string. A stream
 * that stops matching the prefix yields nothing, ever: any other envelope is decoded once, whole,
 * by [LlamaProtocol.decode].
 *
 * Emission is withheld for exactly as long as the next input could change it: a partial escape
 * sequence, and an unpaired high surrogate whose low half has not arrived yet.
 */
internal class RespondTextMachine {

  private enum class State {
    MATCHING,
    TEXT,
    DONE,
    FAILED,
  }

  private var state = State.MATCHING
  private var tokenIndex = 0
  private var offsetInToken = 0
  private var escape: StringBuilder? = null
  private var pendingHighSurrogate: Char? = null

  fun feed(text: String): String? {
    val out = StringBuilder()
    for (c in text) {
      when (state) {
        State.MATCHING -> match(c)
        State.TEXT -> consume(c, out)
        State.DONE,
        State.FAILED -> return emit(out)
      }
    }
    return emit(out)
  }

  fun finish(): String? {
    // A half-written escape or an unpaired surrogate at end of generation is not text.
    escape = null
    pendingHighSurrogate = null
    if (state != State.DONE) state = State.FAILED
    return null
  }

  private fun emit(out: StringBuilder): String? = out.takeIf { it.isNotEmpty() }?.toString()

  private fun match(c: Char) {
    val token = PREFIX[tokenIndex]
    if (offsetInToken == 0 && c.isWhitespace()) return // whitespace between tokens
    if (c != token[offsetInToken]) {
      state = State.FAILED
      return
    }
    offsetInToken++
    if (offsetInToken == token.length) {
      offsetInToken = 0
      tokenIndex++
      if (tokenIndex == PREFIX.size) state = State.TEXT
    }
  }

  private fun consume(c: Char, out: StringBuilder) {
    val pending = escape
    if (pending != null) {
      pending.append(c)
      resolveEscape(pending, out)
      return
    }
    when (c) {
      '\\' -> escape = StringBuilder()
      '"' -> state = State.DONE
      else -> append(c, out)
    }
  }

  private fun resolveEscape(pending: StringBuilder, out: StringBuilder) {
    if (pending[0] == 'u') {
      if (pending.length < 5) return
      val code = pending.substring(1).toIntOrNull(16)
      if (code == null) {
        state = State.FAILED
      } else {
        append(code.toChar(), out)
      }
      escape = null
      return
    }
    val decoded =
      when (pending[0]) {
        '"' -> '"'
        '\\' -> '\\'
        '/' -> '/'
        'b' -> '\b'
        'f' -> '\u000C'
        'n' -> '\n'
        'r' -> '\r'
        't' -> '\t'
        else -> null
      }
    escape = null
    if (decoded == null) state = State.FAILED else append(decoded, out)
  }

  private fun append(c: Char, out: StringBuilder) {
    val high = pendingHighSurrogate
    if (high != null) {
      pendingHighSurrogate = null
      out.append(high)
      out.append(c)
    } else if (c.isHighSurrogate()) {
      pendingHighSurrogate = c
    } else {
      out.append(c)
    }
  }

  private companion object {
    /** Literal tokens of the respond prefix; whitespace is tolerated between any two of them. */
    val PREFIX = listOf("{", "\"action\"", ":", "\"respond\"", ",", "\"text\"", ":", "\"")
  }
}
