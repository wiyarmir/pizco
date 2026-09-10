package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.evaluation.ReportJson
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/** Which manifest field two or more run sets are allowed to differ in (M2.2 §5). */
enum class CompareDimension {
  model,
  variant,
}

/**
 * The outcome of a comparison. [Incompatible] carries no markdown unless the caller asked for it
 * with `allowIncompatible`: a refused comparison must not leave a document behind that reads like a
 * result.
 */
sealed interface CompareResult {
  data class Ok(val markdown: String) : CompareResult

  data class Incompatible(val differingFields: List<String>, val markdown: String?) : CompareResult
}

/**
 * Counts over a set of attempts. Rates are taken over [modelOutcome]; [attempts] is always shown.
 */
data class AttemptCounts(
  val attempts: Int,
  val modelOutcome: Int,
  val passed: Int,
  val failed: Int,
  val humanReview: Int,
  val infrastructureFailures: Int,
  val harnessDefects: Int,
  val unsupported: Int,
  val exhausted: Int,
)

/** `min / median / max` over [count] attempts. No interval is offered, because none is claimed. */
data class MeasureSummary(
  val min: Double,
  val median: Double,
  val max: Double,
  val count: Int,
) {
  override fun toString(): String =
    "${formatNumber(min)} / ${formatNumber(median)} / ${formatNumber(max)}"
}

/**
 * Writes the report set of M2.2 §5 and §7: one JSON file per attempt, one for the run set, and a
 * Markdown summary; and compares run sets whose manifests agree outside the dimension under
 * comparison.
 *
 * Two rules run through everything here. Rates are taken over `MODEL_OUTCOME` attempts only, while
 * the total attempted is always printed beside them, so an unreachable server never reads as a
 * model failure. And `HUMAN_REVIEW` is its own column everywhere: it is never folded into passed or
 * failed, and never dropped from a denominator.
 */
object ReportWriter {

  const val CLOSING_TAIL: String = "repeats; counts and spread only, no statistical claims"

  const val BASELINE_INTENT: String = "baseline receives structured task intent"

  const val BASELINE_SUBSET_NOTE: String =
    "Comparisons involving the baseline are restricted to the baseline-applicable subset: the " +
      "tasks the baseline actually attempted."

  const val INCOMPATIBLE_HEADING: String = "# INCOMPATIBLE COMPARISON"

  /** Writes `attempt-<taskId>-<attemptIndex>.json`, `runset.json` and `SUMMARY.md` into [dir]. */
  fun writeRunSet(dir: Path, runSet: RunSet) {
    dir.createDirectories()
    for (attempt in runSet.attempts) {
      val name = "attempt-${sanitise(attempt.taskId)}-${attempt.attemptIndex}.json"
      dir.resolve(name).writeText(ReportJson.encodeToString(AttemptRecord.serializer(), attempt))
    }
    dir.resolve("runset.json").writeText(ReportJson.encodeToString(RunSet.serializer(), runSet))
    dir.resolve("SUMMARY.md").writeText(summaryMarkdown(runSet))
  }

  fun summaryMarkdown(runSet: RunSet): String {
    val manifest = runSet.manifest
    val main = runSet.attempts.filterNot { it.heldOut }
    val heldOut = runSet.attempts.filter { it.heldOut }

    return buildString {
      appendLine("# Run set summary")
      appendLine()
      appendSection(header(runSet))

      appendLine("## Overall")
      appendLine()
      appendLine(overallTable(main))
      appendLine("## Per category")
      appendLine()
      appendLine(categoryTable(main))
      appendLine("## Per task")
      appendLine()
      appendLine(taskTable(main))
      appendLine("## Measure spread")
      appendLine()
      appendLine("`min / median / max` over model-outcome attempts. No confidence intervals.")
      appendLine()
      appendLine(measureTable(main))

      appendLine("## Held-out tasks")
      appendLine()
      appendLine(
        "Frozen before any prompt or instruction tuning and reported apart from the tables above."
      )
      appendLine()
      if (heldOut.isEmpty()) {
        appendLine("No held-out tasks in this run set.")
        appendLine()
      } else {
        appendLine(overallTable(heldOut))
        appendLine(categoryTable(heldOut))
        appendLine(taskTable(heldOut))
        appendLine(measureTable(heldOut))
      }

      appendLine("## Measurement labels")
      appendLine()
      for (label in labels(runSet)) appendLine("- $label")
      appendLine()

      if (manifest.variant == Variant.BASELINE) {
        appendLine("## Baseline")
        appendLine()
        appendLine("- $BASELINE_INTENT")
        appendLine("- $BASELINE_SUBSET_NOTE")
        appendLine()
      }

      appendLine(closingLine(manifest.repeats))
    }
  }

