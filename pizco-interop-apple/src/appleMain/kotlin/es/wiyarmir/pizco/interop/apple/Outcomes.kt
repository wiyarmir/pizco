package es.wiyarmir.pizco.interop.apple

/**
 * Export-safe outcome models (spec §2.2).
 *
 * Every class here is final, has no generic parameters, no value classes, no default arguments and
 * no `pizco-core` type in any signature. Ids are `String`, JSON payloads are `String` in the
 * canonical `PizcoJson` encoding, kinds are Kotlin `enum class` (imported by Swift as classes with
 * static instances, so a Swift `switch` needs a `default`; see spec §3).
 *
 * Facade names deliberately shadow their core counterparts: this is the Swift-facing vocabulary.
 * Inside the module the core types are reached through aliases (see `Mapping.kt`).
 */
public enum class RunOutcomeKind {
  COMPLETED,
  AWAITING_INPUT,
  AWAITING_CONFIRMATION,
  EXHAUSTED,
  FAILED,
  RECOVERY_REQUIRED,
  BUSY,
  CANCELLED,
  CLOSED,
}

/**
 * The terminal outcome of a run. Exactly the fields listed for [kind] are non-null; everything else
 * is null.
 *
 * [runId] is null exactly when core never assigned one (`CANCELLED` before start, `CLOSED`); no id
 * is fabricated.
 */
public class RunOutcome(
  public val kind: RunOutcomeKind,
  public val runId: String?,
  public val text: String?,
  public val question: String?,
  public val pendingConfirmation: PendingConfirmation?,
  public val exhaustedLimit: String?,
  public val failure: RunFailure?,
  public val recovery: RecoveryRequest?,
  public val usage: BudgetUsage?,
  public val hostCallbackFailure: String?,
  public val sinkDetached: String?,
  public val lateCompletions: Int,
)

public enum class OpenOutcomeKind {
  OPENED,
  STORE_CONFLICT,
  STORE_INCOMPATIBLE_FORMAT,
  STORE_IO,
  STORE_ERROR,
  CANCELLED,
  CLOSED,
}

/**
 * [lateCompletions] counts the host completions this operation's store calls made after the call
 * had already been decided (R-86); it is per operation, not cumulative.
 */
public class OpenOutcome(
  public val kind: OpenOutcomeKind,
  public val snapshot: SessionSnapshot?,
  public val error: StoreError?,
  public val lateCompletions: Int,
)

public enum class ReconcileOutcomeKind {
  RECONCILED,
  NOT_FOUND,
  NOT_UNRESOLVED,
  BUSY,
  STORE_CONFLICT,
  STORE_INCOMPATIBLE_FORMAT,
  STORE_IO,
  STORE_ERROR,
  INVALID_ARGUMENT,
  CANCELLED,
  CLOSED,
}

/**
 * [message] explains a kind that is not a store failure - today
 * [ReconcileOutcomeKind.NOT_UNRESOLVED], whose core counterpart says which barrier was refused and
 * why. [lateCompletions] is this operation's late host completions (R-86).
 */
public class ReconcileOutcome(
  public val kind: ReconcileOutcomeKind,
  public val snapshot: SessionSnapshot?,
  public val error: StoreError?,
  public val message: String?,
  public val lateCompletions: Int,
)

public enum class StoreErrorKind {
  CONFLICT,
  INCOMPATIBLE_FORMAT,
  IO,
  REVISION_MISMATCH,
}

/** [currentRevision] is set only when the store knew the revision it conflicted with. */
public class StoreError(
  public val kind: StoreErrorKind,
  public val message: String,
  public val currentRevision: Long?,
)

/** [code] is one of core's `FailureCodes` values, unchanged. */
public class RunFailure(public val code: String, public val message: String)

public class BudgetUsage(
  public val turns: Int,
  public val toolCalls: Int,
  public val repairs: Int,
  public val elapsedMillis: Long,
)

/**
 * Core's `Budgets` with the `Duration` fields flattened to milliseconds. Core's `cleanupDeadline`
 * is not on the boundary; [toCore] leaves it at its core default.
 *
 * [maxOutputTokens] is on the boundary because a host that bounds a run in wall time and not in
 * tokens has not bounded a generation at all: the llama adapter forwards an absent cap to the shim
 * as "no cap", and the generation then runs to the context or to the deadline (R-225). `0` is
 * core's own default of "unset".
 */
public class Budgets(
  public val maxTurns: Int,
  public val maxToolCalls: Int,
  public val maxRepairs: Int,
  public val wallDeadlineMillis: Long,
  public val maxArgumentBytes: Int,
  public val maxToolResultBytes: Int,
  public val maxOutputTokens: Int = 0,
)

public class SessionConfig(
  public val instructions: String,
  public val budgets: Budgets,
  public val deduplicateWrites: Boolean,
  public val maxTranscriptMessages: Int,
)

/** A write awaiting the host's approval. [argumentsJson] is a canonical JSON object. */
public class PendingConfirmation(
  public val actionId: String,
  public val actionKey: String,
  public val toolName: String,
  public val toolVersion: Int,
  public val argumentsJson: String,
  public val prompt: String,
  public val createdAtEpochMillis: Long,
  public val expiresAtEpochMillis: Long?,
)

/**
 * Everything `recover`/`reconcile` need after a session was recreated: the durable identifiers of
 * the write whose outcome is unknown. [argumentsJson] is a canonical JSON object.
 */
public class RecoveryRequest(
  public val actionId: String,
  public val actionKey: String,
  public val toolName: String,
  public val toolVersion: Int,
  public val argumentsJson: String,
  public val idempotencyKey: String,
)

public enum class ConfirmationDecisionKind {
  APPROVE,
  REJECT,
}

/**
 * [reason] is used by [ConfirmationDecisionKind.REJECT] only; null falls back to core's default.
 */
public class ConfirmationDecision(
  public val kind: ConfirmationDecisionKind,
  public val actionKey: String,
  public val reason: String?,
)

public enum class RecoveryResolutionKind {
  SUCCEEDED,
  DID_NOT_HAPPEN,
  ABORT,
}

/**
 * [outputJson] is required by [RecoveryResolutionKind.SUCCEEDED], [message] by
 * [RecoveryResolutionKind.DID_NOT_HAPPEN]; [RecoveryResolutionKind.ABORT] needs neither and is
 * rejected by `reconcile` (spec §2.2: `INVALID_ARGUMENT`), validated by the caller.
 */
public class RecoveryResolution(
  public val kind: RecoveryResolutionKind,
  public val outputJson: String?,
  public val message: String?,
)
