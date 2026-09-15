package es.wiyarmir.pizco.model.llama

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExtractorTest {

  private fun run(chunks: List<String>): Pair<List<String>, String?> {
    val extractor = LlamaProtocol.Extractor()
    val deltas = chunks.mapNotNull { extractor.feed(it) }
    return deltas to extractor.finish()
  }

  private fun extracted(chunks: List<String>): String {
    val (deltas, tail) = run(chunks)
    return deltas.joinToString("") + (tail ?: "")
  }

  @Test
  fun wholeEnvelopeInOneChunkYieldsTheText() {
    assertEquals("Hello", extracted(listOf("""{"action":"respond","text":"Hello"}""")))
  }

  @Test
  fun whitespaceInThePrefixIsTolerated() {
    assertEquals(
      "Hello",
      extracted(listOf("{ \"action\" : \"respond\" , \"text\" : \"Hello\" }")),
    )
  }

  /**
   * The engine hands tokens over, so the prefix and the text arrive split at arbitrary points. A
   * surrogate pair must never be emitted half-decoded.
   */
  @Test
  fun textSplitAtEveryCodeUnitBoundaryYieldsTheSameText() {
    val text = "café 🍕 ok"
    val output = """{"action":"respond","text":"$text"}"""
    for (cut in 0..output.length) {
      val chunks = listOf(output.substring(0, cut), output.substring(cut))
      val (deltas, tail) = run(chunks)
      assertEquals(text, deltas.joinToString("") + (tail ?: ""), "cut at $cut")
      deltas.forEach { delta ->
        assertTrue(delta.isNotEmpty(), "cut at $cut: an emitted delta is never empty")
        assertFalse(
          delta.last().isHighSurrogate(),
          "cut at $cut: a lone high surrogate was emitted",
        )
      }
    }
  }

  @Test
  fun oneCharacterAtATimeYieldsTheSameText() {
    val text = "a🍕b"
    val output = """{"action":"respond","text":"$text"}"""
    assertEquals(text, extracted(output.map { it.toString() }))
  }

  @Test
  fun jsonEscapesAreDecoded() {
    assertEquals(
      "line1\nline2\t\"quoted\" \\ / é 🍕",
      extracted(listOf("""{"action":"respond","text":"line1\nline2\t\"quoted\" \\ \/ é 🍕"}""")),
    )
  }

  @Test
  fun escapeSequencesSplitAcrossChunksAreDecoded() {
    val output = """{"action":"respond","text":"a\u00e9b"}"""
    for (cut in 0..output.length) {
      assertEquals(
        "aéb",
        extracted(listOf(output.substring(0, cut), output.substring(cut))),
        "cut at $cut",
      )
    }
  }

  @Test
  fun aCallEnvelopeYieldsNothing() {
    val (deltas, tail) =
      run(listOf("""{"action":"call","tool":"add_item","arguments":{"name":"milk"}}"""))
    assertEquals(emptyList(), deltas)
    assertNull(tail)
  }

  @Test
  fun anAskUserEnvelopeYieldsNothing() {
    val (deltas, tail) = run(listOf("""{"action":"ask_user","question":"How many?"}"""))
    assertEquals(emptyList(), deltas)
    assertNull(tail)
  }

  @Test
  fun aPrefixThatStopsMatchingYieldsNothingEverAfter() {
    val extractor = LlamaProtocol.Extractor()
    assertNull(extractor.feed("""Sure! {"action":"respond","text":"Hello"}"""))
    assertNull(extractor.feed(""""more text"""))
    assertNull(extractor.finish())
  }

  @Test
  fun anUnterminatedEscapeIsDroppedAtFinish() {
    val extractor = LlamaProtocol.Extractor()
    assertEquals("ab", extractor.feed("""{"action":"respond","text":"ab\u00"""))
    assertNull(extractor.finish())
  }

  @Test
  fun textAfterTheClosingQuoteIsNotEmitted() {
    assertEquals(
      "Hello",
      extracted(listOf("""{"action":"respond","text":"Hello"}""", " trailing\"")),
    )
  }
}
