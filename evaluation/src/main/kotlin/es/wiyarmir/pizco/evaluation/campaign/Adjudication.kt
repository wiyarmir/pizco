package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.live.AttemptStatus
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.Stratum
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.evaluation.live.stratum
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlinx.serialization.Serializable

/** One adjudication decision, `adjudication/<caseId>.json` (spec §7.3). */
@Serializable
data class AdjudicationDecision(
  val caseId: String,
  /** `success`, `failure` or `indeterminate`. */
  val decision: String,
  val reason: String,
  /**
   * Who decided when it was not the maintainer, e.g. `codex-cli 0.166.0`: a model decision,
   * provisional unless [confirmedBy] is set. Absent means the maintainer's decision.
   */
  val adjudicator: String? = null,
  /** Who confirmed a model decision in the maintainer's stead, e.g. `codex-cli 0.166.0`. */
  val confirmedBy: String? = null,
)

/**
 * `SECONDARY.md` of spec §7.3: the human-review attempts resolved by the decisions in
 * `adjudication/`, every other executed attempt kept as the automatic grader classified it. It
 * reads the records and writes nothing back: the automatic classification stays in every attempt
 * file.
 */
object Adjudication {
  const val RATE_LABEL: String =
    "adjudicated completion rate (primary automatic outcomes unchanged)"

  /** [RATE_LABEL] when any decision is a model's ([AdjudicationDecision.adjudicator] set). */
  const val PROVISIONAL_RATE_LABEL: String =
    "adjudicated completion rate (provisional, model-adjudicated; primary automatic outcomes " +
      "unchanged)"

  /** [RATE_LABEL] when every model decision is confirmed ([AdjudicationDecision.confirmedBy]). */
  const val CONFIRMED_RATE_LABEL: String =
    "adjudicated completion rate (model-adjudicated, confirmed in the maintainer's stead; " +
      "primary automatic outcomes unchanged)"

  private const val MAINTAINER = "maintainer"

  private val DECISIONS = setOf("success", "failure", "indeterminate")

  /** Every `*.json` decision under [dir], refusing an unknown decision or a misnamed file. */
  fun load(dir: Path): List<AdjudicationDecision> {
    val files =
      Files.list(dir).use { stream ->
        stream.filter { it.name.endsWith(".json") }.sorted(compareBy { it.name }).toList()
      }
    return files.map { file ->
      val decision = PizcoJson.decodeFromString(AdjudicationDecision.serializer(), file.readText())
      require(decision.decision in DECISIONS) {
        "$file: unknown decision '${decision.decision}', expected one of $DECISIONS"
      }
      require(file.name == "${decision.caseId}.json") {
        "$file names case ${decision.caseId}, not its own file name"
      }
      decision
    }
  }

  /** An executed attempt's adjudicated outcome; [undecided] when no decision names its case. */
  private data class Adjudicated(
    val entry: PlanEntry,
    val category: TaskCategory,
    val outcome: String,
    val undecided: Boolean,
  ) {
    val score: Int
      get() = if (outcome == "success") 1 else 0
  }

