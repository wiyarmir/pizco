package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.model.llama.ArgumentGrade
import es.wiyarmir.pizco.model.llama.AttemptGrades
import es.wiyarmir.pizco.model.llama.EnvelopeGrade
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The Apple half of "one grading algorithm" (R-202): the bridge grades the trace the iOS device
 * subset writes, and the answer is the same [AttemptGrades] `Grading` produces for the JVM.
 *
 * The traces here are the sequences the runtime really produces, written as the binding writes them
 * — as JSON — so a change to the event vocabulary breaks this test rather than the device run.
 */
class GradingBridgeTest {

  private fun grades(traceJson: String): AttemptGrades {
    val answer = PizcoJson.parseToJsonElement(LlamaGradingBridge.grade(traceJson)).jsonObject
    val grades = assertNotNull(answer["grades"], "the bridge answered $answer")
    return PizcoJson.decodeFromJsonElement(AttemptGrades.serializer(), grades)
  }

  @Test
  fun anInvalidEnvelopeFollowedByARepairKeepsBothFacts() {
    val graded =
      grades(
        """
        {
          "format": 2,
          "events": [
            { "type": "turn_started" },
            { "type": "repair_requested", "reason": "model reported an error finish reason" },
            { "type": "assistant_message", "actions": 1 },
            { "type": "action_completed", "toolName": "add_item", "outcome": "success" }
          ],
          "predicateNames": ["ledgerLength"],
          "failedPredicates": [],
          "status": "passed",
          "terminal": "completed"
        }
        """
          .trimIndent()
      )

    assertEquals(
      listOf(EnvelopeGrade.INVALID, EnvelopeGrade.VALID),
      graded.responses.map { it.envelope },
    )
    assertEquals(
      "model reported an error finish reason",
      graded.responses.first().envelopeReason,
    )
    assertTrue(graded.invalidThenRepaired)
    assertEquals(listOf("ledgerLength"), graded.responses.last().effect.predicateRefs)
    assertEquals("passed", graded.final.status)
  }

  @Test
  fun aPolicyDeniedActionIsAnEffectOutcomeAndNeverASchemaViolation() {
    val graded =
      grades(
        """
        {
          "format": 2,
          "events": [
            { "type": "turn_started" },
            { "type": "assistant_message", "actions": 1 },
            {
              "type": "action_rejected",
              "toolName": "add_item",
              "code": "denied_by_user",
              "message": "denied by the device subset"
            }
          ],
          "predicateNames": ["ledgerLength"],
          "failedPredicates": [],
          "status": "passed",
          "terminal": "completed"
        }
        """
          .trimIndent()
      )

    val response = graded.responses.single()
    assertEquals(ArgumentGrade.VALID, response.arguments)
    assertEquals(emptyList(), response.argumentViolations)
    assertEquals(
      listOf("add_item: policy denied(denied_by_user)"),
      response.effect.policyOutcomes,
    )
    assertEquals(
      emptyList(),
      response.effect.predicateRefs,
      "a denied action dispatched nothing, so it points at no domain predicate",
    )
  }

  @Test
  fun aTurnThatProducedNoResponseIsNotEvaluated() {
    val graded =
      grades(
        """
        {
          "format": 2,
          "events": [{ "type": "turn_started" }],
          "predicateNames": [],
          "failedPredicates": [],
          "status": "cancelled",
          "terminal": null
        }
        """
          .trimIndent()
      )

    assertEquals(EnvelopeGrade.NOT_EVALUATED, graded.responses.single().envelope)
    assertEquals(1, graded.envelopeCounts["NOT_EVALUATED"])
  }

  @Test
  fun aTraceInAnotherFormatIsRefusedRatherThanGraded() {
    val answer =
      PizcoJson.parseToJsonElement(LlamaGradingBridge.grade("""{"format":1,"events":[]}"""))
        .jsonObject
    assertContains(assertNotNull(answer["invalid"]).jsonPrimitive.content, "format 1")
  }

  @Test
  fun aTraceThatIsNotJsonIsAValueRatherThanAThrow() {
    val answer = PizcoJson.parseToJsonElement(LlamaGradingBridge.grade("not json")).jsonObject
    assertContains(assertNotNull(answer["invalid"]).jsonPrimitive.content, "not readable")
  }

  /**
   * The sequence the re-review named, through the bridge: turn 1's action completes before turn 2
   * opens, so its effect and its predicate refs belong to response 1 (R-207).
   */
  @Test
  fun aCompletedActionIsAttributedToTheResponseOfItsOwnTurn() {
    val graded =
      grades(
        """
        {
          "format": 2,
          "events": [
            { "type": "turn_started" },
            { "type": "assistant_message", "actions": 1 },
            { "type": "action_completed", "toolName": "add_item", "outcome": "success" },
            { "type": "turn_started" },
            { "type": "assistant_message", "actions": 0 }
          ],
          "predicateNames": ["ledgerLength"],
          "failedPredicates": [],
          "status": "passed",
          "terminal": "completed"
        }
        """
          .trimIndent()
      )

    assertEquals(
      listOf(EnvelopeGrade.VALID, EnvelopeGrade.VALID),
      graded.responses.map { it.envelope },
    )
    assertEquals(
      listOf("add_item: completed(success)"),
      graded.responses.first().effect.policyOutcomes,
    )
    assertEquals(listOf("ledgerLength"), graded.responses.first().effect.predicateRefs)
    assertEquals(emptyList(), graded.responses.last().effect.policyOutcomes)
    assertEquals(emptyList(), graded.responses.last().effect.predicateRefs)
  }

