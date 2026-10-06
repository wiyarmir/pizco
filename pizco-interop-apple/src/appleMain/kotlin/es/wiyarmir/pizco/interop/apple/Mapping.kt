package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.budget.BudgetUsage as CoreBudgetUsage
import es.wiyarmir.pizco.budget.Budgets as CoreBudgets
import es.wiyarmir.pizco.runtime.ConfirmationDecision as CoreConfirmationDecision
import es.wiyarmir.pizco.runtime.ReconcileFailure
import es.wiyarmir.pizco.runtime.RecoveryResolution as CoreRecoveryResolution
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.SessionSnapshot as CoreSessionSnapshot
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.PendingConfirmation as CorePendingConfirmation
import es.wiyarmir.pizco.session.RunSummary
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.StoreFailure
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.json.JsonObject

/**
 * Core → facade (and back) translation of the outcome and snapshot models; everything it produces
 * is export-safe (spec §1). The other files that name a `pizco-core` type are `Tools.kt` and
 * `SchemaSubset.kt`, which adapt the host's tools onto core's `Tool`/`Schema` rather than translate
 * results.
 *
 * `hostCallbackFailure`, `sinkDetached` and `lateCompletions` describe the bridge, not core, so
 * they are absent/zero here — the session handle (task 6) fills them in.
 */
internal fun RunResult.toOutcome(): RunOutcome =
  when (this) {
    is RunResult.Completed ->
      runOutcome(RunOutcomeKind.COMPLETED, runId.value, text = text, usage = usage.toFacade())
    is RunResult.AwaitingInput ->
      runOutcome(
        RunOutcomeKind.AWAITING_INPUT,
        runId.value,
        question = question,
        usage = usage.toFacade(),
      )
    is RunResult.AwaitingConfirmation ->
      runOutcome(
        RunOutcomeKind.AWAITING_CONFIRMATION,
        runId.value,
        pendingConfirmation = pending.toFacade(),
        usage = usage.toFacade(),
      )
    is RunResult.Exhausted ->
      runOutcome(
        RunOutcomeKind.EXHAUSTED,
        runId.value,
        exhaustedLimit = limit.name,
        usage = usage.toFacade(),
      )
    is RunResult.Failed ->
      runOutcome(
        RunOutcomeKind.FAILED,
        runId.value,
        failure = RunFailure(failure.code, failure.message),
        usage = usage.toFacade(),
      )
    is RunResult.RecoveryRequired ->
      runOutcome(
        RunOutcomeKind.RECOVERY_REQUIRED,
        runId.value,
        recovery = action.toRecoveryRequest(),
        usage = usage.toFacade(),
      )
    is RunResult.Busy -> runOutcome(RunOutcomeKind.BUSY, runId.value)
  }

/** Named-argument builder so each branch above lists exactly the fields its kind carries. */
private fun runOutcome(
  kind: RunOutcomeKind,
  runId: String?,
  text: String? = null,
  question: String? = null,
  pendingConfirmation: PendingConfirmation? = null,
  exhaustedLimit: String? = null,
  failure: RunFailure? = null,
  recovery: RecoveryRequest? = null,
  usage: BudgetUsage? = null,
): RunOutcome =
  RunOutcome(
    kind = kind,
    runId = runId,
    text = text,
    question = question,
    pendingConfirmation = pendingConfirmation,
    exhaustedLimit = exhaustedLimit,
    failure = failure,
    recovery = recovery,
    usage = usage,
    hostCallbackFailure = null,
    sinkDetached = null,
    lateCompletions = 0,
  )

internal fun StoreFailure.toStoreError(): StoreError =
  when (this) {
    is StoreFailure.Conflict ->
      StoreError(
        StoreErrorKind.CONFLICT,
        "store revision conflict",
        current?.revision,
      )
    is StoreFailure.IncompatibleFormat ->
      StoreError(
        StoreErrorKind.INCOMPATIBLE_FORMAT,
        "session format version $found is not supported (expected $expected)",
        null,
      )
    // Core's StoreFailure is sealed, so the facade's own "the store reordered revisions" case
    // travels as an Io whose message begins with REVISION_MISMATCH_PREFIX (raised in `Store.kt`,
    // the only place that produces it). Recognising the prefix here is the other half of that
    // coupling; change one site and this one must change with it.
    is StoreFailure.Io ->
      if (message.startsWith(REVISION_MISMATCH_PREFIX)) {
        StoreError(StoreErrorKind.REVISION_MISMATCH, message, null)
      } else {
        StoreError(StoreErrorKind.IO, message, null)
      }
  }

