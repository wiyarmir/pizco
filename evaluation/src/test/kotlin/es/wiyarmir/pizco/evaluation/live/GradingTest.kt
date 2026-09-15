package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.evaluation.PredicateResult
import es.wiyarmir.pizco.model.FinishReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The three facts of design §6.2, graded from synthetic event sequences.
 *
 * Every case here is a sequence the runtime really produces: the repair loop lives inside one turn,
 * a rejected argument set is a `ToolResult` the model sees, and a cancelled run leaves a turn open
 * with no completion behind it.
 */
class GradingTest {

  private val predicates =
    listOf(
      PredicateResult("outcome", passed = true, detail = "ok"),
      PredicateResult("servings", passed = false, detail = "expected 4, found 2"),
    )

  private fun grades(
    events: List<GradeEvent>,
    predicates: List<PredicateResult> = this.predicates,
    status: AttemptStatus? = AttemptStatus.FAILED,
    terminal: String? = "completed",
  ) = Grading.grade(events, predicates, status, terminal)

  @Test
  fun anInvalidEnvelopeFollowedByARepairKeepsBothFacts() {
    val graded =
      grades(
        listOf(
          GradeEvent.TurnStarted,
          GradeEvent.ResponseCompleted(FinishReason.ERROR, actions = 0),
          GradeEvent.RepairRequested("model reported an error finish reason"),
          GradeEvent.ResponseCompleted(FinishReason.TOOL_CALLS, actions = 1),
          GradeEvent.ActionCompleted("save_plan", "success"),
        ),
        status = AttemptStatus.PASSED,
      )

    assertEquals(
      listOf(EnvelopeGrade.INVALID, EnvelopeGrade.VALID),
      graded.responses.map { it.envelope },
      "the invalid response is kept beside the repaired one, not replaced by it",
    )
    assertEquals(
      "model reported an error finish reason",
      graded.responses.first().envelopeReason,
    )
    assertEquals(ArgumentGrade.NA, graded.responses.first().arguments)
    assertEquals(ArgumentGrade.VALID, graded.responses.last().arguments)
    assertTrue(graded.invalidThenRepaired)
    assertEquals(mapOf("INVALID" to 1, "VALID" to 1), graded.envelopeCounts)
    assertEquals(mapOf("NA" to 1, "VALID" to 1), graded.argumentCounts)
    assertEquals(
      listOf("save_plan: completed(success)"),
      graded.responses.last().effect.policyOutcomes,
    )
    assertEquals(AttemptStatus.PASSED, graded.final.status)
  }

  @Test
  fun anInvalidEnvelopeThatWasNeverRepairedIsNotCountedAsRepaired() {
    val graded =
      grades(
        listOf(
          GradeEvent.TurnStarted,
          GradeEvent.ResponseCompleted(FinishReason.LENGTH, actions = 0),
          GradeEvent.RepairRequested("truncated"),
        )
      )

    assertEquals(listOf(EnvelopeGrade.INVALID), graded.responses.map { it.envelope })
    assertEquals("truncated", graded.responses.single().envelopeReason)
    assertEquals(
      false,
      graded.invalidThenRepaired,
      "a repair was asked for but no further response arrived, so nothing was repaired",
    )
  }

  @Test
  fun anInvalidEnvelopeWithNoRepairRequestStillRecordsTheFinishReason() {
    val graded =
      grades(
        listOf(
          GradeEvent.TurnStarted,
          GradeEvent.ResponseCompleted(FinishReason.ERROR, actions = 0),
        )
      )

    assertEquals(EnvelopeGrade.INVALID, graded.responses.single().envelope)
    val reason = assertNotNull(graded.responses.single().envelopeReason)
    assertTrue(reason.contains("ERROR"), reason)
    assertTrue(reason.contains("no repair"), reason)
  }

  @Test
  fun aTurnCancelledBeforeAnyCompleteOutputIsNotEvaluated() {
    val graded =
      grades(
        listOf(
          GradeEvent.TurnStarted,
          GradeEvent.ResponseCompleted(FinishReason.TOOL_CALLS, actions = 1),
          GradeEvent.ActionCompleted("search_recipes", "success"),
          GradeEvent.TurnStarted,
        ),
        status = null,
        terminal = null,
      )

    assertEquals(
      listOf(EnvelopeGrade.VALID, EnvelopeGrade.NOT_EVALUATED),
      graded.responses.map { it.envelope },
    )
    val open = graded.responses.last()
    assertEquals(ArgumentGrade.NA, open.arguments)
    assertEquals(emptyList(), open.effect.policyOutcomes)
    assertEquals(1, graded.envelopeCounts["NOT_EVALUATED"])
  }

  @Test
  fun anAdapterFailureIsAResponseThatWasNotEvaluated() {
    val graded =
      grades(
        listOf(GradeEvent.TurnStarted, GradeEvent.ResponseFailed("transport")),
        status = null,
        terminal = "failed(transport)",
      )

    assertEquals(EnvelopeGrade.NOT_EVALUATED, graded.responses.single().envelope)
    assertEquals("transport", graded.responses.single().envelopeReason)
    assertEquals("failed(transport)", graded.final.terminal)
  }

