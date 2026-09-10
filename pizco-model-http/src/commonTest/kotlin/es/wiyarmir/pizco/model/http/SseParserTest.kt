package es.wiyarmir.pizco.model.http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SseParserTest {

  private fun parseInChunks(bytes: ByteArray, size: Int): List<SseParser.Event> {
    val parser = SseParser(maxEventBytes = 1_048_576)
    val events = mutableListOf<SseParser.Event>()
    var offset = 0
    while (offset < bytes.size) {
      val end = minOf(offset + size, bytes.size)
      events += parser.feed(bytes.copyOfRange(offset, end))
      offset = end
    }
    events += parser.finish()
    return events
  }

  @Test
  fun assemblesEventsAcrossArbitraryChunkSizes() {
    val stream =
      ("data: {\"a\":1}\n" +
          "\n" +
          ": keep-alive\n" +
          "data: {\"b\":2}\n" +
          "\n" +
          "data: [DONE]\n\n")
        .encodeToByteArray()
    val expected =
      listOf(
        SseParser.Event.Data("{\"a\":1}"),
        SseParser.Event.Data("{\"b\":2}"),
        SseParser.Event.Done,
      )
    for (size in listOf(1, 2, 3, 7, 64, stream.size)) {
      assertEquals(expected, parseInChunks(stream, size), "chunk size $size")
    }
  }

  @Test
  fun splitUtf8CharacterAcrossChunksIsIntact() {
    val payload = "café 🍝"
    val stream = "data: $payload\n\n".encodeToByteArray()
    for (size in 1..stream.size) {
      assertEquals(
        listOf(SseParser.Event.Data(payload)),
        parseInChunks(stream, size),
        "chunk size $size",
      )
    }
  }

  @Test
  fun crlfLineEndings() {
    val stream = "data: one\r\n\r\ndata: two\r\n\r\n".encodeToByteArray()
    assertEquals(
      listOf(SseParser.Event.Data("one"), SseParser.Event.Data("two")),
      parseInChunks(stream, stream.size),
    )
  }

  @Test
  fun multiLineDataJoined() {
    val stream = "data: first\ndata: second\ndata: third\n\n".encodeToByteArray()
    assertEquals(
      listOf(SseParser.Event.Data("first\nsecond\nthird")),
      parseInChunks(stream, stream.size),
    )
  }

  @Test
  fun commentsAndOtherFieldsIgnored() {
    val stream =
      (": a comment\nevent: message\nid: 42\nretry: 100\ndata: payload\n\n").encodeToByteArray()
    assertEquals(listOf(SseParser.Event.Data("payload")), parseInChunks(stream, stream.size))
  }

  @Test
  fun doneRecognised() {
    val stream = "data: [DONE]\n\n".encodeToByteArray()
    assertEquals(listOf(SseParser.Event.Done), parseInChunks(stream, stream.size))
  }

  @Test
  fun oversizedEventThrows() {
    val parser = SseParser(maxEventBytes = 32)
    val failure =
      assertFailsWith<SseParser.EventTooLarge> {
        parser.feed("data: ${"x".repeat(200)}\n\n".encodeToByteArray())
      }
    assertTrue(failure.message!!.contains("32"), failure.message!!)
  }

  @Test
  fun finishDiscardsIncompleteEvent() {
    // A partial line: the stream stopped mid-`data:`.
    val partial = SseParser(maxEventBytes = 1_048_576)
    assertEquals(emptyList(), partial.feed("data: {\"a\":".encodeToByteArray()))
    assertEquals(emptyList(), partial.finish(), "half an event is not an event")
    assertTrue(partial.pendingBytes > 0, "the discarded bytes are still counted")

    // A whole `data:` line that never saw its blank line: still incomplete per the SSE spec.
    val unterminated = SseParser(maxEventBytes = 1_048_576)
    assertEquals(emptyList(), unterminated.feed("data: trailing\n".encodeToByteArray()))
    assertEquals(emptyList(), unterminated.finish())
    assertTrue(unterminated.pendingBytes > 0)
  }

  @Test
  fun pendingBytesReportsPartialLine() {
    val parser = SseParser(maxEventBytes = 1_048_576)
    parser.feed("data: complete\n\ndata: par".encodeToByteArray())
    assertEquals("data: par".encodeToByteArray().size, parser.pendingBytes)
    parser.feed("tial\n\n".encodeToByteArray())
    assertEquals(0, parser.pendingBytes)
  }
}