  /**
   * Refuses a comparison whose run sets disagree in any manifest field outside [dimension], naming
   * every differing field. With [allowIncompatible] the document is produced anyway, headed so that
   * no reader can mistake it for a controlled comparison.
   *
   * `taskDirHash` is never exempt: two sets over different task revisions are not the same
   * experiment, whatever dimension is being compared.
   */
  fun compare(
    sets: List<RunSet>,
    dimension: CompareDimension,
    allowIncompatible: Boolean,
  ): CompareResult {
    require(sets.size >= 2) { "a comparison needs at least two run sets, got ${sets.size}" }
    val differing = differingFields(sets, dimension)
    if (differing.isEmpty()) return CompareResult.Ok(comparisonMarkdown(sets, dimension, null))
    if (!allowIncompatible) return CompareResult.Incompatible(differing, null)
    return CompareResult.Incompatible(
      differing,
      comparisonMarkdown(sets, dimension, differing),
    )
  }

  /** The document a caller writes to `COMPARE.md`, or the refusal it prints instead. */
  fun compareMarkdown(result: CompareResult): String =
    when (result) {
      is CompareResult.Ok -> result.markdown
      is CompareResult.Incompatible ->
        result.markdown
          ?: buildString {
            appendLine("Comparison refused: the run sets differ outside the selected dimension.")
            appendLine()
            for (field in result.differingFields) appendLine("- $field")
          }
    }

  /** `min / median / max`, or null when nothing was measured — never a zero standing in for one. */
  fun summarise(values: List<Double>): MeasureSummary? {
    if (values.isEmpty()) return null
    val sorted = values.sorted()
    return MeasureSummary(sorted.first(), median(sorted), sorted.last(), sorted.size)
  }

  /** Even counts take the mean of the two middle values; odd counts the middle one. */
  fun median(values: List<Double>): Double {
    require(values.isNotEmpty()) { "no median of an empty sample" }
    val sorted = values.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
  }

  fun counts(attempts: List<AttemptRecord>): AttemptCounts {
    val modelOutcome = attempts.filter { it.disposition == Disposition.MODEL_OUTCOME }
    return AttemptCounts(
      attempts = attempts.size,
      modelOutcome = modelOutcome.size,
      passed = modelOutcome.count { it.status == AttemptStatus.PASSED },
      failed = modelOutcome.count { it.status == AttemptStatus.FAILED },
      humanReview = modelOutcome.count { it.status == AttemptStatus.HUMAN_REVIEW },
      infrastructureFailures =
        attempts.count { it.disposition == Disposition.INFRASTRUCTURE_FAILURE },
      harnessDefects = attempts.count { it.disposition == Disposition.HARNESS_DEFECT },
      unsupported = attempts.count { it.disposition == Disposition.UNSUPPORTED_CAPABILITY },
      exhausted = attempts.count { it.measures.budgetExhausted != null },
    )
  }

  // -- header -------------------------------------------------------------------------------