  /** A turn that held two responses must not hide a turn that held none. */
  @Test
  fun anUnansweredTurnSurvivesAMultiResponseTurn() {
    val graded =
      grades(
        """
        {
          "format": 2,
          "events": [
            { "type": "turn_started" },
            { "type": "repair_requested", "reason": "truncated" },
            { "type": "assistant_message", "actions": 0 },
            { "type": "turn_started" }
          ],
          "predicateNames": [],
          "failedPredicates": [],
          "status": "cancelled",
          "terminal": null
        }
        """
          .trimIndent()
      )

    assertEquals(
      listOf(EnvelopeGrade.INVALID, EnvelopeGrade.VALID, EnvelopeGrade.NOT_EVALUATED),
      graded.responses.map { it.envelope },
    )
  }

  /**
   * The device trace of an engine failure inside the repair loop: core emits `RepairRequested` and
   * then a failed run, with no further turn. The repair core asked for never arrived, so it is a
   * response nobody was graded on (R-208).
   */
  @Test
  fun anEngineFailureDuringARepairIsAResponseThatNeverArrived() {
    val graded =
      grades(
        """
        {
          "format": 2,
          "events": [
            { "type": "turn_started" },
            { "type": "repair_requested", "reason": "model reported an error finish reason" },
            { "type": "run_failed", "code": "model_error" }
          ],
          "predicateNames": [],
          "failedPredicates": [],
          "status": null,
          "terminal": "Failed"
        }
        """
          .trimIndent()
      )

    assertEquals(
      listOf(EnvelopeGrade.INVALID, EnvelopeGrade.NOT_EVALUATED),
      graded.responses.map { it.envelope },
    )
    assertEquals(mapOf("INVALID" to 1, "NOT_EVALUATED" to 1), graded.envelopeCounts)
    assertEquals(
      "model reported an error finish reason",
      graded.responses.first().envelopeReason,
    )
    assertEquals("model_error", graded.responses.last().envelopeReason)
    assertEquals(false, graded.invalidThenRepaired)
  }

  /** A run that failed after core accepted a response invents no further response. */
  @Test
  fun aRunThatFailedAfterItsTurnAnsweredInventsNoFurtherResponse() {
    val graded =
      grades(
        """
        {
          "format": 2,
          "events": [
            { "type": "turn_started" },
            { "type": "assistant_message", "actions": 1 },
            { "type": "action_completed", "toolName": "add_item", "outcome": "success" },
            { "type": "run_failed", "code": "store_unavailable" }
          ],
          "predicateNames": ["ledgerLength"],
          "failedPredicates": [],
          "status": null,
          "terminal": "Failed"
        }
        """
          .trimIndent()
      )

    assertEquals(listOf(EnvelopeGrade.VALID), graded.responses.map { it.envelope })
  }

  /** The same rule at the end of a trace: a run cancelled while a repair was pending owes one. */
  @Test
  fun aRunCancelledWhileARepairWasPendingOwesAResponse() {
    val graded =
      grades(
        """
        {
          "format": 2,
          "events": [
            { "type": "turn_started" },
            { "type": "repair_requested", "reason": "truncated" }
          ],
          "predicateNames": [],
          "failedPredicates": [],
          "status": null,
          "terminal": null
        }
        """
          .trimIndent()
      )

    assertEquals(
      listOf(EnvelopeGrade.INVALID, EnvelopeGrade.NOT_EVALUATED),
      graded.responses.map { it.envelope },
    )
    assertEquals(
      "the run ended before this turn produced a complete output",
      graded.responses.last().envelopeReason,
    )
  }

  /** The decoder's own reason for an envelope core repaired away, joined by order. */
  @Test
  fun aDecodeReasonIsJoinedOntoTheResponseCoreRepairedAway() {
    val graded =
      grades(
        """
        {
          "format": 2,
          "events": [
            { "type": "turn_started" },
            { "type": "repair_requested", "reason": "truncated" },
            { "type": "assistant_message", "actions": 0 }
          ],
          "predicateNames": [],
          "failedPredicates": [],
          "status": "passed",
          "terminal": "completed",
          "decodeReasons": ["the output stopped inside the envelope"]
        }
        """
          .trimIndent()
      )

    assertEquals(
      listOf("the output stopped inside the envelope", null),
      graded.responses.map { it.decodeReason },
    )
  }
}
