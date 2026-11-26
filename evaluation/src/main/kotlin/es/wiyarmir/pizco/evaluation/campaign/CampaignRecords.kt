package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.live.AttemptRecord
import es.wiyarmir.pizco.evaluation.live.BudgetRecord
import es.wiyarmir.pizco.evaluation.live.ModelRecord
import kotlinx.serialization.Serializable

/**
 * What a campaign was frozen to. Resuming refuses any difference in the fields
 * [CampaignStore.verifySame] lists, so a resumed campaign is the same experiment.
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
)

/** Written before an attempt runs, so an attempt that never finishes is still on disk. */
@Serializable
data class StartedRecord(val entry: PlanEntry, val startedAt: Long, val executionOrdinal: Int)

/** [replaces] names the quarantined `<stem>.interrupted-<n>` attempts this record supersedes. */
@Serializable
data class CampaignAttempt(
  val entry: PlanEntry,
  val record: AttemptRecord,
  val replaces: List<String> = emptyList(),
)

/** Counts keyed by `"<model>/<tools>/<grammar>"`. */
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
)
