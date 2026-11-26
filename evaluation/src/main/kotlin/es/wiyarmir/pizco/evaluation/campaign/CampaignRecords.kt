package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.live.AttemptRecord
import es.wiyarmir.pizco.evaluation.live.BudgetRecord
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.ModelRecord
import kotlinx.serialization.Serializable

/**
 * What a campaign was frozen to. Resuming refuses any difference in the fields
 * [CampaignStore.verifySame] lists, so a resumed campaign is the same experiment.
 *
 * [instructionsHash] and [contracts] are the identities of spec §1.3: the system prompt, and per
 * contract in `--contracts` order its advertised interface and output contract. Both are null in a
 * campaign written before them, which ran [LEGACY_SEARCH_CONTRACT] with neither recorded.
 */
@Serializable
data class CampaignManifest(
  val evaluationVersion: String,
  val corpusVersion: String,
  val corpusHash: String,
  val frozenCommit: String?,
  val headCommit: String,
  val createdAt: Long,
  val deadlineEpochMillis: Long?,
  val repeats: Int,
  val seedBase: Int,
  val cells: List<String>,
  val candidate: ModelRecord,
  val reference: ModelRecord,
  val engineBuild: String,
  val budgets: BudgetRecord,
  val plan: List<PlanEntry>,
  val instructionsHash: String? = null,
  val contracts: List<ContractRecord>? = null,
  /** Null for an ordinary campaign, and in every campaign written before the modes. */
  val mode: CampaignMode? = null,
  val label: String? = null,
)

/** A campaign that is not an ordinary graded one (M4.4 §1.10, §4). */
@Serializable
enum class CampaignMode {
  /** Runs the smoke set for the integration checks of §1.10: ungraded, never scored. */
  smoke,
  exploratory,
}

/** Written before an attempt runs, so an attempt that never finishes is still on disk. */
@Serializable
data class StartedRecord(val entry: PlanEntry, val startedAt: Long, val executionOrdinal: Int)

/**
 * [replaces] names the quarantined `<stem>.interrupted-<n>` and retired `<stem>.retry-<n>` attempts
 * this record supersedes.
 */
@Serializable
data class CampaignAttempt(
  val entry: PlanEntry,
  val record: AttemptRecord,
  val replaces: List<String> = emptyList(),
)

/**
 * Counts keyed by `"<model>/<tools>/<grammar>"`. [completed] counts every entry with a final
 * record, whatever its disposition. [resolved] counts only those whose counting final record is a
 * model outcome, [unresolved] every other planned entry by cause, and [retries] the retired
 * infrastructure-failure records; [complete] is true only when every planned entry is resolved
 * (M4.4 §1.7). The four are absent from a campaign written before the rule.
 */
@Serializable
data class Progress(
  val completed: Map<String, Int>,
  val interrupted: Map<String, Int>,
  val unrun: Map<String, Int>,
  val lastStartAt: Long?,
  val finishedAt: Long?,
  val lastAttemptFinishedAt: Long? = null,
  val stops: List<StopRecord>? = null,
  val runnerLogTruncated: Boolean? = null,
  val resolved: Map<String, Int>? = null,
  val unresolved: Map<String, Map<Unresolved, Int>>? = null,
  val retries: Map<String, Int>? = null,
  val complete: Boolean? = null,
)

/** Why a planned entry is not resolved (M4.4 §1.7). */
@Serializable
enum class Unresolved {
  infrastructure_failure,
  harness_defect,
  unsupported_capability,
  interrupted,
  unrun,
}

/**
 * Why an entry whose counting final record has [disposition] (null without one) is unresolved, or
 * null when it is resolved. An entry without a final record is interrupted when it has any retained
 * or live interrupted execution ([interruptions]), including one quarantined whose re-execution has
 * not begun, and unrun otherwise.
 */
internal fun unresolvedCause(disposition: Disposition?, interruptions: Int): Unresolved? =
  when (disposition) {
    Disposition.MODEL_OUTCOME -> null
    Disposition.INFRASTRUCTURE_FAILURE -> Unresolved.infrastructure_failure
    Disposition.HARNESS_DEFECT -> Unresolved.harness_defect
    Disposition.UNSUPPORTED_CAPABILITY -> Unresolved.unsupported_capability
    null -> if (interruptions > 0) Unresolved.interrupted else Unresolved.unrun
  }
