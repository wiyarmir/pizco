package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.RetryHint
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.examples.dinner.DinnerErrorCodes
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.RecipeId
import es.wiyarmir.pizco.examples.dinner.RecipeSummary
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import es.wiyarmir.pizco.examples.dinner.SearchRecipesOutput
import es.wiyarmir.pizco.runtime.RunEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive

/** The gate's rules, fed events directly rather than through a session. */
class SaveGateTest {

  private val runId = RunId("run-1")
  private val key = ActionKey("key-1")
  private val actionId = ActionId("a1")

  private fun searchOutput(vararg ids: String) =
    PizcoJson.encodeToJsonElement(
      SearchRecipesOutput.serializer(),
      SearchRecipesOutput(
        ids.map { RecipeSummary(RecipeId(it), it, 20, listOf(RecipeTags.VEGETARIAN)) }
      ),
    )

  private fun started(toolName: String) = RunEvent.ActionStarted(runId, actionId, toolName, key)

  private fun completed(outcome: ToolOutcome) =
    RunEvent.ActionCompleted(runId, actionId, outcome, key)

  private suspend fun gateAfter(vararg events: RunEvent): SaveGate =
    SaveGate(servingsStated = true).also { gate -> events.forEach { gate.emit(it) } }

  @Test
  fun emptySearchResultLeavesCandidatesUnresolved() = runTest {
    val gate =
      gateAfter(
        started(DinnerToolNames.SEARCH),
        completed(ToolOutcome.Success(searchOutput())),
      )

    assertFalse(gate.candidatesResolved)
    assertFalse(gate.saveAppropriate())
  }

  @Test
  fun oneRecipeResolvesCandidates() = runTest {
    val gate =
      gateAfter(
        started(DinnerToolNames.SEARCH),
        completed(ToolOutcome.Success(searchOutput("veg-caprese-salad"))),
      )

    assertTrue(gate.candidatesResolved)
    assertTrue(gate.saveAppropriate())
  }

  @Test
  fun getRecipeSuccessResolvesCandidates() = runTest {
    val gate =
      gateAfter(
        started(DinnerToolNames.GET_RECIPE),
        completed(ToolOutcome.Success(JsonPrimitive("any recipe"))),
      )

    assertTrue(gate.candidatesResolved)
  }

  @Test
  fun failedSearchLeavesCandidatesUnresolved() = runTest {
    val gate =
      gateAfter(
        started(DinnerToolNames.SEARCH),
        completed(
          ToolOutcome.Failure(DinnerErrorCodes.RECIPE_NOT_FOUND, "no such recipe", RetryHint.NEVER)
        ),
      )

    assertFalse(gate.candidatesResolved)
  }

  @Test
  fun completionForAnUnknownActionKeyIsIgnored() = runTest {
    val gate = gateAfter(completed(ToolOutcome.Success(searchOutput("veg-caprese-salad"))))

    assertFalse(gate.candidatesResolved)
  }

  @Test
  fun anUndecodableSearchOutputIsRecordedAsEvidence() = runTest {
    val gate =
      gateAfter(
        started(DinnerToolNames.SEARCH),
        completed(ToolOutcome.Success(JsonPrimitive("not a search result"))),
      )

    assertFalse(gate.candidatesResolved)
    assertEquals(true, gate.evidence()["decodeFailure"])
  }

  @Test
  fun onlyAnAnsweredServingsClarificationMakesServingsKnown() {
    val gate = SaveGate(servingsStated = false)

    gate.clarificationAnswered("count")
    gate.clarificationAnswered("diet")

    assertFalse(gate.servingsKnown)

    gate.clarificationAnswered("servings")

    assertTrue(gate.servingsKnown)
    assertEquals(true, gate.evidence()["servingsFromClarification"])
  }
}
