package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.evaluation.drivers.ScriptedDrivers
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private const val USAGE = "Usage: evaluation --scenarios <dir> [--only <id>]... [--report <file>]"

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

internal data class CliArgs(
  val scenarios: Path,
  val only: Set<String>,
  val report: Path?,
)

internal sealed interface ParseResult {
  data class Parsed(val args: CliArgs) : ParseResult

  data class Invalid(val message: String) : ParseResult
}

internal fun parseArgs(argv: Array<String>): ParseResult {
  var scenarios: String? = null
  val only = LinkedHashSet<String>()
  var report: String? = null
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
      else -> return ParseResult.Invalid("unknown argument '$flag'")
    }
  }
  if (scenarios == null) return ParseResult.Invalid("--scenarios is required")
  return ParseResult.Parsed(CliArgs(Paths.get(scenarios), only, report?.let(Paths::get)))
}

fun main(argv: Array<String>) {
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

  val runner = ScenarioRunner(ScriptedDrivers)
  val reports = runBlocking { selected.map { runner.run(it) } }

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
