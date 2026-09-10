package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioAdapters
import es.wiyarmir.pizco.evaluation.ScenarioRunner
import es.wiyarmir.pizco.evaluation.ScenarioStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

class DeterministicPlannerTest {

  private fun task(json: String): Scenario = PizcoJson.decodeFromString(Scenario.serializer(), json)

  private val baselineAdapters = ScenarioAdapters { DeterministicPlanner.adapterFor(it.scenario) }

  private val withBaseline =
    task(
      """
      {
        "id": "sample-baseline",
        "version": 1,
        "catalogue": "recipes-v1",
        "category": "straightforward",
        "baseline": {
          "planId": "week-1",
          "tags": ["vegetarian"],
          "maxPrepMinutes": 30,
          "count": 3,
          "servings": 2
        },
        "conversation": [{ "user": "Plan three vegetarian dinners for two." }],
        "expected": {
          "outcome": "completed",
          "planCount": 1,
          "planId": "week-1",
          "recipeCount": 3,
          "distinctRecipes": true,
          "servings": 2,
          "tags": ["vegetarian"],
          "revision": 1,
          "committedSaveOperations": 1
        }
      }
      """
    )

  private val withoutBaseline =
    task(
      """
      {
        "id": "sample-no-baseline",
        "version": 1,
        "catalogue": "recipes-v1",
        "conversation": [{ "user": "Plan three vegetarian dinners for two." }],
        "expected": { "outcome": "completed" }
      }
      """
    )

  private val baselineOverExistingPlan =
    task(
      """
      {
        "id": "sample-baseline-revision-2",
        "version": 1,
        "catalogue": "recipes-v1",
        "initialState": {
          "plans": [
            {
              "planId": "week-1",
              "servings": 4,
              "recipeIds": ["veg-caprese-salad"],
              "revision": 2
            }
          ]
        },
        "baseline": {
          "planId": "week-1",
          "tags": ["vegetarian"],
          "maxPrepMinutes": 30,
          "count": 3,
          "servings": 2
        },
        "conversation": [{ "user": "Replace the plan with three vegetarian dinners for two." }],
        "expected": {
          "outcome": "completed",
          "planId": "week-1",
          "recipeCount": 3,
          "servings": 2,
          "revision": 3,
          "committedSaveOperations": 1
        }
      }
      """
    )

  @Test
  fun baselineTaskPassesThroughTheRunner() = runTest {
    val report = ScenarioRunner(baselineAdapters).run(withBaseline)

    assertEquals(ScenarioStatus.PASSED, report.status, report.predicates.toString())
    assertEquals(1, report.ledger.size)
    val committed = report.ledger.single()
    assertEquals(1, committed.revision)
    assertEquals(2, committed.servings)
    assertEquals(3, committed.recipeIds.size)
    assertEquals(committed.recipeIds.distinct(), committed.recipeIds)
    assertEquals(emptyList(), report.driverViolations)
  }

  @Test
  fun taskWithoutABaselineBlockIsSkipped() = runTest {
    assertNull(DeterministicPlanner.adapterFor(withoutBaseline))

    val report = ScenarioRunner(baselineAdapters).run(withoutBaseline)

    assertEquals(ScenarioStatus.SKIPPED, report.status)
    assertEquals("no adapter for scenario", report.skipReason)
  }

  @Test
  fun baselineSavesFromTheInitialPlanRevision() = runTest {
    val report = ScenarioRunner(baselineAdapters).run(baselineOverExistingPlan)

    assertEquals(ScenarioStatus.PASSED, report.status, report.predicates.toString())
    assertEquals(3, report.ledger.single().revision)
  }
}