internal fun StoreError.toReconcileOutcomeKind(): ReconcileOutcomeKind =
  when (kind) {
    StoreErrorKind.CONFLICT -> ReconcileOutcomeKind.STORE_CONFLICT
    StoreErrorKind.INCOMPATIBLE_FORMAT -> ReconcileOutcomeKind.STORE_INCOMPATIBLE_FORMAT
    StoreErrorKind.IO -> ReconcileOutcomeKind.STORE_IO
    StoreErrorKind.REVISION_MISMATCH -> ReconcileOutcomeKind.STORE_ERROR
  }

internal fun StoreError.toOpenOutcomeKind(): OpenOutcomeKind =
  when (kind) {
    StoreErrorKind.CONFLICT -> OpenOutcomeKind.STORE_CONFLICT
    StoreErrorKind.INCOMPATIBLE_FORMAT -> OpenOutcomeKind.STORE_INCOMPATIBLE_FORMAT
    StoreErrorKind.IO -> OpenOutcomeKind.STORE_IO
    StoreErrorKind.REVISION_MISMATCH -> OpenOutcomeKind.STORE_ERROR
  }

internal fun ReconcileFailure.toReconcileOutcome(): ReconcileOutcome =
  when (this) {
    ReconcileFailure.NotFound ->
      ReconcileOutcome(ReconcileOutcomeKind.NOT_FOUND, null, null, null, 0)
    is ReconcileFailure.NotUnresolved ->
      ReconcileOutcome(ReconcileOutcomeKind.NOT_UNRESOLVED, null, null, message, 0)
    ReconcileFailure.Busy -> ReconcileOutcome(ReconcileOutcomeKind.BUSY, null, null, null, 0)
    is ReconcileFailure.Store ->
      failure.toStoreError().let {
        ReconcileOutcome(it.toReconcileOutcomeKind(), null, it, null, 0)
      }
  }

internal fun CoreSessionSnapshot.toFacade(): SessionSnapshot =
  SessionSnapshot(
    sessionId = sessionId.value,
    revision = revision,
    modelId = state.modelId,
    transcriptSize = state.transcript.size,
    cumulativeUsage = state.cumulativeUsage.toFacade(),
    pendingConfirmation = state.activeRun?.pendingConfirmation?.toFacade(),
    unresolvedActions = state.unresolvedActions(),
    lastRun = state.lastRun?.toFacade(),
    droppedMessages = state.droppedMessages,
    stateJson = PizcoJson.encodeToString(SessionState.serializer(), state),
  )

internal fun CoreBudgetUsage.toFacade(): BudgetUsage =
  BudgetUsage(
    turns = turns,
    toolCalls = toolCalls,
    repairs = repairs,
    elapsedMillis = elapsedMillis,
  )

internal fun Budgets.toCore(): CoreBudgets =
  CoreBudgets(
    maxTurns = maxTurns,
    maxToolCalls = maxToolCalls,
    maxRepairs = maxRepairs,
    wallDeadline = wallDeadlineMillis.milliseconds,
    maxArgumentBytes = maxArgumentBytes,
    maxToolResultBytes = maxToolResultBytes,
    maxOutputTokens = maxOutputTokens.takeIf { it > 0 },
  )

internal fun ConfirmationDecision.toCore(): CoreConfirmationDecision =
  when (kind) {
    ConfirmationDecisionKind.APPROVE -> CoreConfirmationDecision.Approve(ActionKey(actionKey))
    ConfirmationDecisionKind.REJECT ->
      reason?.let { CoreConfirmationDecision.Reject(ActionKey(actionKey), it) }
        ?: CoreConfirmationDecision.Reject(ActionKey(actionKey))
  }

/**
 * What is wrong with this resolution, or null when nothing is. Checked by `startRecover` and
 * `startReconcile` **before** [toCore], so a host that leaves out a field it owes gets an outcome
 * naming the field rather than an exception crossing the boundary.
 */
internal fun RecoveryResolution.invalidReason(): String? =
  when (kind) {
    RecoveryResolutionKind.SUCCEEDED ->
      when {
        outputJson == null -> "RecoveryResolution.SUCCEEDED requires outputJson"
        !outputJson.isJson() -> "RecoveryResolution.SUCCEEDED requires outputJson to be valid JSON"
        else -> null
      }
    RecoveryResolutionKind.DID_NOT_HAPPEN ->
      if (message == null) "RecoveryResolution.DID_NOT_HAPPEN requires a message" else null
    RecoveryResolutionKind.ABORT -> null
  }

private fun String.isJson(): Boolean =
  try {
    PizcoJson.parseToJsonElement(this)
    true
  } catch (_: IllegalArgumentException) {
    false
  }

/**
 * `ABORT` maps to core's `Abort` here; `reconcile` rejects it as `INVALID_ARGUMENT` before core's
 * `require` is reached. Every other missing field is refused by [invalidReason] before this is
 * called, which is why the two branches below cannot be reached with a null.
 */