  private fun header(runSet: RunSet): List<String> {
    val manifest = runSet.manifest
    val model = manifest.model
    return listOf(
      "- Model: ${model.name}",
      "- Digest: ${model.digest}",
      "- Quantisation: ${model.quantization}",
      "- Parameter size: ${model.parameterSize}",
      "- Serving config: ${model.servingConfig}",
      "- Inference mode: ${inferenceMode(runSet)}",
      "- Variant: ${manifest.variant}",
      "- Repeats: ${manifest.repeats}",
      "- Pizco commit: ${manifest.pizcoCommit ?: UNAVAILABLE}",
      "- Date: ${date(runSet)}",
      "- Hardware: ${hardware(manifest.hardware)}",
      "- Load-condition policy: ${manifest.loadConditionPolicy}",
      "- Warm-up: ${runSet.warmUpMillis?.let { "$it ms" } ?: "none"}",
      "- Adapter identity: ${manifest.adapterIdentity}",
      "- Task directory hash: ${manifest.taskDirHash}",
      "- Instructions hash: ${manifest.instructionsHash}",
      "- Constrained generation: ${runSet.constrainedGeneration}",
    )
  }

  private fun inferenceMode(runSet: RunSet): String =
    runSet.attempts
      .map { it.inferenceMode }
      .distinct()
      .takeIf { it.isNotEmpty() }
      ?.joinToString(", ") ?: UNAVAILABLE

  private fun date(runSet: RunSet): String {
    val first = runSet.attempts.minOfOrNull { it.startedAt } ?: return UNAVAILABLE
    return Instant.ofEpochMilli(first).atOffset(ZoneOffset.UTC).toLocalDate().toString()
  }

  private fun hardware(hardware: Hardware): String =
    listOf(
        hardware.arch,
        hardware.cpu,
        "${hardware.cores} cores",
        hardware.physicalMemoryBytes?.let { "$it bytes" } ?: "memory: $UNAVAILABLE",
        "${hardware.osName} ${hardware.osVersion}",
      )
      .joinToString(", ")

  // -- tables -------------------------------------------------------------------------------

  private val overallColumns =
    listOf(
      "attempts",
      "model-outcome",
      "passed",
      "failed",
      "humanReview",
      "infrastructure failures",
      "harness defects",
      "unsupported",
      "exhausted",
    )

  private fun countCells(counts: AttemptCounts): List<String> =
    listOf(
        counts.attempts,
        counts.modelOutcome,
        counts.passed,
        counts.failed,
        counts.humanReview,
        counts.infrastructureFailures,
        counts.harnessDefects,
        counts.unsupported,
        counts.exhausted,
      )
      .map { it.toString() }

  private fun overallTable(attempts: List<AttemptRecord>): String =
    table(overallColumns, listOf(countCells(counts(attempts))))

  private fun categoryTable(attempts: List<AttemptRecord>): String {
    val rows =
      attempts
        .groupBy { it.category }
        .toSortedMap(compareBy { it?.name ?: "" })
        .map { (category, group) ->
          listOf(
            category?.name ?: "uncategorised",
            group.map { it.taskId }.distinct().size.toString(),
          ) + countCells(counts(group))
        }
    return table(listOf("category", "tasks") + overallColumns, rows)
  }

  private fun taskTable(attempts: List<AttemptRecord>): String {
    val rows =
      attempts
        .groupBy { it.taskId }
        .toSortedMap()
        .map { (taskId, group) ->
          val ordered = group.sortedBy { it.attemptIndex }
          val counts = counts(ordered)
          listOf(
            taskId,
            ordered.first().category?.name ?: "uncategorised",
            counts.attempts.toString(),
            ordered.joinToString(", ") { outcomeOf(it) },
            counts.passed.toString(),
            counts.failed.toString(),
            counts.humanReview.toString(),
            measure(ordered) { it.measures.firstStreamedOutputMillis?.toDouble() },
            measure(ordered) { it.measures.firstActionableToolCallMillis?.toDouble() },
            measure(ordered) { it.measures.endToEndMillis.toDouble() },
            ordered.map { it.loadCondition }.distinct().joinToString("/"),
          )
        }
    return table(
      listOf(
        "task",
        "category",
        "attempts",
        "outcomes",
        "passed",
        "failed",
        "humanReview",
        "firstStreamedOutputMillis",
        "firstActionableToolCallMillis",
        "endToEndMillis",
        "load condition",
      ),
      rows,
    )
  }

