package es.wiyarmir.pizca.session

import es.wiyarmir.pizca.ActionId
import es.wiyarmir.pizca.Message
import es.wiyarmir.pizca.RunId
import es.wiyarmir.pizca.SessionId
import es.wiyarmir.pizca.ToolOutcome
import es.wiyarmir.pizca.budget.BudgetUsage
import es.wiyarmir.pizca.budget.Budgets
import es.wiyarmir.pizca.tool.ToolKind
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

public const val SESSION_FORMAT_VERSION: Int = 1

@Serializable
public enum class RunPhase {
  GENERATING,
  VALIDATING,
  AWAITING_CONFIRMATION,
  EXECUTING,
  RECOVERY_REQUIRED,
  COMPLETED,
  STOPPED,
}

@Serializable
public sealed interface ActionStatus {
  @Serializable @SerialName("validated") public data object Validated : ActionStatus

  @Serializable
  @SerialName("awaiting_confirmation")
  public data object AwaitingConfirmation : ActionStatus

  @Serializable @SerialName("started") public data object Started : ActionStatus

  @Serializable
  @SerialName("completed")
  public data class Completed(val outcome: ToolOutcome) : ActionStatus

  @Serializable
  @SerialName("uncertain")
  public data class Uncertain(val message: String) : ActionStatus

  @Serializable
  @SerialName("rejected")
  public data class Rejected(val code: String, val message: String) : ActionStatus

  @Serializable @SerialName("cancelled") public data object Cancelled : ActionStatus
}

@Serializable
public data class ActionRecord(
  val actionId: ActionId,
  val toolName: String,
  val toolVersion: Int,
  val kind: ToolKind,
  val arguments: JsonObject,
  val idempotencyKey: String,
  val status: ActionStatus,
)

@Serializable
public data class PendingConfirmation(
  val actionId: ActionId,
  val toolName: String,
  val toolVersion: Int,
  val arguments: JsonObject,
  val prompt: String,
  val createdAtMillis: Long,
  val expiresAtMillis: Long?,
)

@Serializable
public data class RunState(
  val runId: RunId,
  val phase: RunPhase,
  val budgets: Budgets,
  val usage: BudgetUsage,
  val turn: Int,
  val actions: List<ActionRecord> = emptyList(),
  val pendingConfirmation: PendingConfirmation? = null,
  /** set when phase == RECOVERY_REQUIRED */
  val recoveryActionId: ActionId? = null,
)

@Serializable
public enum class RunOutcome {
  COMPLETED,
  AWAITING_INPUT,
  EXHAUSTED,
  FAILED,
  ABORTED,
  CANCELLED,
}

/**
 * Summary of the most recently archived (terminal) run, kept in [SessionState] so a host can read
 * the outcome of a finished run without subscribing to events.
 */
@Serializable
public data class RunSummary(
  val runId: RunId,
  val outcome: RunOutcome,
  val failureCode: String? = null,
  val message: String? = null,
  val usage: BudgetUsage,
  val finishedAtMillis: Long,
)

@Serializable
public data class SessionState(
  val formatVersion: Int = SESSION_FORMAT_VERSION,
  val sessionId: SessionId,
  val modelId: String,
  val transcript: List<Message> = emptyList(),
  val cumulativeUsage: BudgetUsage = BudgetUsage(),
  val activeRun: RunState? = null,
  val completedActions: List<ActionRecord> = emptyList(),
  val lastRun: RunSummary? = null,
)
