package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.Pizco
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.evaluation.corpus.AcceptableGrade
import es.wiyarmir.pizco.evaluation.live.HumanReviewRecord
import es.wiyarmir.pizco.examples.dinner.CommittedOperation
import es.wiyarmir.pizco.examples.dinner.Plan
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** One action's life, keyed by its durable action key. [outcomeCode] null means success. */
@Serializable
data class TraceEntry(
  val runId: String,
  val actionId: String,
  val actionKey: String,
  val toolName: String,
  val arguments: JsonObject?,
  val dispatched: Boolean,
  val deduplicated: Boolean,
  val outcomeCode: String?,
)

@Serializable
enum class ScenarioStatus {
  PASSED,
  FAILED,
  SKIPPED,
  /** A corpus task no `acceptable` entry holds and one is unresolved (M4.3 spec §4.3). */
  HUMAN_REVIEW,
  /** Run without grading (the smoke mode, M4.4 §1.10): no predicate ran. */
  NOT_GRADED,
}

@Serializable data class RunUsage(val runId: String, val usage: BudgetUsage)

@Serializable
data class ScenarioReport(
  val scenarioId: String,
  val scenarioVersion: Int,
  val catalogue: String,
  val adapter: String?,
  val status: ScenarioStatus,
  val skipReason: String? = null,
  /** e.g. "completed", "failed(store_error)", "awaiting_confirmation". */
  val terminal: String? = null,
  /** The development task's `expected` predicates; empty for a corpus task. */
  val predicates: List<PredicateResult> = emptyList(),
  /** A corpus task's any-of grade; its status is this report's [status]. */
  val acceptableGrade: AcceptableGrade? = null,
  val trace: List<TraceEntry> = emptyList(),
  val ledger: List<CommittedOperation> = emptyList(),
  /** The repository's plans after the run, in id order: the final domain state. */
  val finalPlans: List<Plan> = emptyList(),
  val saveInvocations: Int = 0,
  val driverViolations: List<String> = emptyList(),
  val usageByRun: List<RunUsage> = emptyList(),
  val totalUsage: BudgetUsage = BudgetUsage(),
  val wallMillis: Long = 0,
  /** Every `AwaitingInput` question of the run, in order. */
  val awaitingInputQuestions: List<String> = emptyList(),
  /**
   * Set when the clarification driver refused to answer a question and ended the attempt. Evidence
   * only for a corpus task, whose status comes from [acceptableGrade].
   */
  val humanReview: HumanReviewRecord? = null,
  /** Event ordinals of the `AwaitingInput` results, and of the first dispatched `save_plan`. */
  val askOrdinals: List<Int> = emptyList(),
  val firstSaveDispatchOrdinal: Int? = null,
  val pizcoVersion: String = Pizco.VERSION,
  val commit: String? = System.getenv("PIZCO_COMMIT"),
)
