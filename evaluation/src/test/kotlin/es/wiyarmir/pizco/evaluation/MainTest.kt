package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.evaluation.drivers.ScriptedDrivers
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer

class MainTest {
  private val scenariosDir = Paths.get(System.getProperty("scenarios.dir") ?: "scenarios")

  @Test
  fun parsesScenariosOnlyAndReport() {
    val result =
      parseArgs(
        arrayOf(
          "--scenarios",
          "evaluation/scenarios",
          "--only",
          "01-three-vegetarian-dinners",
          "--only",
          "02-something",
          "--report",
          "out/report.json",
        )
      )

    val parsed = result as ParseResult.Parsed
    assertEquals(Paths.get("evaluation/scenarios"), parsed.args.scenarios)
    assertEquals(setOf("01-three-vegetarian-dinners", "02-something"), parsed.args.only)
    assertEquals(Paths.get("out/report.json"), parsed.args.report)
  }

  @Test
  fun missingScenariosIsUsageError() {
    val result = parseArgs(arrayOf("--only", "01-three-vegetarian-dinners"))

    val invalid = result as ParseResult.Invalid
    assertContains(invalid.message, "--scenarios")
  }

  @Test
  fun unknownFlagIsUsageError() {
    val result = parseArgs(arrayOf("--scenarios", "evaluation/scenarios", "--bogus", "x"))

    val invalid = result as ParseResult.Invalid
    assertContains(invalid.message, "unknown argument")
  }

  @Test
  fun scenarioReportRoundTripsThroughReportJson() = runTest {
    val scenario = ScenarioFiles.load(scenariosDir.resolve("01-three-vegetarian-dinners.json"))
    val report = ScenarioRunner(ScriptedDrivers).run(scenario)

    val encoded =
      ReportJson.encodeToString(ListSerializer(ScenarioReport.serializer()), listOf(report))

    assertContains(encoded, "\"pizcoVersion\"")
    val decoded = ReportJson.decodeFromString(ListSerializer(ScenarioReport.serializer()), encoded)
    assertEquals(listOf(report), decoded)
    assertTrue(decoded.single().status == ScenarioStatus.PASSED)
  }
}
