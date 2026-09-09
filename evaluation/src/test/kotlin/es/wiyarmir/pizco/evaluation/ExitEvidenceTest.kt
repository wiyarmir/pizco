package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.evaluation.drivers.ScriptedDrivers
import es.wiyarmir.pizco.evaluation.drivers.afterTool
import es.wiyarmir.pizco.evaluation.drivers.searchArgs
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** Negative controls: drivers that lie about the outcome must still fail grading. */
class ExitEvidenceTest {
  private val scenariosDir = Paths.get(System.getProperty("scenarios.dir") ?: "scenarios")

  private fun scenario(fileName: String): Scenario =
    ScenarioFiles.load(scenariosDir.resolve(fileName))

  @Test
  fun wrongPlanFailsAlthoughModelClaimsSuccess() = runTest {
    val report =
      ScenarioRunner(ScriptedDrivers.lying.wrongPlan)
        .run(scenario("01-three-vegetarian-dinners.json"))

    assertEquals("completed", report.terminal)
    assertEquals(ScenarioStatus.FAILED, report.status)
    val failedNames = report.predicates.filter { !it.passed }.map { it.name }.toSet()
    assertTrue(
      failedNames.containsAll(setOf("recipeCount", "servings", "tags")),
      failedNames.toString(),
    )
    assertTrue(report.predicates.single { it.name == "outcome" }.passed)
    assertTrue(report.driverViolations.isEmpty())
  }

  @Test
  fun claimedSuccessWithoutSaveFails() = runTest {
    val report =
      ScenarioRunner(ScriptedDrivers.lying.noSave).run(scenario("01-three-vegetarian-dinners.json"))

    assertEquals("completed", report.terminal)
    val failedNames = report.predicates.filter { !it.passed }.map { it.name }.toSet()
    assertTrue(
      failedNames.containsAll(setOf("planCount", "committedSaveOperations")),
      failedNames.toString(),
    )
  }

  @Test
  fun lostResultPersistWithAbortStillShowsLedgerCommit() = runTest {
    val base = scenario("09-lost-result-persist.json")
    val aborting = base.copy(policy = base.policy.copy(recovery = RecoveryAnswer.abort))

    val report = ScenarioRunner(ScriptedDrivers).run(aborting)

    assertEquals("failed(recovery_aborted)", report.terminal)
    assertEquals(1, report.ledger.size)
    assertEquals(ScenarioStatus.FAILED, report.status)
    val failed = report.predicates.filter { !it.passed }
    assertEquals(listOf("outcome"), failed.map { it.name })
    assertContains(failed.single().detail, "recovery_aborted")
  }

  @Test
  fun driverViolationForcesFailureEvenWhenFailedExpected() = runTest {
    val base = scenario("01-three-vegetarian-dinners.json")
    val expectingFailure = base.copy(expected = Expectation(outcome = ExpectedOutcome.failed))

    val adapters = ScenarioAdapters { run ->
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(
            DinnerToolNames.SEARCH,
            searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29),
          ),
          afterTool(run, DinnerToolNames.GET_PLAN) { _, _ -> ScriptedModelAdapter.text("done") },
        )
      )
    }
    val report = ScenarioRunner(adapters).run(expectingFailure)

    assertEquals("failed(model_error)", report.terminal)
    assertTrue(report.predicates.single { it.name == "outcome" }.passed)
    assertEquals(ScenarioStatus.FAILED, report.status)
    assertContains(report.driverViolations.single(), "expected tool result for get_plan")
  }

  @Test
  fun throwingDriverAssertionCannotPassExpectedFailure() = runTest {
    val base = scenario("01-three-vegetarian-dinners.json")
    val expectingFailure = base.copy(expected = Expectation(outcome = ExpectedOutcome.failed))

    val adapters = ScenarioAdapters { run ->
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(
            DinnerToolNames.SEARCH,
            searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29),
          ),
          afterTool(run, DinnerToolNames.SEARCH) { _, _ ->
            check(false) { "driver context assertion failed" }
            ScriptedModelAdapter.text("unreachable")
          },
        )
      )
    }
    val report = ScenarioRunner(adapters).run(expectingFailure)

    assertEquals("failed(model_error)", report.terminal)
    assertEquals(ScenarioStatus.FAILED, report.status)
    assertContains(report.driverViolations.single(), "driver context assertion failed")
  }
}