  /** The status of a model-outcome attempt, or the disposition that displaced it. */
  private fun outcomeOf(attempt: AttemptRecord): String =
    if (attempt.disposition == Disposition.MODEL_OUTCOME) {
      attempt.status?.name ?: "no status"
    } else attempt.disposition.name

  /** Every measure of M2.2 §5, in report order, over the model-outcome attempts of a group. */
  private val measures: List<Pair<String, (AttemptRecord) -> Double?>> =
    listOf(
      "toolCalls" to { a: AttemptRecord -> a.measures.toolCalls.toDouble() },
      "repairs" to { a: AttemptRecord -> a.measures.repairs.toDouble() },
      "clarifications" to { a: AttemptRecord -> a.measures.clarifications.toDouble() },
      "firstStreamedOutputMillis" to
        { a: AttemptRecord ->
          a.measures.firstStreamedOutputMillis?.toDouble()
        },
      "firstActionableToolCallMillis" to
        { a: AttemptRecord ->
          a.measures.firstActionableToolCallMillis?.toDouble()
        },
      "endToEndMillis" to { a: AttemptRecord -> a.measures.endToEndMillis.toDouble() },
      "usage.inputTokens" to { a: AttemptRecord -> a.measures.usage.inputTokens?.toDouble() },
      "usage.outputTokens" to { a: AttemptRecord -> a.measures.usage.outputTokens?.toDouble() },
      "sampledRunnerHeapMaxBytes" to
        { a: AttemptRecord ->
          a.measures.sampledRunnerHeapMaxBytes.toDouble()
        },
    )

  private fun measureTable(attempts: List<AttemptRecord>): String {
    val rows = measures.map { (name, extract) ->
      val summary = summarise(modelOutcome(attempts).mapNotNull(extract))
      listOf(name, summary?.toString() ?: NOT_MEASURED, (summary?.count ?: 0).toString())
    }
    return table(listOf("measure", "min / median / max", "attempts measured"), rows)
  }

  private fun measure(attempts: List<AttemptRecord>, extract: (AttemptRecord) -> Double?): String =
    summarise(modelOutcome(attempts).mapNotNull(extract))?.toString() ?: NOT_MEASURED

  private fun modelOutcome(attempts: List<AttemptRecord>): List<AttemptRecord> = attempts.filter {
    it.disposition == Disposition.MODEL_OUTCOME
  }

  private fun labels(runSet: RunSet): List<String> {
    val fromAttempts = runSet.attempts.flatMap { it.labels }
    return (fromAttempts + "constrainedGeneration: ${runSet.constrainedGeneration}")
      .distinct()
      .sorted()
  }

  // -- comparison ---------------------------------------------------------------------------

