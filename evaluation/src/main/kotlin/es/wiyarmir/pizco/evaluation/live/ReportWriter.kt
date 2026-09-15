package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.evaluation.ReportJson
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Which manifest field two or more run sets are allowed to differ in (M2.2 §5). */
enum class CompareDimension {
  model,
  variant,
  mode,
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

  const val CLOSING_TAIL: String = "counts and spread only, no statistical claims"

  /** What each measurement label means, so a reader never has to infer it from the field name. */
  const val LABEL_LEGEND: String =
    "`$UNAVAILABLE`: the server or host did not tell us. " +
      "`$NOT_OBSERVED`: the harness measures this mark, but the attempt produced no event for it. " +
      "`$NOT_MEASURED`: this harness does not measure it at all."

  const val BASELINE_INTENT: String = "baseline receives structured task intent"

  const val BASELINE_SUBSET_NOTE: String =
    "Comparisons involving the baseline are restricted to the baseline-applicable subset: the " +
      "tasks the baseline actually attempted."

  const val INCOMPATIBLE_HEADING: String = "# INCOMPATIBLE COMPARISON"

  const val FEWER_THAN_TWO: String = "fewer than two run sets"

  /**
   * Every field of [Manifest], read off its serial descriptor rather than transcribed: a field
   * added to the manifest later is gated by the comparison the day it is added, with no list here
   * to forget to update.
   */
  @OptIn(ExperimentalSerializationApi::class)
  val manifestFields: List<String> = Manifest.serializer().descriptor.elementNames.toList()

  /** The manifest fields a baseline set is allowed to differ in, because it has no model at all. */
  private val baselineExempt = setOf("model", "adapterIdentity")

  /**
   * Under `--dimension mode` the adapter identity is exempt and nothing else is: a llama adapter
   * names its mode (`llama:<sha12>:constrained`), and the mode itself is exempted inside the
   * serving configuration by [projectedServingConfig], which removes that one key and keeps every
   * other setting under the gate.
   */
  private val modeExempt = setOf("adapterIdentity")