  @Test
  fun schemaInvalidArgumentsAreGradedApartFromTheEnvelopeAndFromAFailedPredicate() {
    val graded =
      grades(
        listOf(
          GradeEvent.TurnStarted,
          GradeEvent.ResponseCompleted(FinishReason.TOOL_CALLS, actions = 1),
          GradeEvent.ActionRejected(
            "save_plan",
            "schema_invalid",
            "schema violations: servings: expected integer, recipeIds: required",
          ),
        )
      )

    val response = graded.responses.single()
    assertEquals(
      EnvelopeGrade.VALID,
      response.envelope,
      "the envelope was well formed; only the arguments inside it were not",
    )
    assertEquals(ArgumentGrade.SCHEMA_INVALID, response.arguments)
    assertEquals(
      listOf("servings: expected integer", "recipeIds: required"),
      response.argumentViolations,
    )
    assertEquals(listOf("save_plan: rejected(schema_invalid)"), response.effect.policyOutcomes)
    assertEquals(
      emptyList(),
      response.effect.predicateRefs,
      "a rejected action changed nothing, so it points at no domain predicate",
    )
    assertEquals(
      listOf("servings"),
      graded.final.failedPredicates,
      "the failed predicate is a domain fact of the attempt, never the argument grade",
    )
  }

  @Test
  fun aPolicyDeniedActionIsAnEffectOutcomeWithValidArguments() {
    val graded =
      grades(
        listOf(
          GradeEvent.TurnStarted,
          GradeEvent.ResponseCompleted(FinishReason.TOOL_CALLS, actions = 1),
          GradeEvent.ActionRejected("save_plan", "policy_denied", "saving is denied for this task"),
        ),
        predicates = listOf(PredicateResult("outcome", passed = true, detail = "ok")),
        status = AttemptStatus.PASSED,
      )

    val response = graded.responses.single()
    assertEquals(ArgumentGrade.VALID, response.arguments)
    assertEquals(emptyList(), response.argumentViolations)
    assertEquals(listOf("save_plan: rejected(policy_denied)"), response.effect.policyOutcomes)
  }

  @Test
  fun aDispatchedEffectPointsAtTheAttemptsPredicatesWithoutCopyingTheirVerdicts() {
    val graded =
      grades(
        listOf(
          GradeEvent.TurnStarted,
          GradeEvent.ResponseCompleted(FinishReason.TOOL_CALLS, actions = 1),
          GradeEvent.ActionCompleted("save_plan", "failure(conflict)"),
          GradeEvent.ActionDeduplicated("save_plan"),
        )
      )

    val effect = graded.responses.single().effect
    assertEquals(
      listOf("save_plan: completed(failure(conflict))", "save_plan: deduplicated"),
      effect.policyOutcomes,
    )
    assertEquals(listOf("outcome", "servings"), effect.predicateRefs)
  }

  @Test
  fun aTextOnlyResponseHasNoArgumentsToGrade() {
    val graded =
      grades(
        listOf(
          GradeEvent.TurnStarted,
          GradeEvent.ResponseCompleted(FinishReason.STOP, actions = 0),
        ),
        status = AttemptStatus.PASSED,
      )

    assertEquals(EnvelopeGrade.VALID, graded.responses.single().envelope)
    assertEquals(ArgumentGrade.NA, graded.responses.single().arguments)
  }

  @Test
  fun anAskUserResponseIsAValidEnvelope() {
    val graded =
      grades(
        listOf(
          GradeEvent.TurnStarted,
          GradeEvent.ResponseCompleted(FinishReason.ASK_USER, actions = 0),
        ),
        status = AttemptStatus.HUMAN_REVIEW,
      )

    assertEquals(EnvelopeGrade.VALID, graded.responses.single().envelope)
    assertEquals(AttemptStatus.HUMAN_REVIEW, graded.final.status)
  }

  @Test
  fun anEnvelopeCoreRepairedWithoutAnErrorFinishReasonIsStillInvalid() {
    val graded =
      grades(
        listOf(
          GradeEvent.TurnStarted,
          GradeEvent.ResponseCompleted(FinishReason.TOOL_CALLS, actions = 2),
          GradeEvent.RepairRequested("batch of 2 actions rejected; send one action per turn"),
          GradeEvent.ResponseCompleted(FinishReason.TOOL_CALLS, actions = 1),
          GradeEvent.ActionCompleted("search_recipes", "success"),
        ),
        status = AttemptStatus.PASSED,
      )

    assertEquals(
      listOf(EnvelopeGrade.INVALID, EnvelopeGrade.VALID),
      graded.responses.map { it.envelope },
      "core asked for a repair, so the envelope it repaired away was not a valid one",
    )
    assertTrue(graded.invalidThenRepaired)
  }

  @Test
  fun anAttemptWithNoEventsAtAllGradesNothing() {
    val graded = grades(emptyList(), status = null, terminal = null)

    assertEquals(emptyList(), graded.responses)
    assertEquals(emptyMap(), graded.envelopeCounts)
    assertEquals(false, graded.invalidThenRepaired)
  }
}