  fun secondaryMarkdown(
    manifest: CampaignManifest,
    attempts: List<CampaignAttempt>,
    tasks: Map<String, Scenario>,
    mapping: Map<String, CaseMapping>,
    decisions: List<AdjudicationDecision>,
  ): String {
    val unknown = decisions.map { it.caseId }.filter { it !in mapping }
    require(unknown.isEmpty()) { "decisions for cases not in mapping.json: $unknown" }
    val decisionByPath = decisions.associate { mapping.getValue(it.caseId).path to it.decision }
    val adjudicated =
      attempts
        .filter { it.record.disposition == Disposition.MODEL_OUTCOME }
        .map { attempt ->
          val task =
            requireNotNull(tasks[attempt.entry.taskId]) { "no task ${attempt.entry.taskId}" }
          val category = requireNotNull(task.category) { "task ${task.id} has no category" }
          when (attempt.record.status) {
            AttemptStatus.PASSED -> Adjudicated(attempt.entry, category, "success", false)
            AttemptStatus.FAILED -> Adjudicated(attempt.entry, category, "failure", false)
            else -> {
              val decision = decisionByPath[Packets.recordPath(attempt.entry)]
              Adjudicated(attempt.entry, category, decision ?: "indeterminate", decision == null)
            }
          }
        }
    // Every planned entry of the campaign, carrying its adjudicated outcome as the status the
    // paired statistic scores (success as passed), so a pair with no executed arm still counts.
    val attemptByEntry = attempts.associateBy { it.entry }
    val adjudicatedByEntry = adjudicated.associateBy { it.entry }
    val planned =
      manifest.plan.map { entry ->
        val record = attemptByEntry[entry]?.record
        val outcome = adjudicatedByEntry[entry]
        val task = requireNotNull(tasks[entry.taskId]) { "no task ${entry.taskId}" }
        Obs(
          taskId = entry.taskId,
          family = task.family ?: task.id,
          category = requireNotNull(task.category) { "task ${task.id} has no category" },
          repeat = entry.repeat,
          model = entry.model,
          cell = entry.cell,
          disposition = record?.disposition,
          status =
            outcome?.let { if (it.score == 1) AttemptStatus.PASSED else AttemptStatus.FAILED },
          interruptions = 0,
          retries = 0,
          budgetExhausted = null,
          endToEndMillis = null,
          firstStreamedOutputMillis = null,
          firstActionableToolCallMillis = null,
          inputTokens = null,
          outputTokens = null,
          footprintMaxBytes = null,
        )
      }
    val modelDecisions = decisions.filter { it.adjudicator != null }
    val provisional = modelDecisions.any { it.confirmedBy == null }
    val confirmed = modelDecisions.isNotEmpty() && !provisional
    val rateLabel =
      when {
        provisional -> PROVISIONAL_RATE_LABEL
        confirmed -> CONFIRMED_RATE_LABEL
        else -> RATE_LABEL
      }
    return buildString {
      if (provisional) {
        appendLine("# Secondary results (provisional, model-adjudicated)")
        appendLine()
        appendLine(
          "**Provisional, model-adjudicated results, pending the maintainer's confirmation.** " +
            "Decisions by adjudicator: ${countBy(decisions) { it.adjudicator }}."
        )
      } else if (confirmed) {
        appendLine("# Secondary results (model-adjudicated, confirmed in the maintainer's stead)")
        appendLine()
        appendLine(
          "**Model-adjudicated results, confirmed in the maintainer's stead: the maintainer " +
            "delegated confirmation of the model decisions.** Decisions by adjudicator: " +
            "${countBy(decisions) { it.adjudicator }}. Decisions by confirmer: " +
            "${countBy(decisions) { it.confirmedBy }}."
        )
      } else {
        appendLine("# Secondary results")
      }
      appendLine()
      appendLine(
        "Human-review attempts replaced by the decisions in adjudication/ (${decisions.size} " +
          "decisions; adjudication/README.md says who made them and how); every other executed " +
          "attempt keeps its automatic outcome. The primary results in SUMMARY.md are " +
          "unchanged. Campaign ${manifest.evaluationVersion}, corpus ${manifest.corpusVersion}."
      )
      appendLine()
      appendLine("## Adjudicated counts")
      appendLine()
      appendLine(
        "| scope | success | failure | still indeterminate | of which undecided | executed | " +
          "$rateLabel |"
      )
      appendLine("|---|---|---|---|---|---|---|")
      appendCounts("overall", adjudicated)
      for (stratum in Stratum.entries) {
        appendCounts("stratum $stratum", adjudicated.filter { it.category.stratum == stratum })
      }
      for (category in TaskCategory.entries) {
        appendCounts("category $category", adjudicated.filter { it.category == category })
      }
      for (model in ModelRole.entries) {
        for (cell in ALL_CELLS) {
          appendCounts(
            "${model.name} / ${cell.tools.name} / ${cell.grammar.label}",
            adjudicated.filter { it.entry.model == model && it.entry.cell == cell },
          )
        }
      }
      appendLine()
      appendLine("## Adjudicated paired deltas")
      appendLine()
      appendLine(
        "Paired by (task, repeat) over executed attempts, success scoring 1 and failure or " +
          "indeterminate 0; delta = mean of score(first) − score(second)."
      )
      appendLine()
      appendLine("| fixed | comparison | pairs | incomplete pairs | delta |")
      appendLine("|---|---|---|---|---|")
      for (model in ModelRole.entries) {
        for (grammar in LlamaMode.entries) {
          appendDelta(
            "${model.name} / ${grammar.label}",
            "state_dependent − all",
            planned,
            { it.model == model && it.cell == Cell(Tools.state_dependent, grammar) },
            { it.model == model && it.cell == Cell(Tools.all, grammar) },
          )
        }
        for (tools in Tools.entries) {
          appendDelta(
            "${model.name} / ${tools.name}",
            "constrained − unconstrained",
            planned,
            { it.model == model && it.cell == Cell(tools, LlamaMode.CONSTRAINED) },
            { it.model == model && it.cell == Cell(tools, LlamaMode.UNCONSTRAINED) },
          )
        }
      }
      for (cell in ALL_CELLS) {
        appendDelta(
          "${cell.tools.name} / ${cell.grammar.label}",
          "candidate − reference",
          planned,
          { it.model == ModelRole.candidate && it.cell == cell },
          { it.model == ModelRole.reference && it.cell == cell },
        )
      }
    }
  }

  /** `name count` per [who] of [decisions] (null: the maintainer, listed last), comma-separated. */
  private fun countBy(
    decisions: List<AdjudicationDecision>,
    who: (AdjudicationDecision) -> String?,
  ): String =
    decisions
      .groupingBy { who(it) ?: MAINTAINER }
      .eachCount()
      .entries
      .sortedWith(compareBy({ it.key == MAINTAINER }, { it.key }))
      .joinToString(", ") { (name, count) -> "$name $count" }

  private fun StringBuilder.appendCounts(scope: String, group: List<Adjudicated>) {
    if (group.isEmpty()) return
    val success = group.count { it.outcome == "success" }
    val rate = String.format(Locale.ROOT, "%.3f", success.toDouble() / group.size)
    appendLine(
      "| $scope | $success | ${group.count { it.outcome == "failure" }} | " +
        "${group.count { it.outcome == "indeterminate" }} | ${group.count { it.undecided }} | " +
        "${group.size} | $rate |"
    )
  }

  /** [CampaignStats.pairedDelta] over the planned entries, paired by (task, repeat). */
  private fun StringBuilder.appendDelta(
    fixed: String,
    comparison: String,
    planned: List<Obs>,
    a: (Obs) -> Boolean,
    b: (Obs) -> Boolean,
  ) {
    val delta = CampaignStats.pairedDelta(planned, a, b) { it.taskId to it.repeat }
    val value =
      delta.value?.let { String.format(Locale.ROOT, "%+.3f", it) } ?: "undefined (no complete pair)"
    appendLine("| $fixed | $comparison | ${delta.pairs} | ${delta.incomplete} | $value |")
  }
}
