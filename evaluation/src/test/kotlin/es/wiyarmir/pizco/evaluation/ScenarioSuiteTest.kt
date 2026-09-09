package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.evaluation.drivers.ScriptedDrivers
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class ScenarioSuiteTest {
  private val scenariosDir = Paths.get(System.getProperty("scenarios.dir") ?: "scenarios")
  private val scenarios = ScenarioFiles.loadAll(scenariosDir)

  private suspend fun reports(): List<ScenarioReport> {
    val runner = ScenarioRunner(ScriptedDrivers)
    return scenarios.map { runner.run(it) }
  }

  @Test
  fun everyScenarioHasADriver() {
    assertEquals(ScriptedDrivers.ids, scenarios.map { it.id }.toSet())
  }

  @Test
  fun allScenariosPass() = runTest {
    val failures =
      reports()
        .filter { it.status != ScenarioStatus.PASSED }
        .map { report ->
          val failed = report.predicates.filter { !it.passed }.map { "${it.name}: ${it.detail}" }
          "${report.scenarioId} ${report.status} terminal=${report.terminal} " +
            "predicates=$failed violations=${report.driverViolations}"
        }

    assertTrue(failures.isEmpty(), failures.joinToString("\n"))
  }

  @Test
  fun noScenarioIsSkipped() = runTest {
    val skipped = reports().filter { it.status == ScenarioStatus.SKIPPED }

    assertTrue(
      skipped.isEmpty(),
      skipped.joinToString("\n") { "${it.scenarioId}: ${it.skipReason}" },
    )
  }
}