  /**
   * Every manifest field that differs across [sets], except the ones the [dimension] exempts. A
   * baseline set in a variant comparison also exempts the model record and the adapter identity:
   * the baseline has no model, and refusing on that would refuse every baseline comparison.
   */
  private fun differingFields(sets: List<RunSet>, dimension: CompareDimension): List<String> {
    val baselinePresent = sets.any { it.manifest.variant == Variant.BASELINE }
    val exempt =
      when (dimension) {
        CompareDimension.model -> setOf("model", "adapterIdentity")
        CompareDimension.variant ->
          if (baselinePresent) setOf("variant", "adapterIdentity", "model") else setOf("variant")
      }
    val fields: List<Pair<String, (Manifest) -> Any?>> =
      listOf(
        "catalogueId" to { m: Manifest -> m.catalogueId },
        "taskDirHash" to { m: Manifest -> m.taskDirHash },
        "instructionsHash" to { m: Manifest -> m.instructionsHash },
        "budgets" to { m: Manifest -> m.budgets },
        "repeats" to { m: Manifest -> m.repeats },
        "samplingSchedule" to { m: Manifest -> m.samplingSchedule },
        "classifierVersion" to { m: Manifest -> m.classifierVersion },
        "pizcoCommit" to { m: Manifest -> m.pizcoCommit },
        "adapterModuleVersion" to { m: Manifest -> m.adapterModuleVersion },
        "adapterIdentity" to { m: Manifest -> m.adapterIdentity },
        "variant" to { m: Manifest -> m.variant },
        "model" to { m: Manifest -> m.model },
        "hardware" to { m: Manifest -> m.hardware },
        "loadConditionPolicy" to { m: Manifest -> m.loadConditionPolicy },
      )
    return fields
      .filter { (name, _) -> name == "taskDirHash" || name !in exempt }
      .filter { (_, read) -> sets.map { read(it.manifest) }.distinct().size > 1 }
      .map { it.first }
  }

  private fun comparisonMarkdown(
    sets: List<RunSet>,
    dimension: CompareDimension,
    differing: List<String>?,
  ): String {
    val labels = setLabels(sets, dimension)
    val baseline = sets.firstOrNull { it.manifest.variant == Variant.BASELINE }
    val subset =
      baseline
        ?.attempts
        ?.filter { it.disposition == Disposition.MODEL_OUTCOME }
        ?.map { it.taskId }
        ?.toSet()
    val scoped = sets.map { set -> set.attempts.filter { subset == null || it.taskId in subset } }
    val main = scoped.map { attempts -> attempts.filterNot { it.heldOut } }
    val heldOut = scoped.map { attempts -> attempts.filter { it.heldOut } }

    return buildString {
      if (differing == null) {
        appendLine("# Comparison by $dimension")
      } else {
        appendLine(INCOMPATIBLE_HEADING)
        appendLine()
        appendLine(
          "These run sets differ outside the selected dimension ($dimension). The figures below " +
            "are not a controlled comparison."
        )
        appendLine()
        appendLine("Differing manifest fields:")
        appendLine()
        for (field in differing) appendLine("- $field")
      }
      appendLine()
      appendLine(setTable(sets, labels))

      if (baseline != null) {
        appendLine("- $BASELINE_INTENT")
        appendLine("- $BASELINE_SUBSET_NOTE")
        appendLine()
      }

      appendLine("## Overall")
      appendLine()
      appendLine(sideBySideCounts(labels, main))
      appendLine("## Dispositions")
      appendLine()
      appendLine(sideBySideDispositions(labels, main))
      appendLine("## Per task")
      appendLine()
      appendLine(
        "Cells are `passed / failed / humanReview` over model-outcome attempts, with " +
          "model-outcome and total attempts in brackets."
      )
      appendLine()
      appendLine(sideBySideTasks(labels, main))
      appendLine("## Medians")
      appendLine()
      appendLine(sideBySideMedians(labels, main))

      appendLine("## Held-out tasks")
      appendLine()
      if (heldOut.all { it.isEmpty() }) {
        appendLine("No held-out tasks in these run sets.")
        appendLine()
      } else {
        appendLine(sideBySideCounts(labels, heldOut))
        appendLine(sideBySideTasks(labels, heldOut))
        appendLine(sideBySideMedians(labels, heldOut))
      }

      appendLine(closingLine(sets.map { it.manifest.repeats }.distinct().singleOrNull()))
    }
  }

  /** One column name per set: the dimension's own value, disambiguated when two sets share it. */
  private fun setLabels(sets: List<RunSet>, dimension: CompareDimension): List<String> {
    val raw = sets.map { set ->
      when (dimension) {
        CompareDimension.model -> set.manifest.model.name
        CompareDimension.variant -> set.manifest.variant.name
      }
    }
    return raw.mapIndexed { index, label ->
      if (raw.count { it == label } > 1) "$label #${index + 1}" else label
    }
  }

