package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.runtime.RunEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.serialization.json.JsonObject

/**
 * The two free-text fields an Apple host **parses** rather than displays, pinned here (R-207).
 *
 * `Event` has one free-text field per kind, and two kinds put structure in it: an action
 * rejection's `"<code>: <message>"`, which the iOS device subset splits back apart to grade the
 * arguments, and an assistant message's action count, which grading reads as the response's own.
 * Neither side can change the format without this test failing, which is the whole point: a silent
 * divergence would grade every rejection as an unknown code, or every accepted response as
 * proposing nothing.
 */
class EventFieldFormatTest {

  private val runId = RunId("run-1")

  @Test
  fun anActionRejectionPutsTheCodeFirstSeparatedByAColonAndASpace() {
    val event =
      assertNotNull(
        RunEvent.ActionRejected(
            runId,
            ActionId("act-1"),
            "add_item",
            ErrorCodes.SCHEMA_INVALID,
            "schema violations: quantity: expected integer",
            ActionKey("key-1"),
          )
          .toFacade()
      )

    assertEquals(EventKind.ACTION_REJECTED, event.kind)
    assertEquals(
      "${ErrorCodes.SCHEMA_INVALID}: schema violations: quantity: expected integer",
      event.reason,
      "code first, then ': ', then core's message verbatim — colons inside the message included",
    )
    // The split the iOS trace builder performs, spelled out: one split, code first.
    val code = event.reason.orEmpty().substringBefore(":").trim()
    val message = event.reason.orEmpty().substringAfter(":", "").trim()
    assertEquals(ErrorCodes.SCHEMA_INVALID, code)
    assertEquals("schema violations: quantity: expected integer", message)
  }

  @Test
  fun anAssistantMessageCarriesTheNumberOfToolCallsItProposed() {
    val none =
      assertNotNull(
        RunEvent.AssistantMessage(runId, Message.Assistant("hello", emptyList())).toFacade()
      )
    assertEquals("0", none.reason)
    assertEquals("hello", none.text)

    val one =
      assertNotNull(
        RunEvent.AssistantMessage(
            runId,
            Message.Assistant(
              "",
              listOf(ActionRequest(ActionId("act-1"), "add_item", JsonObject(emptyMap()))),
            ),
          )
          .toFacade()
      )
    assertEquals("1", one.reason, "grading reads the count from core, never from what followed")
  }
}
