package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.evaluation.campaign.BUDGETS_FORMAT
import es.wiyarmir.pizco.evaluation.campaign.runCampaign
import es.wiyarmir.pizco.evaluation.drivers.ScriptedDrivers
import es.wiyarmir.pizco.evaluation.live.runCompare
import es.wiyarmir.pizco.evaluation.live.runIdentity
import es.wiyarmir.pizco.evaluation.live.runLive
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

internal const val USAGE =
  "Usage: evaluation --scenarios <dir> [--only <id>]... [--report <file>] " +
    "[--adapter scripted|http]\n" +
    "       evaluation live --tasks <dir> [--model <name|gguf path>] " +
    "--variant all|state-dependent|baseline --out <dir> [--repeats <n>] [--seed-base <n>]\n" +
    "         [--adapter http|llama] [--mode constrained|unconstrained] " +
    "[--partition all|development|held-out] [--only <task id>]...\n" +
    "       evaluation compare --dimension model|variant|mode --sets <dir> <dir>... " +
    "--out <file> [--allow-incompatible]\n" +
    "       evaluation identity --model <gguf>\n" +
    "       evaluation campaign --corpus <dir> --out <dir> --candidate <gguf> --reference <gguf> " +
    "[--repeats <n>] [--seed-base <n>] [--only <task id>]...\n" +
    "         [--cells all|<tools>/<grammar>,...] [--deadline <ISO instant>] " +
    "[--partition all|development|held-out] [--evaluation-version <label>] [--dry-run]\n" +
    "         [--skip-freeze | --exploratory] [--budgets $BUDGETS_FORMAT] " +
    "[--contracts <id>,<id>...] [--smoke]\n" +
    "       evaluation campaign report --out <dir> " +
    "[--estimate tasks=<n>,repeats=<n>[,contract=<id>]]\n" +
    "       evaluation campaign packets --out <dir>\n" +
    "       evaluation campaign select --batch <dir> [--batch <dir>] --out <file>\n" +
    "  --adapter http reads PIZCO_HTTP_BASE_URL, PIZCO_HTTP_MODEL and the optional " +
    "PIZCO_HTTP_API_KEY.\n" +
    "  live reads the same variables, and PIZCO_HTTP_MODEL must equal --model; " +
    "--variant baseline reads none of them.\n" +
    "  live --adapter llama loads the GGUF at --model in process and needs --mode; it reads no " +
    "environment.\n" +
    "  campaign verifies <corpus>/FREEZE.json; --skip-freeze applies to --corpus evaluation/tasks " +
    "and evaluation/development-v2 alone. Exit 0 complete, 3 stopped at the deadline, 2 refused.\n" +
    "  campaign --exploratory replays evaluation/corpus-v1 unfrozen and labelled, with --budgets, " +
    "a version not eval-*, and a tree clean except --out.\n" +
    "  campaign --smoke runs evaluation/smoke-v1 unfrozen and ungraded into <root>/run-<1..3>, " +
    "bounded by <root>/bounds.json; its report is CHECKS.md alone.\n" +
    "  campaign report and packets read the tasks from evaluation/<corpusVersion> of the " +
    "repository they run in. Exit 0 written, 2 refused.\n" +
    "  campaign select writes the selection document; exit 0 selected or A0 retained, 3 a batch " +
    "is incomplete, 2 refused."

/**
 * The report is written with [Json] built from [PizcoJson] but with `encodeDefaults = true`, which
 * keeps defaulted non-null fields such as `pizcoVersion` and every zero-valued counter from a
 * report whose whole purpose is to be read later. Null fields such as `commit` and `skipReason` are
 * still omitted, since [PizcoJson] sets `explicitNulls = false`.
 */
internal val ReportJson =
  Json(PizcoJson) {
    prettyPrint = true
    encodeDefaults = true
  }

/** Which model the scenarios talk to. */
internal enum class AdapterChoice {
  SCRIPTED,
  HTTP,
}

internal data class CliArgs(
  val scenarios: Path,
  val only: Set<String>,
  val report: Path?,
  val adapter: AdapterChoice = AdapterChoice.SCRIPTED,
)

internal sealed interface ParseResult {
  data class Parsed(val args: CliArgs) : ParseResult

  data class Invalid(val message: String) : ParseResult
}

internal fun parseArgs(argv: Array<String>): ParseResult {
  var scenarios: String? = null
  val only = LinkedHashSet<String>()
  var report: String? = null
  var adapter = AdapterChoice.SCRIPTED
  var i = 0
  while (i < argv.size) {
    val flag = argv[i]
    val value = argv.getOrNull(i + 1)
    when (flag) {
      "--scenarios" -> {
        if (value == null) return ParseResult.Invalid("--scenarios needs a directory")
        scenarios = value
        i += 2
      }
      "--only" -> {
        if (value == null) return ParseResult.Invalid("--only needs a scenario id")
        only.add(value)
        i += 2
      }
      "--report" -> {
        if (value == null) return ParseResult.Invalid("--report needs a file path")
        report = value
        i += 2
      }
      "--adapter" -> {
        adapter =
          when (value) {
            "scripted" -> AdapterChoice.SCRIPTED
            "http" -> AdapterChoice.HTTP
            null -> return ParseResult.Invalid("--adapter needs scripted or http")
            else ->
              return ParseResult.Invalid("unknown adapter '$value': expected scripted or http")
          }
        i += 2
      }
      else -> return ParseResult.Invalid("unknown argument '$flag'")
    }
  }
  if (scenarios == null) return ParseResult.Invalid("--scenarios is required")
  return ParseResult.Parsed(CliArgs(Paths.get(scenarios), only, report?.let(Paths::get), adapter))
}

