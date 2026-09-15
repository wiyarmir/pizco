package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.evaluation.drivers.ScriptedDrivers
import es.wiyarmir.pizco.evaluation.live.CompareDimension
import es.wiyarmir.pizco.evaluation.live.CompareParseResult
import es.wiyarmir.pizco.evaluation.live.DeterministicPlanner
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.EndpointResult
import es.wiyarmir.pizco.evaluation.live.LiveEndpoint
import es.wiyarmir.pizco.evaluation.live.LiveParseResult
import es.wiyarmir.pizco.evaluation.live.ReportWriter
import es.wiyarmir.pizco.evaluation.live.RunSet
import es.wiyarmir.pizco.evaluation.live.Variant
import es.wiyarmir.pizco.evaluation.live.parseCompareArgs
import es.wiyarmir.pizco.evaluation.live.parseLiveArgs
import es.wiyarmir.pizco.evaluation.live.resolveEndpoint
import es.wiyarmir.pizco.evaluation.live.runCompare
import es.wiyarmir.pizco.evaluation.live.runLive
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.io.path.notExists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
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
  fun parseArgsAcceptsAdapterHttp() {
    val scripted = parseArgs(arrayOf("--scenarios", "evaluation/scenarios")) as ParseResult.Parsed
    assertEquals(AdapterChoice.SCRIPTED, scripted.args.adapter, "scripted is the default")

    val http =
      parseArgs(arrayOf("--scenarios", "evaluation/scenarios", "--adapter", "http"))
        as ParseResult.Parsed
    assertEquals(AdapterChoice.HTTP, http.args.adapter)
  }

  @Test
  fun unknownAdapterIsUsageError() {
    val result = parseArgs(arrayOf("--scenarios", "evaluation/scenarios", "--adapter", "psychic"))

    val invalid = result as ParseResult.Invalid
    assertContains(invalid.message, "psychic")
    assertContains(invalid.message, "scripted or http")
  }

  @Test
  fun httpAdapterWithoutEnvIsUsageErrorNamingVariables() {
    val result = buildHttpAdapter(emptyMap())

    val invalid = result as AdapterResult.Invalid
    for (variable in listOf("PIZCO_HTTP_BASE_URL", "PIZCO_HTTP_MODEL", "PIZCO_HTTP_API_KEY")) {
      assertContains(invalid.message, variable)
    }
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

/**
 * The `live` and `compare` subcommands of M2.2 §6. Parsing and configuration are pure functions
 * over an argument list and an environment map, so nothing here needs a process environment; the
 * end-to-end case is the `baseline` variant, which reaches no server at all.
 */
class LiveCliTest {

  private fun capturingStderr(block: () -> Int): Pair<Int, String> {
    val buffer = ByteArrayOutputStream()
    val original = System.err
    System.setErr(PrintStream(buffer, true))
    return try {
      block() to buffer.toString()
    } finally {
      System.setErr(original)
    }
  }

  private fun baselineTask(id: String = "sample-baseline", budgets: String = "") =
    """
    {
      "id": "$id",
      $budgets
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

  private fun taskDir(): Path {
    val dir = createTempDirectory("pizco-live-tasks")
    dir.resolve("sample-baseline.json").writeText(baselineTask())
    return dir
  }

  @Test
  fun parsesLiveArguments() {
    val parsed =
      parseLiveArgs(
        listOf(
          "--tasks",
          "evaluation/tasks",
          "--model",
          "qwen3:8b",
          "--variant",
          "state-dependent",
          "--repeats",
          "5",
          "--out",
          "reports/set",
          "--seed-base",
          "42",
        )
      )
        as LiveParseResult.Parsed

    assertEquals(Paths.get("evaluation/tasks"), parsed.args.tasks)
    assertEquals("qwen3:8b", parsed.args.model)
    assertEquals(Variant.STATE_DEPENDENT_TOOLS, parsed.args.variant)
    assertEquals(5, parsed.args.repeats)
    assertEquals(Paths.get("reports/set"), parsed.args.out)
    assertEquals(42, parsed.args.seedBase)
  }

  @Test
  fun liveDefaultsToThreeRepeatsAndSeedBaseOne() {
    val parsed =
      parseLiveArgs(listOf("--tasks", "t", "--variant", "baseline", "--out", "o"))
        as LiveParseResult.Parsed

    assertEquals(3, parsed.args.repeats)
    assertEquals(1, parsed.args.seedBase)
    assertEquals(Variant.BASELINE, parsed.args.variant)
    assertNull(parsed.args.model, "the baseline names no model")
  }

  @Test
  fun baselineIgnoresAModelThatWasGivenAnyway() {
    val parsed =
      parseLiveArgs(
        listOf("--tasks", "t", "--variant", "baseline", "--model", "qwen", "--out", "o")
      )
        as LiveParseResult.Parsed

    assertNull(parsed.args.model)
  }

  @Test
  fun liveWithoutModelIsUsageError() {
    val invalid =
      parseLiveArgs(listOf("--tasks", "t", "--variant", "all", "--out", "o"))
        as LiveParseResult.Invalid

    assertContains(invalid.message, "--model")
  }

  @Test
  fun liveWithoutTasksOrOutOrVariantIsUsageError() {
    assertContains(
      (parseLiveArgs(listOf("--variant", "baseline", "--out", "o")) as LiveParseResult.Invalid)
        .message,
      "--tasks",
    )
    assertContains(
      (parseLiveArgs(listOf("--tasks", "t", "--variant", "baseline")) as LiveParseResult.Invalid)
        .message,
      "--out",
    )
    assertContains(
      (parseLiveArgs(listOf("--tasks", "t", "--out", "o")) as LiveParseResult.Invalid).message,
      "--variant",
    )
  }

  @Test
  fun unknownVariantIsUsageError() {
    val invalid =
      parseLiveArgs(listOf("--tasks", "t", "--variant", "psychic", "--out", "o"))
        as LiveParseResult.Invalid

    assertContains(invalid.message, "psychic")
    assertContains(invalid.message, "all, state-dependent or baseline")
  }

  @Test
  fun nonPositiveRepeatsIsUsageError() {
    val invalid =
      parseLiveArgs(listOf("--tasks", "t", "--variant", "baseline", "--out", "o", "--repeats", "0"))
        as LiveParseResult.Invalid

    assertContains(invalid.message, "--repeats")
  }

  @Test
  fun parsesCompareArguments() {
    val parsed =
      parseCompareArgs(
        listOf(
          "--dimension",
          "variant",
          "--sets",
          "reports/a",
          "reports/b",
          "reports/c",
          "--out",
          "reports/COMPARE.md",
          "--allow-incompatible",
        )
      )
        as CompareParseResult.Parsed

    assertEquals(CompareDimension.variant, parsed.args.dimension)
    assertEquals(listOf("reports/a", "reports/b", "reports/c").map(Paths::get), parsed.args.sets)
    assertEquals(Paths.get("reports/COMPARE.md"), parsed.args.out)
    assertTrue(parsed.args.allowIncompatible)
  }

  @Test
  fun compareDefaultsToRefusingIncompatibleSets() {
    val parsed =
      parseCompareArgs(listOf("--dimension", "model", "--sets", "a", "b", "--out", "c.md"))
        as CompareParseResult.Parsed

    assertEquals(CompareDimension.model, parsed.args.dimension)
    assertTrue(!parsed.args.allowIncompatible)
  }

  @Test
  fun compareWithFewerThanTwoSetsIsUsageError() {
    val invalid =
      parseCompareArgs(listOf("--dimension", "model", "--sets", "a", "--out", "c.md"))
        as CompareParseResult.Invalid

    assertContains(invalid.message, "two")
  }

  @Test
  fun unknownDimensionIsUsageError() {
    val invalid =
      parseCompareArgs(listOf("--dimension", "vibes", "--sets", "a", "b", "--out", "c.md"))
        as CompareParseResult.Invalid

    assertContains(invalid.message, "vibes")
    assertContains(invalid.message, "model, variant or mode")
  }

  @Test
  fun unconfiguredLiveIsUsageErrorNamingTheVariables() {
    val args =
      (parseLiveArgs(listOf("--tasks", "t", "--model", "qwen", "--variant", "all", "--out", "o"))
          as LiveParseResult.Parsed)
        .args

    val invalid = resolveEndpoint(args, emptyMap()) as EndpointResult.Invalid

    for (variable in listOf("PIZCO_HTTP_BASE_URL", "PIZCO_HTTP_MODEL", "PIZCO_HTTP_API_KEY")) {
      assertContains(invalid.message, variable)
    }
  }

  @Test
  fun modelMismatchIsUsageErrorNamingBothValues() {
    val args =
      (parseLiveArgs(listOf("--tasks", "t", "--model", "qwen", "--variant", "all", "--out", "o"))
          as LiveParseResult.Parsed)
        .args

    val invalid =
      resolveEndpoint(
        args,
        mapOf(
          "PIZCO_HTTP_BASE_URL" to "http://localhost:11434/v1",
          "PIZCO_HTTP_MODEL" to "llama3",
        ),
      )
        as EndpointResult.Invalid

    assertContains(invalid.message, "llama3")
    assertContains(invalid.message, "qwen")
  }

  @Test
  fun configuredLiveResolvesTheEndpointIncludingTheOptionalKey() {
    val args =
      (parseLiveArgs(listOf("--tasks", "t", "--model", "qwen", "--variant", "all", "--out", "o"))
          as LiveParseResult.Parsed)
        .args

    val resolved =
      resolveEndpoint(
        args,
        mapOf(
          "PIZCO_HTTP_BASE_URL" to "http://localhost:11434/v1",
          "PIZCO_HTTP_MODEL" to "qwen",
          "PIZCO_HTTP_API_KEY" to "secret",
        ),
      )
        as EndpointResult.Resolved

    assertEquals(
      LiveEndpoint("http://localhost:11434/v1", "qwen", "secret"),
      resolved.endpoint,
    )
  }

  @Test
  fun baselineReadsNoEnvironment() {
    val args =
      (parseLiveArgs(listOf("--tasks", "t", "--variant", "baseline", "--out", "o"))
          as LiveParseResult.Parsed)
        .args

    assertNull((resolveEndpoint(args, emptyMap()) as EndpointResult.Resolved).endpoint)
  }

  @Test
  fun missingTaskDirectoryIsExitTwo() {
    val out = createTempDirectory("pizco-live-out")

    assertEquals(
      2,
      runLive(
        listOf("--tasks", out.resolve("nope").toString(), "--variant", "baseline", "--out", "$out"),
        emptyMap(),
      ),
    )
  }

  @Test
  fun emptyTaskDirectoryIsExitTwo() {
    val tasks = createTempDirectory("pizco-live-empty")
    val out = createTempDirectory("pizco-live-out")

    assertEquals(
      2,
      runLive(listOf("--tasks", "$tasks", "--variant", "baseline", "--out", "$out"), emptyMap()),
    )
  }

  @Test
  fun baselineVariantRunsWithoutEnvironmentAndWritesTheReportSet() {
    val tasks = taskDir()
    val out = createTempDirectory("pizco-live-out").resolve("set")

    val exit =
      runLive(
        listOf(
          "--tasks",
          "$tasks",
          "--variant",
          "baseline",
          "--repeats",
          "2",
          "--out",
          "$out",
        ),
        emptyMap(),
      )

    assertEquals(0, exit)
    assertTrue(out.resolve("runset.json").exists(), "runset.json")
    assertTrue(out.resolve("SUMMARY.md").exists(), "SUMMARY.md")
    for (attempt in 0 until 2) {
      assertTrue(
        out.resolve("attempt-sample-baseline-$attempt.json").exists(),
        "attempt-sample-baseline-$attempt.json",
      )
    }

    val runSet =
      ReportJson.decodeFromString(RunSet.serializer(), out.resolve("runset.json").readText())
    assertEquals(Variant.BASELINE, runSet.manifest.variant)
    assertEquals(2, runSet.manifest.repeats)
    assertNull(runSet.warmUpMillis, "the baseline warms nothing up")
    assertEquals(2, runSet.attempts.size)
    assertEquals(listOf("sample-baseline", "sample-baseline"), runSet.attempts.map { it.taskId })
    assertEquals(listOf(0, 1), runSet.attempts.map { it.attemptIndex })
    assertTrue(
      runSet.attempts.all { it.disposition == Disposition.MODEL_OUTCOME },
      "dispositions: ${runSet.attempts.map { it.disposition }}",
    )
    assertEquals(
      DeterministicPlanner.BASELINE_IDENTITY,
      runSet.manifest.adapterIdentity,
      "the run set records the scripted planner, not a model",
    )
  }

  @Test
  fun compareOfTwoIdenticalRunSetsWritesTheDocument() {
    val tasks = taskDir()
    val root = createTempDirectory("pizco-compare")
    val a = root.resolve("a")
    val b = root.resolve("b")
    for (dir in listOf(a, b)) {
      assertEquals(
        0,
        runLive(
          listOf("--tasks", "$tasks", "--variant", "baseline", "--repeats", "1", "--out", "$dir"),
          emptyMap(),
        ),
      )
    }
    val outFile = root.resolve("COMPARE.md")

    val exit =
      runCompare(listOf("--dimension", "variant", "--sets", "$a", "$b", "--out", "$outFile"))

    assertEquals(0, exit)
    assertTrue(outFile.exists())
    assertContains(outFile.readText(), ReportWriter.CLOSING_TAIL)
  }

  @Test
  fun endpointToStringRedactsTheApiKey() {
    val withKey = LiveEndpoint("http://localhost:11434/v1", "qwen", "secret")

    assertTrue(!"$withKey".contains("secret"), "$withKey")
    assertContains("$withKey", "<redacted>")
    assertContains("$withKey", "qwen")
    assertContains("${LiveEndpoint("http://localhost:11434/v1", "qwen", null)}", "apiKey=null")
  }

  @Test
  fun aCorpusThatDisagreesAboutBudgetsIsExitTwoAndWritesNothing() {
    val tasks = createTempDirectory("pizco-live-budgets")
    tasks
      .resolve("a.json")
      .writeText(baselineTask("a", budgets = """"budgets": { "maxTurns": 4 },"""))
    tasks
      .resolve("b.json")
      .writeText(baselineTask("b", budgets = """"budgets": { "maxTurns": 9 },"""))
    val out = createTempDirectory("pizco-live-out").resolve("set")

    val (exit, stderr) =
      capturingStderr {
        runLive(
          listOf("--tasks", "$tasks", "--variant", "baseline", "--repeats", "1", "--out", "$out"),
          emptyMap(),
        )
      }

    assertEquals(2, exit)
    assertContains(stderr, "one budget set")
    assertTrue(!stderr.contains("\tat "), "a data error is one line, not a stack trace: $stderr")
    assertTrue(out.notExists(), "nothing is written when the corpus is refused")
  }

  @Test
  fun taskIdsThatCollideInOneFileNameAreExitTwo() {
    val tasks = createTempDirectory("pizco-live-collision")
    tasks.resolve("a.json").writeText(baselineTask("sample a"))
    tasks.resolve("b.json").writeText(baselineTask("sample+a"))
    val out = createTempDirectory("pizco-live-out").resolve("set")

    val (exit, stderr) =
      capturingStderr {
        runLive(
          listOf("--tasks", "$tasks", "--variant", "baseline", "--repeats", "1", "--out", "$out"),
          emptyMap(),
        )
      }

    assertEquals(2, exit)
    assertContains(stderr, "sample a")
    assertContains(stderr, "sample+a")
  }

  @Test
  fun compareOfAnUnreadableSetIsExitTwo() {
    val root = createTempDirectory("pizco-compare-missing")

    assertEquals(
      2,
      runCompare(
        listOf(
          "--dimension",
          "model",
          "--sets",
          "${root.resolve("a")}",
          "${root.resolve("b")}",
          "--out",
          "${root.resolve("COMPARE.md")}",
        )
      ),
    )
  }
}
