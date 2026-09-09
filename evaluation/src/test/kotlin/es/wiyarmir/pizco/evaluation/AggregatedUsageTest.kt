package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.evaluation.drivers.ScriptedDrivers
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

/** Usage aggregation across runs: each `send`/`resume`/`recover` sequence is one run. */
class AggregatedUsageTest {
  private val scenariosDir = Paths.get(System.getProperty("scenarios.dir") ?: "scenarios")

  private fun scenario(fileName: String): Scenario =
    ScenarioFiles.load(scenariosDir.resolve(fileName))

  @Test
  fun twoSendsSumAcrossRuns() = runTest {
    val report = ScenarioRunner(ScriptedDrivers).run(scenario("06-clarify-servings.json"))

    assertEquals(2, report.usageByRun.size)
    assertEquals(report.usageByRun.sumOf { it.usage.toolCalls }, report.totalUsage.toolCalls)
    assertEquals(report.usageByRun.sumOf { it.usage.turns }, report.totalUsage.turns)
  }

  @Test
  fun confirmationRunIsCountedOnce() = runTest {
    val report =
      ScenarioRunner(ScriptedDrivers).run(scenario("02-save-with-confirmation-approved.json"))

    assertEquals(1, report.usageByRun.size)
    assertEquals(2, report.totalUsage.toolCalls)
  }

  @Test
  fun recoveryRunIsCountedOnce() = runTest {
    val report = ScenarioRunner(ScriptedDrivers).run(scenario("09-lost-result-persist.json"))

    assertEquals(1, report.usageByRun.size)
  }
}
