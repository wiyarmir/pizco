package es.wiyarmir.pizco.model.http

/**
 * Incremental server-sent-events parser.
 *
 * Feed byte chunks of any size; bytes are buffered until a line is complete, so a multi-byte UTF-8
 * sequence split across chunks is decoded intact. An event is a run of lines terminated by a blank
 * line; only `data:` fields contribute, joined with `\n`. Comments (`:`) and other fields
 * (`event:`, `id:`, `retry:`) are ignored.
 *
 * @param maxEventBytes bound on the raw bytes of a single event; exceeding it throws
 *   [EventTooLarge].
 */
public class SseParser(private val maxEventBytes: Int) {

  /** An event completed by the stream. */
  public sealed interface Event {
    /** A dispatched event carrying the joined `data:` payload. */
    public data class Data(val payload: String) : Event

    /** The `data: [DONE]` sentinel that terminates an OpenAI-compatible stream. */
    public data object Done : Event
  }

  /** Raised when one event's buffered bytes exceed the configured limit. */
  public class EventTooLarge(limit: Int) : IllegalStateException("SSE event exceeds $limit bytes")

  private var line = ByteArray(INITIAL_LINE_CAPACITY)
  private var lineSize = 0
  private val dataLines = mutableListOf<String>()
  private var eventBytes = 0
  private var sawFields = false

  /**
   * Raw bytes buffered for the event currently being read: a partial line, or the complete lines of
   * an event that has not seen its blank-line terminator yet. Non-zero after [finish] means the
   * stream stopped in the middle of an event and those bytes were discarded.
   */
  public val pendingBytes: Int
    get() = eventBytes

  /** Returns the events completed by this chunk. */
  public fun feed(bytes: ByteArray): List<Event> {
    val events = mutableListOf<Event>()
    for (byte in bytes) {
      eventBytes++
      if (eventBytes > maxEventBytes) throw EventTooLarge(maxEventBytes)
      if (byte == NEWLINE) {
        val end =
          if (lineSize > 0 && line[lineSize - 1] == CARRIAGE_RETURN) lineSize - 1 else lineSize
        consumeLine(line.decodeToString(0, end), events)
        lineSize = 0
      } else {
        appendByte(byte)
      }
    }
    return events
  }

  /**
   * Signals end of stream. An event is complete only once a blank line terminates it, so anything
   * still buffered here is an event the stream was cut in the middle of: it is discarded, never
   * dispatched, and this returns nothing.
   *
   * That is what the SSE specification requires ("if the file ends in the middle of an event,
   * before the final empty line, the incomplete event is not dispatched"), and it is also the only
   * reading that keeps the failure honest: half a chunk handed to the decoder would fail to parse
   * and be reported as a malformed — permanent — protocol fault, when what actually happened is a
   * truncated stream, which is worth retrying. [pendingBytes] still counts what was thrown away.
   */
  public fun finish(): List<Event> {
    dataLines.clear()
    sawFields = false
    return emptyList()
  }

  private fun appendByte(byte: Byte) {
    if (lineSize == line.size) line = line.copyOf(line.size * 2)
    line[lineSize++] = byte
  }

  private fun consumeLine(text: String, events: MutableList<Event>) {
    if (text.isEmpty()) {
      dispatch(events)
      return
    }
    sawFields = true
    if (text.startsWith(":")) return
    val colon = text.indexOf(':')
    val field = if (colon < 0) text else text.substring(0, colon)
    if (field != "data") return
    var value = if (colon < 0) "" else text.substring(colon + 1)
    if (value.startsWith(" ")) value = value.substring(1)
    dataLines += value
  }

  private fun dispatch(events: MutableList<Event>) {
    if (sawFields && dataLines.isNotEmpty()) {
      val payload = dataLines.joinToString("\n")
      events += if (payload == DONE) Event.Done else Event.Data(payload)
    }
    dataLines.clear()
    sawFields = false
    eventBytes = 0
  }

  private companion object {
    const val INITIAL_LINE_CAPACITY = 256
    const val NEWLINE: Byte = 0x0A
    const val CARRIAGE_RETURN: Byte = 0x0D
    const val DONE = "[DONE]"
  }
}
