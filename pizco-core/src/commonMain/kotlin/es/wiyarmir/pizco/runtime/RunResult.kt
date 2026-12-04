package es.wiyarmir.pizco.runtime

import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.budget.BudgetLimit
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.PendingConfirmation
import es.wiyarmir.pizco.session.StoreFailure
import kotlinx.serialization.json.JsonElement

public data class RunFailure(val code: String, val message: String, val cause: Throwable? = null)

public object FailureCodes {
  public const val MODEL_ERROR: String = "model_error"
  public const val ADAPTER_UNSUPPORTED: String = "adapter_unsupported"
  public const val STORE_CONFLICT: String = "store_conflict"
  public const val STORE_ERROR: String = "store_error"
  public const val STORE_INCOMPATIBLE_FORMAT: String = "store_incompatible_format"
  public const val INVALID_RESUME: String = "invalid_resume"
  public const val CONFIRMATION_EXPIRED: String = "confirmation_expired"
  public const val RECOVERY_ABORTED: String = "recovery_aborted"

  /**
   * A host-supplied callback (policy, context selector, event sink, ...) threw an unexpected
   * exception.
   */
  public const val HOST_ERROR: String = "host_error"

  /** The adapter takes no images, or an image's media type is outside the effective set. */
  public const val UNSUPPORTED_INPUT: String = "unsupported_input"

  /**
   * No image source is configured, the source no longer has the image, it failed, or it broke the
   * reader contract.
   */
  public const val IMAGE_UNAVAILABLE: String = "image_unavailable"

  /** An image's length or SHA-256 differs from its reference, within the size ceiling. */
  public const val IMAGE_DIGEST_MISMATCH: String = "image_digest_mismatch"

  /** A declared or observed image size, or an image count, is beyond an effective limit. */
  public const val IMAGE_LIMIT_EXCEEDED: String = "image_limit_exceeded"
}

public sealed interface RunResult {
  public val runId: RunId

  public data class Completed(override val runId: RunId, val text: String, val usage: BudgetUsage) :
    RunResult

  public data class AwaitingInput(
    override val runId: RunId,
    val question: String,
    val usage: BudgetUsage,
  ) : RunResult

  public data class AwaitingConfirmation(
    override val runId: RunId,
    val pending: PendingConfirmation,
    val usage: BudgetUsage,
  ) : RunResult

  public data class Exhausted(
    override val runId: RunId,
    val limit: BudgetLimit,
    val usage: BudgetUsage,
  ) : RunResult

  public data class Failed(
    override val runId: RunId,
    val failure: RunFailure,
    val usage: BudgetUsage,
  ) : RunResult

  public data class RecoveryRequired(
    override val runId: RunId,
    val action: ActionRecord,
    val usage: BudgetUsage,
  ) : RunResult

  /** Another run owns the session. */
  public data class Busy(override val runId: RunId) : RunResult
}

public sealed interface ConfirmationDecision {
  /**
   * The durable key of the action this decision targets - the host's copy of
   * [RunResult.AwaitingConfirmation]'s `pending.actionKey`.
   */
  public val actionKey: ActionKey

  public data class Approve(override val actionKey: ActionKey) : ConfirmationDecision

  public data class Reject(
    override val actionKey: ActionKey,
    val reason: String = "rejected by user",
  ) : ConfirmationDecision
}

/** Failure modes for [Session.reconcile]. */
public sealed interface ReconcileFailure {
  /** No record with the given action key exists in `completedActions`. */
  public data object NotFound : ReconcileFailure

  /** The record exists but is not an unresolved (`Started`/`Uncertain`) WRITE barrier. */
  public data class NotUnresolved(
    val message: String = "action is not an unresolved WRITE barrier"
  ) : ReconcileFailure

  /** Another run currently owns the session's run lock. */
  public data object Busy : ReconcileFailure

  public data class Store(val failure: StoreFailure) : ReconcileFailure
}

public sealed interface RecoveryResolution {
  /** Host verified the write committed; supply the output to record. */
  public data class Succeeded(val output: JsonElement) : RecoveryResolution

  /** Host verified nothing committed; the runtime records a Failure and lets the model continue. */
  public data class DidNotHappen(val message: String) : RecoveryResolution

  public data object Abort : RecoveryResolution
}