/**
 * The outcome of building the HTTP adapter: either a client the caller must close together with the
 * adapter that uses it, or the usage error to print.
 */
internal sealed interface AdapterResult {
  data class Built(val client: HttpClient, val adapter: OpenAiChatAdapter) : AdapterResult

  data class Invalid(val message: String) : AdapterResult
}

/**
 * Builds the HTTP adapter from [env] — taken as a parameter rather than read from the process so
 * the missing-configuration path is testable without an environment.
 *
 * Nothing is constructed unless every required variable is present: an unconfigured HTTP run must
 * leave no client to close.
 */
internal fun buildHttpAdapter(env: Map<String, String>): AdapterResult {
  val baseUrl = env["PIZCO_HTTP_BASE_URL"]?.takeIf { it.isNotBlank() }
  val model = env["PIZCO_HTTP_MODEL"]?.takeIf { it.isNotBlank() }
  if (baseUrl == null || model == null) {
    return AdapterResult.Invalid(
      "--adapter http needs PIZCO_HTTP_BASE_URL and PIZCO_HTTP_MODEL " +
        "(PIZCO_HTTP_API_KEY is optional)"
    )
  }
  val client = HttpClient(CIO)
  return AdapterResult.Built(
    client,
    OpenAiChatAdapter(
      client,
      OpenAiChatConfig(
        baseUrl = baseUrl,
        model = model,
        apiKey = env["PIZCO_HTTP_API_KEY"]?.takeIf { it.isNotBlank() },
      ),
    ),
  )
}

fun main(argv: Array<String>) {
  // The subcommands of M2.2 §6. Anything else is the original scenario mode, unchanged.
  when (argv.firstOrNull()) {
    "live" -> exitProcess(runLive(argv.drop(1), System.getenv()))
    "compare" -> exitProcess(runCompare(argv.drop(1)))
    "identity" -> exitProcess(runIdentity(argv.drop(1)))
    "campaign" -> exitProcess(runCampaign(argv.drop(1), System.getenv()))
  }

  val args =
    when (val parsed = parseArgs(argv)) {
      is ParseResult.Invalid -> {
        System.err.println("${parsed.message}\n$USAGE")
        exitProcess(2)
      }
      is ParseResult.Parsed -> parsed.args
    }

  if (!Files.isDirectory(args.scenarios)) {
    System.err.println("not a directory: ${args.scenarios}\n$USAGE")
    exitProcess(2)
  }

  val all = ScenarioFiles.loadAll(args.scenarios)
  val selected = if (args.only.isEmpty()) all else all.filter { it.id in args.only }
  val unknown = args.only - selected.map { it.id }.toSet()
  if (unknown.isNotEmpty()) {
    System.err.println("no such scenario: ${unknown.joinToString(", ")}\n$USAGE")
    exitProcess(2)
  }

  // One client and one adapter for every scenario, closed once the whole suite is done.
  var httpClient: HttpClient? = null
  val adapters =
    when (args.adapter) {
      AdapterChoice.SCRIPTED -> ScriptedDrivers
      AdapterChoice.HTTP ->
        when (val built = buildHttpAdapter(System.getenv())) {
          is AdapterResult.Invalid -> {
            System.err.println("${built.message}\n$USAGE")
            exitProcess(2)
          }
          is AdapterResult.Built -> {
            httpClient = built.client
            ScenarioAdapters { built.adapter }
          }
        }
    }

  val runner = ScenarioRunner(adapters)
  val reports =
    try {
      runBlocking { selected.map { runner.run(it) } }
    } finally {
      httpClient?.close()
    }

  for (report in reports) {
    println(
      "%-7s  %-36s  %-28s  %s"
        .format(
          report.status,
          report.scenarioId,
          report.terminal ?: "-",
          detail(report),
        )
    )
  }
  val passed = reports.count { it.status == ScenarioStatus.PASSED }
  val failed = reports.count { it.status == ScenarioStatus.FAILED }
  val skipped = reports.count { it.status == ScenarioStatus.SKIPPED }
  println("$passed passed, $failed failed, $skipped skipped")

  val reportFile = args.report
  if (reportFile != null) {
    reportFile.parent?.let { Files.createDirectories(it) }
    Files.writeString(
      reportFile,
      ReportJson.encodeToString(ListSerializer(ScenarioReport.serializer()), reports),
    )
    println("report: $reportFile")
  }

  exitProcess(if (passed == reports.size) 0 else 1)
}

private fun detail(report: ScenarioReport): String {
  if (report.status == ScenarioStatus.SKIPPED) return report.skipReason ?: "skipped"
  val failedPredicates = report.predicates.filter { !it.passed }.map { it.name }
  val violations = report.driverViolations.size
  return buildList {
      if (failedPredicates.isNotEmpty()) add(failedPredicates.joinToString(", "))
      if (violations > 0) add("$violations driver violation(s)")
    }
    .joinToString("; ")
}
