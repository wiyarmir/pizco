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
          "format": 1,
          "events": [
            { "type": "turn_started" },
            { "type": "response_completed", "finishReason": "ERROR", "actions": 0 },
            { "type": "repair_requested", "reason": "model reported an error finish reason" },
            { "type": "response_completed", "finishReason": "TOOL_CALLS", "actions": 1 },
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
          "format": 1,
          "events": [
            { "type": "turn_started" },
            { "type": "response_completed", "finishReason": "TOOL_CALLS", "actions": 1 },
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
          "format": 1,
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
      PizcoJson.parseToJsonElement(LlamaGradingBridge.grade("""{"format":2,"events":[]}"""))
        .jsonObject
    assertContains(assertNotNull(answer["invalid"]).jsonPrimitive.content, "format 2")
  }

  @Test
  fun aTraceThatIsNotJsonIsAValueRatherThanAThrow() {
    val answer = PizcoJson.parseToJsonElement(LlamaGradingBridge.grade("not json")).jsonObject
    assertContains(assertNotNull(answer["invalid"]).jsonPrimitive.content, "not readable")
  }
}