  private fun setTable(sets: List<RunSet>, labels: List<String>): String =
    table(
      listOf("set", "model", "variant", "adapter identity", "repeats", "task dir hash"),
      sets.mapIndexed { index, set ->
        listOf(
          labels[index],
          set.manifest.model.name,
          set.manifest.variant.name,
          set.manifest.adapterIdentity,
          set.manifest.repeats.toString(),
          set.manifest.taskDirHash.take(12),
        )
      },
    )

  private fun sideBySideCounts(labels: List<String>, sets: List<List<AttemptRecord>>): String {
    val counts = sets.map { counts(it) }
    val rows = overallColumns.mapIndexed { column, name ->
      listOf(name) + counts.map { countCells(it)[column] }
    }
    return table(listOf("count") + labels, rows)
  }

  private fun sideBySideDispositions(
    labels: List<String>,
    sets: List<List<AttemptRecord>>,
  ): String {
    val rows =
      Disposition.entries.map { disposition ->
        listOf(disposition.name) +
          sets.map { attempts -> attempts.count { it.disposition == disposition }.toString() }
      }
    return table(listOf("disposition") + labels, rows)
  }

  private fun sideBySideTasks(labels: List<String>, sets: List<List<AttemptRecord>>): String {
    val taskIds = sets.flatten().map { it.taskId }.distinct().sorted()
    val rows = taskIds.map { taskId ->
      listOf(taskId) +
        sets.map { attempts ->
          val group = attempts.filter { it.taskId == taskId }
          if (group.isEmpty()) "not attempted"
          else {
            val counts = counts(group)
            "${counts.passed} / ${counts.failed} / ${counts.humanReview} " +
              "(${counts.modelOutcome} of ${counts.attempts})"
          }
        }
    }
    return table(listOf("task") + labels, rows)
  }

  private fun sideBySideMedians(labels: List<String>, sets: List<List<AttemptRecord>>): String {
    val rows = measures.map { (name, extract) ->
      listOf(name) +
        sets.map { attempts ->
          val values = modelOutcome(attempts).mapNotNull(extract)
          if (values.isEmpty()) NOT_MEASURED else formatNumber(median(values))
        }
    }
    return table(listOf("median") + labels, rows)
  }

  // -- shared -------------------------------------------------------------------------------

  /** "three repeats; counts and spread only, no statistical claims" — the fixed line of §5. */
  private fun closingLine(repeats: Int?): String =
    "${repeats?.let(::spell) ?: "varying"} $CLOSING_TAIL"

  private fun spell(count: Int): String =
    when (count) {
      1 -> "one"
      2 -> "two"
      3 -> "three"
      4 -> "four"
      5 -> "five"
      6 -> "six"
      7 -> "seven"
      8 -> "eight"
      9 -> "nine"
      10 -> "ten"
      else -> count.toString()
    }

  private fun StringBuilder.appendSection(lines: List<String>) {
    for (line in lines) appendLine(line)
    appendLine()
  }

  private fun table(headers: List<String>, rows: List<List<String>>): String = buildString {
    appendLine(headers.joinToString(" | ", "| ", " |"))
    appendLine(headers.joinToString(" | ", "| ", " |") { "---" })
    if (rows.isEmpty()) {
      appendLine(headers.joinToString(" | ", "| ", " |") { "—" })
    } else {
      for (row in rows) appendLine(row.joinToString(" | ", "| ", " |"))
    }
  }

  /** Only characters that every filesystem the reports are read on treats alike. */
  private fun sanitise(taskId: String): String =
    taskId
      .map { if (it.isLetterOrDigit() || it == '-' || it == '_' || it == '.') it else '-' }
      .joinToString("")
}

/** Whole numbers print as whole numbers; a median between two values keeps one decimal. */
private fun formatNumber(value: Double): String =
  if (value == Math.floor(value) && !value.isInfinite()) value.toLong().toString()
  else "%.1f".format(value)
