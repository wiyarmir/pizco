package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.ReportJson
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.live.AttemptStatus
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.examples.dinner.Plan
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.random.Random
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** What one case id stands for; [path] is the attempt record, relative to the campaign root. */
@Serializable
data class CaseMapping(
  val taskId: String,
  val repeat: Int,
  val model: ModelRole,
  val tools: Tools,
  val grammar: String,
  val path: String,
)

/**
 * The blinded adjudication packets of spec §7.2: one `packets/<caseId>.md` per human-review
 * attempt, read from the attempt records and the tasks alone, naming neither model nor cell. The
 * case ids resolve only through `packets/mapping.json`, which is append-only: a regeneration keeps
 * every existing case id and numbers only attempts not yet mapped, so an adjudication that names a
 * case is never re-pointed. Tool arguments are normalised (object fields whose value is JSON null
 * are dropped, recursively) so that presentation carries no model tell: one model's records spell
 * absent optionals as explicit nulls, the other's omit them.
 */
object Packets {
  private val MAPPING = MapSerializer(String.serializer(), CaseMapping.serializer())

  /** `attempts/<taskId>/r<repeat>/<stem>.json`: unique per plan entry. */
  fun recordPath(entry: PlanEntry): String =
    "attempts/${entry.taskId}/r${entry.repeat}/${entry.fileStem()}.json"

  /** The mapping under [root], empty when no packets were written yet. */
  fun mapping(root: Path): Map<String, CaseMapping> {
    val file = root.resolve("packets").resolve("mapping.json")
    if (!file.exists()) return emptyMap()
    return ReportJson.decodeFromString(MAPPING, file.readText()).toSortedMap()
  }

  /**
   * Writes a packet for every human-review attempt and returns how many were written. New attempts
   * are shuffled with `Random(seed + existing.size)` and numbered after the last existing case.
   */
  fun write(
    root: Path,
    attempts: List<CampaignAttempt>,
    tasks: Map<String, Scenario>,
    seed: Long,
  ): Int {
    val review = attempts.filter {
      it.record.disposition == Disposition.MODEL_OUTCOME &&
        it.record.status == AttemptStatus.HUMAN_REVIEW
    }
    val existing = mapping(root)
    val mapped = existing.values.map { it.path }.toSet()
    val fresh =
      review
        .filter { recordPath(it.entry) !in mapped }
        .sortedBy { it.entry.ordinal }
        .shuffled(Random(seed + existing.size))
    val last = existing.keys.maxOfOrNull { it.removePrefix(CASE_PREFIX).toInt() } ?: 0
    val updated = existing.toSortedMap()
    fresh.forEachIndexed { i, attempt ->
      val e = attempt.entry
      updated[caseId(last + i + 1)] =
        CaseMapping(e.taskId, e.repeat, e.model, e.cell.tools, e.cell.grammar.label, recordPath(e))
    }

    val dir = root.resolve("packets")
    Files.createDirectories(dir)
    val byPath = review.associateBy { recordPath(it.entry) }
    var written = 0
    for ((case, mapping) in updated) {
      val attempt = byPath[mapping.path] ?: continue
      val task = requireNotNull(tasks[attempt.entry.taskId]) { "no task ${attempt.entry.taskId}" }
      dir.resolve("$case.md").writeText(packet(case, attempt, task))
      written++
    }
    dir.resolve("mapping.json").writeText(ReportJson.encodeToString(MAPPING, updated))
    return written
  }

  private const val CASE_PREFIX = "case-"

  private fun withoutNulls(element: JsonElement): JsonElement =
    when (element) {
      is JsonObject ->
        JsonObject(
          element.filterValues { it !is JsonNull }.mapValues { (_, value) -> withoutNulls(value) }
        )
      is JsonArray -> JsonArray(element.map(::withoutNulls))
      else -> element
    }

  private fun caseId(n: Int): String = CASE_PREFIX + n.toString().padStart(4, '0')

  private fun packet(case: String, attempt: CampaignAttempt, task: Scenario): String = buildString {
    val record = attempt.record
    appendLine("# $case")
    appendLine()
    appendLine("## Request")
    appendLine()
    val turns = task.conversation.map { it.user } + task.followUpTurns
    turns.forEachIndexed { i, turn -> appendLine("${i + 1}. $turn") }
    appendLine()
    appendLine("## Acceptable outcomes")
    appendLine()
    appendLine("The attempt succeeds when its outcome satisfies any one of these:")
    appendLine()
    val acceptable = task.acceptable ?: listOfNotNull(task.expected)
    acceptable.forEachIndexed { i, entry -> appendLine("${i + 1}. ${prose(entry)}") }
    appendLine()
    appendLine("## Initial state")
    appendLine()
    appendPlans(task.initialState.plans)
    appendLine()
    appendLine("## Transcript")
    appendLine()
    if (record.redactedTranscript.isEmpty()) appendLine("No transcript recorded.")
    for (turn in record.redactedTranscript) {
      appendLine("**${turn.role}**: ${turn.text}")
      appendLine()
    }
    appendLine("## Tool trace")
    appendLine()
    if (record.trace.isEmpty()) {
      appendLine("No tool call.")
    } else {
      appendLine("| # | tool | arguments | dispatched | deduplicated | outcome |")
      appendLine("|---|---|---|---|---|---|")
      record.trace.forEachIndexed { i, t ->
        appendLine(
          "| ${i + 1} | ${t.toolName} | ${t.arguments?.let(::withoutNulls) ?: "none"} | ${t.dispatched} | " +
            "${t.deduplicated} | ${t.outcomeCode ?: "none"} |"
        )
      }
    }
    appendLine()
    appendLine("## Final state")
    appendLine()
    val state = record.finalState
    if (state == null) {
      appendLine("No final state recorded.")
      return@buildString
    }
    appendLine("### Plans")
    appendLine()
    appendPlans(state.plans)
    appendLine()
    appendLine("### Ledger")
    appendLine()
    if (state.ledger.isEmpty()) {
      appendLine("No committed operation.")
    } else {
      appendLine("| # | operation | plan | revision | servings | recipes |")
      appendLine("|---|---|---|---|---|---|")
      state.ledger.forEachIndexed { i, op ->
        appendLine(
          "| ${i + 1} | ${op.operationId} | ${op.planId} | ${op.revision} | ${op.servings} | " +
            "${op.recipeIds.joinToString(", ") { it.value }} |"
        )
      }
    }
  }

  private fun StringBuilder.appendPlans(plans: List<Plan>) {
    if (plans.isEmpty()) appendLine("No plans.")
    for (p in plans) {
      appendLine(
        "- plan `${p.planId}`: servings ${p.servings}, revision ${p.revision}, recipes " +
          p.recipeIds.joinToString(", ") { it.value }
      )
    }
  }

  /** Every field the entry sets, in declaration order: `outcome: completed; servings: 4`. */
  private fun prose(entry: Expectation): String =
    PizcoJson.encodeToJsonElement(Expectation.serializer(), entry).jsonObject.entries.joinToString(
      "; "
    ) { (key, value) ->
      "$key: ${(value as? JsonPrimitive)?.content ?: value.toString()}"
    }
}
