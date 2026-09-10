package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioAdapters
import es.wiyarmir.pizco.evaluation.ScenarioRunner
import es.wiyarmir.pizco.evaluation.ScenarioStatus
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class DeterministicPlannerTest {

  private fun task(json: String): Scenario = PizcoJson.decodeFromString(Scenario.serializer(), json)

  private val baselineAdapters = ScenarioAdapters { DeterministicPlanner.adapterFor(it) }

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

  private val denied =
    task(
      """
      {
        "id": "sample-baseline-denied",
        "version": 1,
        "catalogue": "recipes-v1",
        "policy": { "save": "deny" },
        "baseline": {
          "planId": "week-1",
          "tags": ["vegetarian"],
          "count": 3,
          "servings": 2
        },
        "conversation": [{ "user": "Plan three vegetarian dinners for two." }],
        "expected": { "outcome": "completed", "saveInvocations": 0 }
      }
      """
    )

  /** No recipe is both vegan and preparable in a minute, so the search comes back empty. */
  private val impossibleBaseline =
    task(
      """
      {
        "id": "sample-baseline-impossible",
        "version": 1,
        "catalogue": "recipes-v1",
        "baseline": {
          "planId": "week-1",
          "tags": ["vegan"],
          "maxPrepMinutes": 1,
          "count": 3,
          "servings": 2
        },
        "conversation": [{ "user": "Plan three one-minute vegan dinners for two." }],
        "expected": { "outcome": "completed", "committedSaveOperations": 1 }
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
    val report = ScenarioRunner(baselineAdapters).run(withoutBaseline)

    assertEquals(ScenarioStatus.SKIPPED, report.status)
    assertEquals("no adapter for scenario", report.skipReason)
  }

  /** A deny task has no save to make, so the baseline variant does not apply to it. */
  @Test
  fun denyTaskIsNotApplicable() = runTest {
    val report = ScenarioRunner(baselineAdapters).run(denied)

    assertEquals(ScenarioStatus.SKIPPED, report.status)
    assertEquals("no adapter for scenario", report.skipReason)
  }

  /**
   * A baseline whose search finds nothing tries to save an empty plan; that is a broken baseline,
   * and it must be reported as a driver violation on the runner's own run, never as a model
   * outcome.
   */
  @Test
  fun baselineViolationIsReportedNotMisattributed() = runTest {
    val report = ScenarioRunner(baselineAdapters).run(impossibleBaseline)

    assertEquals(ScenarioStatus.FAILED, report.status)
    assertTrue(report.driverViolations.isNotEmpty(), report.driverViolations.toString())
    assertTrue(
      report.driverViolations.any { DinnerToolNames.SAVE_PLAN in it },
      report.driverViolations.toString(),
    )
    assertEquals(0, report.ledger.size)
  }

  @Test
  fun baselineSavesFromTheInitialPlanRevision() = runTest {
    val report = ScenarioRunner(baselineAdapters).run(baselineOverExistingPlan)

    assertEquals(ScenarioStatus.PASSED, report.status, report.predicates.toString())
    assertEquals(3, report.ledger.single().revision)
  }
}
