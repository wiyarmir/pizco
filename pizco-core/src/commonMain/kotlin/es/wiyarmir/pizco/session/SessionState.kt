package es.wiyarmir.pizco.session

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.tool.ToolKind
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * The session format this build writes. Format 2 carries ordered user parts
 * ([es.wiyarmir.pizco.UserPart]); a record without a `formatVersion` key is format 1, permanently.
 * Decode stored state only through [SessionStateCodec].
 */
public const val SESSION_FORMAT_VERSION: Int = 2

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
  /** Runtime-owned durable identity, stable for the record's whole life; see [ActionKey]. */
  val key: ActionKey,
  val toolName: String,
  val toolVersion: Int,
  val kind: ToolKind,
  val arguments: JsonObject,
  val idempotencyKey: String,
  val status: ActionStatus,
  /**
   * Set when a WRITE tool returned normally (Success), including when the runtime then replaces the
   * outcome with `RESULT_TOO_LARGE`; also set by `recover(Succeeded)`/`reconcile(Succeeded)`. Only
   * a committed record is safe to reuse for dedupe. Defaults to false so old, already-encoded state
   * remains decodable.
   */
  val committed: Boolean = false,
)

@Serializable
public data class PendingConfirmation(
  val actionId: ActionId,
  val actionKey: ActionKey,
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
  val recoveryActionKey: ActionKey? = null,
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

@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class SessionState(
  /** Always encoded, so every write names its format explicitly. */
  @EncodeDefault(EncodeDefault.Mode.ALWAYS) val formatVersion: Int = SESSION_FORMAT_VERSION,
  val sessionId: SessionId,
  val modelId: String,
  val transcript: List<Message> = emptyList(),
  val cumulativeUsage: BudgetUsage = BudgetUsage(),
  val activeRun: RunState? = null,
  val completedActions: List<ActionRecord> = emptyList(),
  val lastRun: RunSummary? = null,
  val droppedMessages: Int = 0,
)