internal fun RecoveryResolution.toCore(): CoreRecoveryResolution =
  when (kind) {
    RecoveryResolutionKind.SUCCEEDED ->
      CoreRecoveryResolution.Succeeded(
        PizcoJson.parseToJsonElement(
          outputJson ?: error("unreachable: guarded by RecoveryResolution.invalidReason()")
        )
      )
    RecoveryResolutionKind.DID_NOT_HAPPEN ->
      CoreRecoveryResolution.DidNotHappen(
        message ?: error("unreachable: guarded by RecoveryResolution.invalidReason()")
      )
    RecoveryResolutionKind.ABORT -> CoreRecoveryResolution.Abort
  }

private fun CorePendingConfirmation.toFacade(): PendingConfirmation =
  PendingConfirmation(
    actionId = actionId.value,
    actionKey = actionKey.value,
    toolName = toolName,
    toolVersion = toolVersion,
    argumentsJson = arguments.encode(),
    prompt = prompt,
    createdAtEpochMillis = createdAtMillis,
    expiresAtEpochMillis = expiresAtMillis,
  )

/**
 * Core records no start time for an action, so `RecoveryRequest` carries none: `ActionRecord` has
 * `actionId`, `key`, `toolName`, `toolVersion`, `kind`, `arguments`, `idempotencyKey`, `status` and
 * `committed`, and `ActionStatus.Started` is a `data object`.
 */
private fun ActionRecord.toRecoveryRequest(): RecoveryRequest =
  RecoveryRequest(
    actionId = actionId.value,
    actionKey = key.value,
    toolName = toolName,
    toolVersion = toolVersion,
    argumentsJson = arguments.encode(),
    idempotencyKey = idempotencyKey,
  )

/**
 * Every `Started`/`Uncertain` barrier in the state, active run first, then the historical ones -
 * the same union core's own barrier scan takes
 * (`RunStateTransitions.pairOrphanedAssistantToolCalls` reads `activeRun.actions +
 * completedActions`). A `RECOVERY_REQUIRED` run is deliberately left unarchived by core, so
 * omitting the active run would hide exactly the barrier a recreated session has to resolve.
 */
private fun SessionState.unresolvedActions(): List<UnresolvedAction> =
  (activeRun?.actions.orEmpty()).filter { it.isUnresolved() }.map { it.toUnresolvedAction(false) } +
    completedActions.filter { it.isUnresolved() }.map { it.toUnresolvedAction(true) }

private fun ActionRecord.isUnresolved(): Boolean =
  status is ActionStatus.Started || status is ActionStatus.Uncertain

private fun ActionRecord.toUnresolvedAction(reconcileAddressable: Boolean): UnresolvedAction =
  UnresolvedAction(
    actionId = actionId.value,
    actionKey = key.value,
    toolName = toolName,
    toolVersion = toolVersion,
    argumentsJson = arguments.encode(),
    idempotencyKey = idempotencyKey,
    status = status.durableName(),
    reconcileAddressable = reconcileAddressable,
  )

/** Core's `@SerialName` for the status, i.e. the name a host also reads out of `stateJson`. */
private fun ActionStatus.durableName(): String =
  when (this) {
    ActionStatus.Validated -> "validated"
    ActionStatus.AwaitingConfirmation -> "awaiting_confirmation"
    ActionStatus.Started -> "started"
    is ActionStatus.Completed -> "completed"
    is ActionStatus.Uncertain -> "uncertain"
    is ActionStatus.Rejected -> "rejected"
    ActionStatus.Cancelled -> "cancelled"
  }

private fun RunSummary.toFacade(): RunSummaryRecord =
  RunSummaryRecord(
    runId = runId.value,
    outcome = outcome.name,
    failureCode = failureCode,
    message = message,
    usage = usage.toFacade(),
    finishedAtEpochMillis = finishedAtMillis,
  )

private fun JsonObject.encode(): String = PizcoJson.encodeToString(JsonObject.serializer(), this)

/**
 * The bridge's own record of what happened around a core result: how many host completions arrived
 * late on this operation's counter (R-86), whether a host event sink was detached, and whether a
 * host callback threw. Core knows none of it, so it is attached here rather than in [toOutcome].
 */
internal fun RunOutcome.withBridge(
  lateCompletions: Int,
  sinkDetached: String?,
  hostCallbackFailure: String?,
): RunOutcome =
  RunOutcome(
    kind = kind,
    runId = runId,
    text = text,
    question = question,
    pendingConfirmation = pendingConfirmation,
    exhaustedLimit = exhaustedLimit,
    failure = failure,
    recovery = recovery,
    usage = usage,
    hostCallbackFailure = hostCallbackFailure,
    sinkDetached = sinkDetached,
    lateCompletions = lateCompletions,
  )

/** The same reconcile outcome with this operation's late-completion count attached (R-86). */
internal fun ReconcileOutcome.withLate(lateCompletions: Int): ReconcileOutcome =
  ReconcileOutcome(kind, snapshot, error, message, lateCompletions)
