package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.TraceEntry
import es.wiyarmir.pizco.evaluation.live.AttemptRecord
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The mechanism measures of one attempt (spec §3.4), reported beside the rule and never part of it.
 * A search is an executed `search_recipes` action (dispatched or deduplicated); a rejected proposal
 * is an invalid proposal, not a search. [firstSearchHasQuery] and [firstSearchEmpty] are null when
 * the attempt made no search. A hinted search is one whose output carries B's hint fields;
 * [hintedFollowedBySearch] counts the hinted searches some later search follows, and
 * [constraintDrops] the searches right after a hinted one that lack a tag it carried, or its
 * `maxPrepMinutes` (absent or larger).
 */
data class MechanismObs(
  val firstSearchHasQuery: Boolean?,
  val firstSearchEmpty: Boolean?,
  val searches: Int,
  val awaitingInput: Boolean,
  val committedSaves: Int,
  val hintedSearches: Int,
  val hintedFollowedBySearch: Int,
  val constraintDrops: Int,
)

object Mechanism {
  /** How every `search_recipes` output starts in the transcript, whichever contract ran. */
  private const val SEARCH_OUTPUT = "{\"recipes\":"

  /** How an output that returned no recipes starts. */
  internal const val EMPTY_SEARCH_OUTPUT = "{\"recipes\":[]"

  /**
   * Every executed search of [record] (dispatched or deduplicated) with its output, or null when
   * the two do not pair. Search arguments come from [AttemptRecord.trace]; results from the `tool`
   * entries of [AttemptRecord.redactedTranscript] that are search outputs, in the same order, one
   * per search whose outcome is a success. A search that failed has no output (null) and returned
   * no recipes list.
   */
  internal fun searchResults(record: AttemptRecord): List<Pair<TraceEntry, String?>>? {
    val searches =
      record.trace.filter {
        it.toolName == DinnerToolNames.SEARCH && (it.dispatched || it.deduplicated)
      }
    val outputs =
      record.redactedTranscript
        .filter { it.role == "tool" && it.text.startsWith(SEARCH_OUTPUT) }
        .map { it.text }
    if (searches.count { it.outcomeCode == null } != outputs.size) return null
    val remaining = outputs.iterator()
    return searches.map { it to if (it.outcomeCode == null) remaining.next() else null }
  }

  fun of(record: AttemptRecord): MechanismObs {
    val paired =
      checkNotNull(searchResults(record)) {
        "${record.taskId}: the successful searches in the trace and the search outputs in the " +
          "transcript differ in number"
      }
    val searches = paired.map { it.first }
    val results = paired.map { it.second }
    val hinted = results.map { it != null && hinted(it) }
    val first = searches.firstOrNull()
    return MechanismObs(
      firstSearchHasQuery = first?.let { hasQuery(it) },
      firstSearchEmpty = first?.let { results.first()?.startsWith(EMPTY_SEARCH_OUTPUT) == true },
      searches = searches.size,
      awaitingInput = record.terminal == "awaiting_input",
      committedSaves = record.finalState?.ledger?.size ?: 0,
      hintedSearches = hinted.count { it },
      hintedFollowedBySearch = hinted.dropLast(1).count { it },
      constraintDrops =
        searches.indices.count { i ->
          hinted[i] && i + 1 < searches.size && drops(searches[i], searches[i + 1])
        },
    )
  }

  private fun hasQuery(search: TraceEntry): Boolean = search.arguments.field("query") != null

  /** B's hint is on an empty output only, so the text is never cut short by the transcript. */
  private fun hinted(output: String): Boolean {
    if (!output.startsWith(EMPTY_SEARCH_OUTPUT)) return false
    return Json.parseToJsonElement(output).jsonObject.field("queryMatchedNothing") != null
  }

  /** [next] lacks a tag [hinted] carried, or its time limit (absent or larger). */
  private fun drops(hinted: TraceEntry, next: TraceEntry): Boolean {
    val tags = tags(next)
    if (!tags.containsAll(tags(hinted))) return true
    val limit = hinted.arguments.field("maxPrepMinutes")?.jsonPrimitive?.intOrNull ?: return false
    val following = next.arguments.field("maxPrepMinutes")?.jsonPrimitive?.intOrNull
    return following == null || following > limit
  }

  private fun tags(search: TraceEntry): Set<String> =
    search.arguments.field("tags")?.jsonArray?.map { it.jsonPrimitive.content }?.toSet()
      ?: emptySet()

  /** The value of [name], null when absent or JSON null. */
  private fun JsonObject?.field(name: String) = this?.get(name)?.takeUnless { it is JsonNull }
}