  /**
   * Writes `attempt-<taskId>-<attemptIndex>.json`, `runset.json` and `SUMMARY.md` into [dir].
   *
   * Sanitising a task id can make two ids collide; a report set that quietly lost an attempt to an
   * overwrite would be worse than one that refuses to be written, so a collision throws and names
   * both tasks.
   */
  fun writeRunSet(dir: Path, runSet: RunSet) {
    dir.createDirectories()
    val written = mutableMapOf<String, String>()
    for (attempt in runSet.attempts) {
      val name = "attempt-${sanitise(attempt.taskId)}-${attempt.attemptIndex}.json"
      val previous = written.put(name, attempt.taskId)
      require(previous == null || previous == attempt.taskId) {
        "attempt file name '$name' is claimed by both task '$previous' and task '${attempt.taskId}'"
      }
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
        appendLine("### Held-out overall")
        appendLine()
        appendLine(overallTable(heldOut))
        appendLine("### Held-out per category")
        appendLine()
        appendLine(categoryTable(heldOut))
        appendLine("### Held-out per task")
        appendLine()
        appendLine(taskTable(heldOut))
        appendLine("### Held-out measure spread")
        appendLine()
        appendLine(measureTable(heldOut))
      }

      appendLine("## Measurement labels")
      appendLine()
      appendLine(LABEL_LEGEND)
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
    if (sets.size < 2) return CompareResult.Incompatible(listOf(FEWER_THAN_TWO), null)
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
      "- Task set hash: ${manifest.taskDirHash}",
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
            counts.modelOutcome.toString(),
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
        "model-outcome",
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

  /**
   * One row of the measure tables: how to read the value off an attempt, and which label stands in
   * when no attempt in the group carried it. The label is per measure because the two absences are
   * different facts: a latency mark the attempt never produced is [NOT_OBSERVED], while token
   * counts are absent because the server reported none, which is [UNAVAILABLE].
   */
  private class Measure(
    val name: String,
    val absent: String,
    val extract: (AttemptRecord) -> Double?,
  )

  /** Every measure of M2.2 §5, in report order, over the model-outcome attempts of a group. */
  private val measures: List<Measure> =
    listOf(
      Measure("toolCalls", NOT_OBSERVED) { it.measures.toolCalls.toDouble() },
      Measure("repairs", NOT_OBSERVED) { it.measures.repairs.toDouble() },
      Measure("clarifications", NOT_OBSERVED) { it.measures.clarifications.toDouble() },
      Measure("firstStreamedOutputMillis", NOT_OBSERVED) {
        it.measures.firstStreamedOutputMillis?.toDouble()
      },
      Measure("firstActionableToolCallMillis", NOT_OBSERVED) {
        it.measures.firstActionableToolCallMillis?.toDouble()
      },
      Measure("endToEndMillis", NOT_OBSERVED) { it.measures.endToEndMillis.toDouble() },
      Measure("usage.inputTokens", UNAVAILABLE) { it.measures.usage.inputTokens?.toDouble() },
      Measure("usage.outputTokens", UNAVAILABLE) { it.measures.usage.outputTokens?.toDouble() },
      Measure("sampledRunnerHeapMaxBytes", NOT_OBSERVED) {
        it.measures.sampledRunnerHeapMaxBytes.toDouble()
      },
    )

  private fun measureTable(attempts: List<AttemptRecord>): String {
    val rows = measures.map { measure ->
      val summary = summarise(modelOutcome(attempts).mapNotNull(measure.extract))
      listOf(measure.name, summary?.toString() ?: measure.absent, (summary?.count ?: 0).toString())
    }
    return table(listOf("measure", "min / median / max", "attempts measured"), rows)
  }

  private fun measure(attempts: List<AttemptRecord>, extract: (AttemptRecord) -> Double?): String =
    summarise(modelOutcome(attempts).mapNotNull(extract))?.toString() ?: NOT_OBSERVED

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
   * Every manifest field that differs across [sets], except the ones the [dimension] exempts, read
   * off the serialised manifest so the gate cannot fall behind the record.
   *
   * `taskDirHash` is never exempted by any dimension: two sets over different task revisions are
   * not the same experiment.
   *
   * Each set's stored `model.servingConfig` is first projected through [projectedServingConfig] —
   * the stable-field set as it is defined today — so that run sets recorded before that definition
   * changed stay comparable without being rewritten. The projection is the comparator's alone: the
   * manifests on disk are untouched.
   */
  private fun differingFields(sets: List<RunSet>, dimension: CompareDimension): List<String> {
    val encoded: List<JsonObject> = sets.map { set ->
      val model = set.manifest.model
      val projected =
        set.manifest.copy(
          model = model.copy(servingConfig = projectedServingConfig(model.servingConfig, dimension))
        )
      ReportJson.encodeToJsonElement(Manifest.serializer(), projected).jsonObject
    }
    val baselines = sets.indices.filter { sets[it].manifest.variant == Variant.BASELINE }.toSet()
    val exempt =
      when (dimension) {
        CompareDimension.model -> baselineExempt
        CompareDimension.variant -> setOf("variant")
        CompareDimension.mode -> modeExempt
      }
    return manifestFields
      .filter { it !in exempt }
      .filter { field ->
        // A baseline set's model record is "not used (baseline)" and its adapter is the scripted
        // planner, so comparing those would refuse every baseline comparison. Only the baseline
        // set is excused: two *served* sets in the same comparison are still held to the
        // identical-model rule.
        val compared =
          if (field in baselineExempt) sets.indices - baselines else sets.indices.toList()
        compared.map { encoded[it][field] }.distinct().size > 1
      }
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
        appendLine("### Held-out overall")
        appendLine()
        appendLine(sideBySideCounts(labels, heldOut))
        appendLine("### Held-out per task")
        appendLine()
        appendLine(sideBySideTasks(labels, heldOut))
        appendLine("### Held-out medians")
        appendLine()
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
        // The generation mode is the run set's `constrainedGeneration`, which is where the mode a
        // llama run set ran under is recorded.
        CompareDimension.mode -> set.constrainedGeneration
      }
    }
    return raw.mapIndexed { index, label ->
      if (raw.count { it == label } > 1) "$label #${index + 1}" else label
    }
  }

  private fun setTable(sets: List<RunSet>, labels: List<String>): String =
    table(
      listOf("set", "model", "variant", "adapter identity", "repeats", "task set hash"),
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
    val rows = measures.map { measure ->
      listOf(measure.name) +
        sets.map { attempts ->
          val values = modelOutcome(attempts).mapNotNull(measure.extract)
          if (values.isEmpty()) measure.absent else formatNumber(median(values))
        }
    }
    return table(listOf("median") + labels, rows)
  }

  // -- shared -------------------------------------------------------------------------------

  /** "three repeats; counts and spread only, no statistical claims" — the fixed line of §5. */
  private fun closingLine(repeats: Int?): String =
    if (repeats == 1) "one repeat; $CLOSING_TAIL"
    else "${repeats?.let(::spell) ?: "varying"} repeats; $CLOSING_TAIL"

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

  /** ASCII only: `isLetterOrDigit` passes through scripts a filesystem may normalise behind us. */
  private fun sanitise(taskId: String): String =
    taskId.map { if (it in ASCII_SAFE) it else '-' }.joinToString("")

  private val ASCII_SAFE: Set<Char> =
    (('a'..'z') + ('A'..'Z') + ('0'..'9') + listOf('.', '_', '-')).toSet()
}

/** Whole numbers print as whole numbers; a median between two values keeps one decimal. */
private fun formatNumber(value: Double): String =
  if (value == Math.floor(value) && !value.isInfinite()) value.toLong().toString()
  else "%.1f".format(value)
