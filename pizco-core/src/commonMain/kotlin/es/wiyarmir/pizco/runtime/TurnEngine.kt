package es.wiyarmir.pizco.runtime

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.catch
import arrow.core.raise.context.raise
import arrow.core.raise.recover as recoverError
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.RetryHint
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.budget.BudgetLimit
import es.wiyarmir.pizco.budget.BudgetTracker
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.policy.PolicyContext
import es.wiyarmir.pizco.policy.PolicyDecision
import es.wiyarmir.pizco.policy.ValidatedAction
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.PendingConfirmation
import es.wiyarmir.pizco.session.RunOutcome
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.RunState
import es.wiyarmir.pizco.session.RunSummary
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import es.wiyarmir.pizco.tool.DecodeFailure
import es.wiyarmir.pizco.tool.RegisteredTool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.canonicalString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement

/** Loads a session's state, creating it if absent. Shared by [Session.open] and [TurnEngine]. */
context(_: Raise<StoreFailure>)
internal suspend fun loadOrCreateSessionState(
  store: SessionStore,
  sessionId: SessionId,
  modelId: String,
): Versioned<SessionState> {
  store.load(sessionId)?.let {
    return it
  }
  val initial = SessionState(sessionId = sessionId, modelId = modelId)
  val revision =
    recoverError({ store.compareAndSet(sessionId, null, initial) }) { failure ->
      when (failure) {
        is StoreFailure.Conflict ->
          return failure.current ?: store.load(sessionId) ?: Versioned(1L, initial)
        else -> raise(failure)
      }
    }
  return Versioned(revision, initial)
}

/**
 * Loads (or creates) a session's state, applies [normaliseReopenedState] to any dangling active run
 * and then [RunStateTransitions.retainTranscript] with the *current* configuration's
 * [maxTranscriptMessages], persisting the result via CAS. Shared by [Session.open] and every
 * [TurnEngine] entry point so a host that skips `open()` sees identical behaviour.
 *
 * A cap lowered since the state was written therefore trims on reopen - unless a concurrent writer
 * wins the CAS race, in which case this call returns the original (un-normalised) snapshot
 * unchanged rather than retrying, and the trim happens at the next write that does land (every
 * engine CAS retains at the current cap). The caller's own next write against that stale revision
 * will then fail with a store conflict, which is a simple and sufficient way to surface the race.
 */
context(_: Raise<StoreFailure>)
internal suspend fun loadNormalisedSessionState(
  store: SessionStore,
  sessionId: SessionId,
  modelId: String,
  epochClock: EpochClock,
  maxTranscriptMessages: Int,
): Versioned<SessionState> {
  val loaded = loadOrCreateSessionState(store, sessionId, modelId)
  val normalised =
    RunStateTransitions.retainTranscript(
      normaliseReopenedState(loaded.value, epochClock.nowMillis()),
      maxTranscriptMessages,
    )
  if (normalised == loaded.value) return loaded
  val revision =
    recoverError({ store.compareAndSet(sessionId, loaded.revision, normalised) }) { failure ->
      when (failure) {
        is StoreFailure.Conflict -> return loaded
        else -> raise(failure)
      }
    }
  return Versioned(revision, normalised)
}

/** The outcome of a single turn-engine step: keep looping, or stop with a terminal [RunResult]. */
internal sealed interface Step {
  data object Continue : Step

  data class Stop(val result: RunResult) : Step
}

/**
 * Runs a single [Session.send]/[Session.resume]/[Session.recover] invocation to completion.
 * Constructed fresh per run; owns the [BudgetTracker] for that run and is the sole writer to the
 * tracked [SessionStore] revision while it is active.
 */
internal class TurnEngine(
  private val sessionId: SessionId,
  private val config: SessionConfig,
  private val snapshotsFlow: MutableStateFlow<SessionSnapshot?>,
  private val onRunIdAssigned: (RunId) -> Unit = {},
) {
  private lateinit var tracked: Versioned<SessionState>
  private lateinit var tracker: BudgetTracker
  private var _runId: RunId? = null
  private val runId: RunId
    get() = _runId!!

  private var events: EventSink? = null
  private var turnCounter: Int = 0

  /**
   * Set before rethrowing a cancellation already handled by [runTurn] or [executeAction]: that
   * handler already persisted the run's terminal/paused state itself, so the generic
   * [stopOnCancellation] in [send] must not also run - it would clobber a WRITE tool's
   * RECOVERY_REQUIRED, or double-persist an already-STOPPED run.
   */
  private var cancellationHandledInExecution = false

  // ---- entry points -------------------------------------------------------------------

  suspend fun send(parts: List<UserPart>, events: EventSink?): RunResult {
    require(parts.isNotEmpty()) { "a user message needs at least one part" }
    this.events = events

    // P-8: images are validated and read before any store access, so a rejection loads, creates,
    // normalises and writes nothing. The bytes read here are discarded.
    rejectImages(parts)?.let {
      return it
    }

    // Deliberately outside the Arrow `catch` below: a throwing host `IdGenerator` (or a store
    // fault surfaced by loadTracked()) must propagate as-is here, exactly as at base, rather
    // than reach hostFailure() before `_runId`/`tracker` are initialised - which would raise a
    // misleading lateinit/NPE instead of the original exception.
    loadTracked()?.let {
      return it
    }

    val existingRun = tracked.value.activeRun
    if (
      existingRun != null &&
        (existingRun.phase == RunPhase.AWAITING_CONFIRMATION ||
          existingRun.phase == RunPhase.RECOVERY_REQUIRED)
    ) {
      return RunResult.Failed(
        existingRun.runId,
        RunFailure(FailureCodes.INVALID_RESUME, "use resume()/recover()"),
        existingRun.usage,
      )
    }

    _runId = RunId(config.idGenerator.next())
    onRunIdAssigned(runId)
    turnCounter = 0
    tracker = BudgetTracker(config.budgets, BudgetUsage(), config.timeSource)
    val newRun =
      RunState(
        runId = runId,
        phase = RunPhase.GENERATING,
        budgets = config.budgets,
        usage = tracker.usage,
        turn = 0,
      )

    return try {
      catch({ loop { startRun(parts, newRun) } }) { e -> hostFailure(e) }
    } catch (e: CancellationException) {
      if (!cancellationHandledInExecution) {
        stopOnCancellation()
      }
      throw e
    }
  }

  suspend fun resume(decision: ConfirmationDecision, events: EventSink?): RunResult {
    this.events = events

    // See send(): deliberately outside the Arrow `catch` below.
    loadTracked()?.let {
      return it
    }

    val run = tracked.value.activeRun
    run?.let { onRunIdAssigned(it.runId) }
    val pending = run?.pendingConfirmation
    if (run == null || run.phase != RunPhase.AWAITING_CONFIRMATION || pending == null) {
      return RunResult.Failed(
        run?.runId ?: RunId("none"),
        RunFailure(FailureCodes.INVALID_RESUME, "no confirmation is pending"),
        run?.usage ?: BudgetUsage(),
      )
    }
    if (decision.actionKey != pending.actionKey) {
      return RunResult.Failed(
        run.runId,
        RunFailure(
          FailureCodes.INVALID_RESUME,
          "decision targets ${decision.actionKey.value}, pending is ${pending.actionKey.value}",
        ),
        run.usage,
      )
    }
    val actionRecord = run.actions.firstOrNull { it.key == pending.actionKey }
    if (
      actionRecord == null ||
        actionRecord.toolName != pending.toolName ||
        actionRecord.toolVersion != pending.toolVersion ||
        actionRecord.arguments != pending.arguments
    ) {
      return RunResult.Failed(
        run.runId,
        RunFailure(
          FailureCodes.INVALID_RESUME,
          "pending confirmation does not match recorded action",
        ),
        run.usage,
      )
    }

    _runId = run.runId
    turnCounter = run.turn
    tracker = BudgetTracker(run.budgets, run.usage, config.timeSource)

    return try {
      catch({ loop { resumeTurn(decision, pending, actionRecord) } }) { e -> hostFailure(e) }
    } catch (e: CancellationException) {
      if (!cancellationHandledInExecution) {
        stopOnCancellation()
      }
      throw e
    }
  }

  suspend fun recover(
    actionKey: ActionKey,
    resolution: RecoveryResolution,
    events: EventSink?,
  ): RunResult {
    this.events = events

    // See send(): deliberately outside the Arrow `catch` below.
    loadTracked()?.let {
      return it
    }

    val run = tracked.value.activeRun
    run?.let { onRunIdAssigned(it.runId) }
    val recoveryActionKey = run?.recoveryActionKey
    if (run == null || run.phase != RunPhase.RECOVERY_REQUIRED || recoveryActionKey == null) {
      return RunResult.Failed(
        run?.runId ?: RunId("none"),
        RunFailure(FailureCodes.INVALID_RESUME, "no recovery is pending"),
        run?.usage ?: BudgetUsage(),
      )
    }
    if (actionKey != recoveryActionKey) {
      return RunResult.Failed(
        run.runId,
        RunFailure(
          FailureCodes.INVALID_RESUME,
          "decision targets ${actionKey.value}, pending is ${recoveryActionKey.value}",
        ),
        run.usage,
      )
    }
    val actionRecord = run.actions.firstOrNull { it.key == recoveryActionKey }
    if (actionRecord == null) {
      return RunResult.Failed(
        run.runId,
        RunFailure(FailureCodes.INVALID_RESUME, "no recovery is pending"),
        run.usage,
      )
    }

    _runId = run.runId
    turnCounter = run.turn
    tracker = BudgetTracker(run.budgets, run.usage, config.timeSource)

    return try {
      catch({ loop { recoverTurn(resolution, actionRecord) } }) { e -> hostFailure(e) }
    } catch (e: CancellationException) {
      if (!cancellationHandledInExecution) {
        stopOnCancellation()
      }
      throw e
    }
  }

  /**
   * The send-time image check (P-8): [validateMessage], then [readImage] for every image part in
   * order. Null when [parts] hold no image or every image passes.
   */
  private suspend fun rejectImages(parts: List<UserPart>): RunResult? {
    if (parts.none { it is UserPart.Image }) return null
    val limits = config.imageLimits.effective(config.adapter.capabilities.imageInput)
    val failure =
      validateMessage(parts, limits)
        ?: limits?.let { effective ->
          parts.firstNotNullOfOrNull { part ->
            (part as? UserPart.Image)?.let {
              readImage(config.imageSource, it.ref, effective).leftOrNull()
            }
          }
        }
        ?: return null
    return RunResult.Failed(RunId(config.idGenerator.next()), failure, BudgetUsage())
  }

  // ---- the turn loop (steps 2-9) -------------------------------------------------------

  private suspend fun loop(firstTurn: suspend () -> Step): RunResult {
    when (val s = firstTurn()) {
      is Step.Stop -> return s.result
      Step.Continue -> {}
    }
    while (true) {
      when (val s = runTurn()) {
        is Step.Stop -> return s.result
        Step.Continue -> {}
      }
    }
  }

  private suspend fun startRun(parts: List<UserPart>, newRun: RunState): Step {
    // Fold a dangling run left behind by a prior crash/store failure (never a paused run - those
    // were rejected in send()) through the same normaliseInterrupted + archive pair every other
    // exit path uses, so its in-flight action is never silently lost or replayed, and it gets a
    // proper lastRun summary.
    val stale = tracked.value.activeRun
    if (stale != null) {
      val normalised =
        RunStateTransitions.normaliseInterrupted(tracked.value, "superseded by a new run")
      val normalisedRun = normalised.activeRun
      if (normalisedRun != null && normalisedRun.phase == RunPhase.RECOVERY_REQUIRED) {
        // The stale run's own unresolved WRITE barrier takes priority over starting a new run:
        // persist the checkpoint and fail closed, exactly like send()'s own pre-existing-paused-
        // run guard.
        val step = persist { normalised }
        if (step is Step.Stop) return step
        return Step.Stop(
          RunResult.Failed(
            normalisedRun.runId,
            RunFailure(FailureCodes.INVALID_RESUME, "use resume()/recover()"),
            normalisedRun.usage,
          )
        )
      }
      val archived =
        RunStateTransitions.archive(
          normalised,
          RunSummary(
            runId = stale.runId,
            outcome = RunOutcome.CANCELLED,
            message = "superseded by a new run",
            usage = stale.usage,
            finishedAtMillis = config.epochClock.nowMillis(),
          ),
        )
      val step = persist { _ ->
        archived.copy(transcript = archived.transcript + Message.User(parts), activeRun = newRun)
      }
      if (step is Step.Stop) return step
    } else {
      val step = persist { s ->
        s.copy(transcript = s.transcript + Message.User(parts), activeRun = newRun)
      }
      if (step is Step.Stop) return step
    }
    emit(RunEvent.RunStarted(runId))?.let {
      return it
    }
    return Step.Continue
  }

  // ---- resume: recheck + dedupe/execute + continue the loop ---------------------------

  private suspend fun resumeTurn(
    decision: ConfirmationDecision,
    pending: PendingConfirmation,
    actionRecord: ActionRecord,
  ): Step {
    var pendingExecution: PendingExecution? = null
    try {
      val now = config.epochClock.nowMillis()
      if (pending.expiresAtMillis != null && now > pending.expiresAtMillis) {
        return rejectResumeAction(
          pending,
          actionRecord,
          FailureCodes.CONFIRMATION_EXPIRED,
          "confirmation expired",
          ErrorCodes.DENIED,
          RetryHint.LATER,
        )
      }
      when (decision) {
        is ConfirmationDecision.Reject ->
          return rejectResumeAction(
            pending,
            actionRecord,
            ErrorCodes.DENIED_BY_USER,
            decision.reason,
            ErrorCodes.DENIED_BY_USER,
            RetryHint.NEVER,
          )
        is ConfirmationDecision.Approve -> {
          val registered =
            config.tools[pending.toolName]
              ?: return finish(
                RunResult.Failed(
                  runId,
                  RunFailure(FailureCodes.INVALID_RESUME, "tool changed"),
                  tracker.usage,
                )
              )
          if (registered.spec.version != pending.toolVersion) {
            return finish(
              RunResult.Failed(
                runId,
                RunFailure(FailureCodes.INVALID_RESUME, "tool changed"),
                tracker.usage,
              )
            )
          }
          val violations = registered.validateSchema(pending.arguments)
          if (violations.isNotEmpty()) {
            return finish(
              RunResult.Failed(
                runId,
                RunFailure(
                  FailureCodes.INVALID_RESUME,
                  "schema violations: ${violations.joinToString()}",
                ),
                tracker.usage,
              )
            )
          }
          val decodedInput: Any? =
            recoverError({ registered.decode(pending.arguments) }) { failure ->
              val message =
                when (failure) {
                  is DecodeFailure.Malformed -> failure.message
                  is DecodeFailure.Invalid -> failure.message
                }
              return finish(
                RunResult.Failed(
                  runId,
                  RunFailure(FailureCodes.INVALID_RESUME, message),
                  tracker.usage,
                )
              )
            }

          val action = ActionRequest(pending.actionId, pending.toolName, pending.arguments)
          val validated =
            ValidatedAction(
              action.id,
              action.toolName,
              registered.spec.version,
              action.arguments,
              decodedInput,
            )
          emit(RunEvent.ActionValidated(runId, validated, actionRecord.key))?.let {
            return it
          }

          val redecision =
            when (val o = decideWithDeadline(validated)) {
              is Outcome.Stopped -> return o.step
              is Outcome.Value -> o.value
            }
          when (redecision) {
            is PolicyDecision.Deny ->
              return rejectResumeAction(
                pending,
                actionRecord,
                ErrorCodes.DENIED,
                redecision.reason,
                ErrorCodes.DENIED,
                RetryHint.NEVER,
              )
            is PolicyDecision.RequireConfirmation,
            PolicyDecision.Allow -> {}
          }

          val idempotencyKey = actionRecord.idempotencyKey
          val step = persist { s ->
            val run = s.activeRun!!
            s.copy(
              activeRun =
                run.copy(
                  actions =
                    replaceOrAppendAction(
                      run.actions,
                      buildActionRecord(
                        action,
                        registered,
                        idempotencyKey,
                        ActionStatus.Validated,
                        actionRecord.key,
                      ),
                    ),
                  phase = RunPhase.VALIDATING,
                  pendingConfirmation = null,
                  usage = tracker.usage,
                )
            )
          }
          if (step is Step.Stop) return step
          pendingExecution =
            when (
              val outcome =
                dedupeOrExecute(action, registered, decodedInput, idempotencyKey, actionRecord.key)
            ) {
              is PrepareOutcome.Halt -> return outcome.step
              is PrepareOutcome.Execute -> outcome.pending
            }
        }
      }
    } catch (e: CancellationException) {
      cancellationHandledInExecution = true
      stopOnCancellation()
      throw e
    }
    return if (pendingExecution != null) executeAction(pendingExecution) else Step.Continue
  }

  /**
   * Clears the pending confirmation, records [actionRecord] as rejected with [code]/[message], and
   * appends model-facing feedback. Used by [resumeTurn]'s expiry/reject/deny paths (the latter for
   * both an immediate [PolicyDecision.Deny] on the initial confirmation and a re-decide [Deny] on
   * `Approve`'s resume-time recheck - both routes end up here).
   *
   * Persisted through the [persistCheckpointRaw]/`cleanupDeadline`-bounded path (R-46), not the
   * ordinary [persist]/`remainingWall()`-bounded one, for the same reason as [completeRecovery]: a
   * resume() reaching this point may have no wall budget left. Pausing itself never spends wall
   * time - a fresh `BudgetTracker` is rebuilt from the persisted `run.usage` on every
   * `resume()`/`recover()`, with its own time-source mark taken at that call's own start, so time
   * spent waiting on a host decision is never counted (see ADR 0004's "Deadline semantics"). The
   * reachable route to zero here is the run's cumulative elapsed already sitting close to
   * `wallDeadline` when the pause was persisted, with this `resume()` call's own prologue
   * (`loadTracked`, the expiry check, ...) consuming whatever last milliseconds remained before
   * reaching this point - so `persist`'s CAS would never even start and the rejection decision -
   * along with its model-facing `ToolResult` feedback - would be silently lost, leaving the
   * archived record `AwaitingConfirmation`'s stale pending action instead. If even the bounded
   * checkpoint CAS itself times out (a hung store), the pause must stay intact - return
   * [RunResult.AwaitingConfirmation] directly (using [pending], unchanged) rather than falling
   * through to a later `Exhausted` that `persistFinalOrFail` would archive as-is.
   */
  private suspend fun rejectResumeAction(
    pending: PendingConfirmation,
    actionRecord: ActionRecord,
    code: String,
    message: String,
    outcomeCode: String,
    retry: RetryHint,
  ): Step {
    val record = actionRecord.copy(status = ActionStatus.Rejected(code, message))
    val persisted =
      recoverError({
        persistCheckpointRaw { s ->
          val run = s.activeRun!!
          s.copy(
            activeRun =
              run.copy(
                actions = replaceOrAppendAction(run.actions, record),
                phase = RunPhase.GENERATING,
                pendingConfirmation = null,
                usage = tracker.usage,
              ),
            transcript =
              s.transcript +
                Message.ToolResult(
                  actionRecord.actionId,
                  actionRecord.toolName,
                  ToolOutcome.Failure(outcomeCode, message, retry),
                ),
          )
        }
      }) { failure ->
        return finish(storeFailureResult(runId, failure, tracker.usage))
      }
    if (persisted == null) {
      return finish(RunResult.AwaitingConfirmation(runId, pending, tracker.usage))
    }
    emit(
        RunEvent.ActionRejected(
          runId,
          actionRecord.actionId,
          actionRecord.toolName,
          code,
          message,
          actionRecord.key,
        )
      )
      ?.let {
        return it
      }
    return Step.Continue
  }

  // ---- recover: resolve a checkpointed WRITE and continue (or abort) the loop ----------

  private suspend fun recoverTurn(
    resolution: RecoveryResolution,
    actionRecord: ActionRecord,
  ): Step =
    when (resolution) {
      is RecoveryResolution.Succeeded ->
        completeRecovery(actionRecord, ToolOutcome.Success(resolution.output), committed = true)
      is RecoveryResolution.DidNotHappen ->
        completeRecovery(
          actionRecord,
          ToolOutcome.Failure(ErrorCodes.TOOL_ERROR, resolution.message, RetryHint.LATER),
          committed = false,
        )
      RecoveryResolution.Abort ->
        finish(
          RunResult.Failed(
            runId,
            RunFailure(FailureCodes.RECOVERY_ABORTED, "recovery aborted by host"),
            tracker.usage,
          )
        )
    }

  /**
   * Records [actionRecord] as Completed with [outcome] (and [committed], per R-29: `Succeeded`
   * commits, `DidNotHappen` does not), clears the recovery checkpoint, and lets the loop continue
   * generating.
   *
   * Persisted through the [persistCheckpointRaw]/`cleanupDeadline`-bounded path (R-46), not the
   * ordinary [persist]/`remainingWall()`-bounded one: by the time a recovery resolution reaches
   * here, remaining wall is typically already zero (the barrier exists precisely because a prior
   * WRITE exhausted it), so `persist`'s CAS would never even start - `withTimeoutOrNull` with a
   * zero duration returns immediately without calling the store - and the verified resolution would
   * be silently lost, leaving the archived record `Uncertain` (the exact P1 this ruling closes). If
   * even the bounded checkpoint CAS itself times out (a hung store), the barrier must stay intact
   * rather than falling through to a later turn's `Exhausted`, which `persistFinalOrFail` would
   * archive as-is (its `alreadyPaused` branch does not re-check for `RECOVERY_REQUIRED`) - return
   * [RunResult.RecoveryRequired] directly instead, exactly like [executeAction]'s own
   * WRITE-deadline checkpoint.
   */
  private suspend fun completeRecovery(
    actionRecord: ActionRecord,
    outcome: ToolOutcome,
    committed: Boolean,
  ): Step {
    val resolved =
      actionRecord.copy(status = ActionStatus.Completed(outcome), committed = committed)
    val persisted =
      recoverError({
        persistCheckpointRaw { s ->
          val run = s.activeRun!!
          s.copy(
            activeRun =
              run.copy(
                actions = replaceOrAppendAction(run.actions, resolved),
                phase = RunPhase.GENERATING,
                recoveryActionKey = null,
                usage = tracker.usage,
              ),
            transcript =
              s.transcript +
                Message.ToolResult(actionRecord.actionId, actionRecord.toolName, outcome),
          )
        }
      }) { failure ->
        return finish(storeFailureResult(runId, failure, tracker.usage))
      }
    if (persisted == null) {
      return finish(RunResult.RecoveryRequired(runId, actionRecord, tracker.usage))
    }
    emit(RunEvent.ActionCompleted(runId, actionRecord.actionId, outcome, actionRecord.key))?.let {
      return it
    }
    return Step.Continue
  }

  private suspend fun runTurn(): Step {
    var pendingExecution: PendingExecution? = null
    try {
      tracker.canStartTurn()?.let {
        return finish(RunResult.Exhausted(runId, it, tracker.usage))
      }
      tracker.recordTurn()
      turnCounter += 1
      persistRun { it.copy(phase = RunPhase.GENERATING, turn = turnCounter) }
        .let { if (it is Step.Stop) return it }

      val policyAllowed =
        withTimeoutOrNull(tracker.remainingWall()) {
          config.policy.allowedTools(
            PolicyContext(sessionId, runId, turnCounter),
            config.tools.names,
          )
        } ?: return finish(RunResult.Exhausted(runId, BudgetLimit.WALL_DEADLINE, tracker.usage))
      val allowed = policyAllowed intersect config.tools.names
      emit(RunEvent.TurnStarted(runId, turnCounter, allowed))?.let {
        return it
      }

      // ContextSelector.select is non-suspending; no deadline boundary applies to it.
      val context = config.contextSelector.select(tracked.value.transcript, config.budgets)
      if (allowed.isNotEmpty() && !config.adapter.capabilities.structuredActions) {
        return finish(
          RunResult.Failed(
            runId,
            RunFailure(
              FailureCodes.ADAPTER_UNSUPPORTED,
              "adapter does not support structured actions",
            ),
            tracker.usage,
          )
        )
      }

      val response =
        when (val outcome = generateWithRepairs(context, allowed)) {
          is Outcome.Stopped -> return outcome.step
          is Outcome.Value -> outcome.value
        }

      val assistantMessage = Message.Assistant(response.text, response.actions)
      persist { s -> s.copy(transcript = s.transcript + assistantMessage) }
        .let { if (it is Step.Stop) return it }
      emit(RunEvent.AssistantMessage(runId, assistantMessage))?.let {
        return it
      }

      if (response.finishReason == FinishReason.ASK_USER) {
        return finish(RunResult.AwaitingInput(runId, response.text, tracker.usage))
      }
      if (response.actions.isEmpty()) {
        return finish(RunResult.Completed(runId, response.text, tracker.usage))
      }

      pendingExecution =
        when (val outcome = prepareAction(response.actions.single(), allowed)) {
          is PrepareOutcome.Halt -> return outcome.step
          is PrepareOutcome.Execute -> outcome.pending
        }
    } catch (e: CancellationException) {
      // Mark handled so send()'s outer handler (below the loop) does not also call
      // stopOnCancellation() as this exception unwinds through it, which would otherwise
      // perform a second, redundant persist.
      cancellationHandledInExecution = true
      stopOnCancellation()
      throw e
    }
    // executeAction() runs outside this try, like resumeTurn's: see its own doc comment for why a
    // cancellation arriving after the tool call itself has returned must not be handled here.
    // pendingExecution is always non-null here (every other path in the try above returns).
    return if (pendingExecution != null) executeAction(pendingExecution) else Step.Continue
  }

  // ---- step 3-4: generation with repairs -----------------------------------------------

  /** The result of a data-producing step that may instead stop the run. */
  private sealed interface Outcome<out T> {
    data class Value<T>(val value: T) : Outcome<T>

    data class Stopped(val step: Step.Stop) : Outcome<Nothing>
  }

  private sealed interface GenOutcome {
    data class Ok(val response: ModelResponse) : GenOutcome

    data class Violation(val reason: String) : GenOutcome
  }

  private suspend fun generateWithRepairs(
    context: List<Message>,
    allowed: Set<String>,
  ): Outcome<ModelResponse> {
    var repairHint: String? = null
    while (true) {
      val images =
        when (val resolved = resolveImages(context)) {
          is Outcome.Stopped -> return resolved
          is Outcome.Value -> resolved.value
        }
      val request =
        ModelRequest(
          config.instructions,
          context,
          config.tools.specs(allowed),
          GenerationLimits(config.budgets.maxOutputTokens, deadline = tracker.remainingWall()),
          repairHint,
          images,
        )
      val outcome =
        when (val o = collect(request)) {
          is Outcome.Stopped -> return o
          is Outcome.Value -> o.value
        }
      val reason =
        when (outcome) {
          is GenOutcome.Violation -> outcome.reason
          is GenOutcome.Ok -> protocolViolationReason(outcome.response)
        }
      if (reason == null) return Outcome.Value((outcome as GenOutcome.Ok).response)

      emit(RunEvent.RepairRequested(runId, reason))?.let {
        return Outcome.Stopped(it)
      }
      tracker.canRepair()?.let { limit ->
        return Outcome.Stopped(finish(RunResult.Exhausted(runId, limit, tracker.usage)))
      }
      tracker.recordRepair()
      repairHint = reason
    }
  }

  /**
   * Resolves [context]'s images for the request about to be built (P-9, P-18): revalidated under
   * the current effective limits and read again every time, first attempt and every repair, with
   * nothing cached. A failure ends the run before that inference. The reads are one suspending host
   * boundary, bounded by the wall deadline like generation (R-486).
   */
  private suspend fun resolveImages(context: List<Message>): Outcome<Map<ImageRef, ByteArray>> {
    // A text-only context keeps the pre-image path: no deadline wrapper, no resolution.
    val hasImage = context.any { m -> m is Message.User && m.content.any { it is UserPart.Image } }
    if (!hasImage) return Outcome.Value(emptyMap())
    val resolved =
      withTimeoutOrNull(tracker.remainingWall()) {
        resolveContext(
          context,
          config.imageSource,
          config.imageLimits.effective(config.adapter.capabilities.imageInput),
        )
      }
        ?: return Outcome.Stopped(
          finish(RunResult.Exhausted(runId, BudgetLimit.WALL_DEADLINE, tracker.usage))
        )
    return when (resolved) {
      is Either.Left ->
        Outcome.Stopped(finish(RunResult.Failed(runId, resolved.value, tracker.usage)))
      is Either.Right -> Outcome.Value(resolved.value)
    }
  }

  private suspend fun collect(request: ModelRequest): Outcome<GenOutcome> {
    var complete: ModelResponse? = null
    var sawSecondComplete = false
    var failure: ModelFailure? = null
    var sinkFailure: Throwable? = null
    var modelError: Throwable? = null
    // The whole adapter collection is one suspending host boundary: a cooperatively-suspending
    // adapter (one that never emits a terminal event) must not hold the run past the wall
    // deadline. `null` here means the deadline elapsed, not an external cancellation -
    // withTimeoutOrNull rethrows that instead of returning null.
    val completedInTime =
      withTimeoutOrNull(tracker.remainingWall()) {
        catch({
          config.adapter
            .generate(request)
            .transformWhile { event ->
              emit(event)
              event !is ModelEvent.Failed && sinkFailure == null
            }
            .collect { event ->
              if (sinkFailure != null) return@collect
              when (event) {
                // The sink call is wrapped in its own Arrow `catch`, but its exception is
                // only stashed here - not raised yet. Raising immediately would unwind
                // through the adapter's own flow/collect frames (host code we don't
                // control), where a generic host exception handler could mistake it for an
                // ordinary exception and swallow or mishandle it. Instead we let this
                // `catch({...})` block return normally and handle it once we are back in
                // this function's own frame, below.
                is ModelEvent.TextDelta ->
                  catch({ events?.emit(RunEvent.TextDelta(runId, event.text)) }) { e ->
                    sinkFailure = e
                  }
                is ModelEvent.Complete ->
                  if (complete != null) sawSecondComplete = true else complete = event.response
                // Asymmetric with the multi-Complete check above: a Failed event received
                // after an earlier Complete simply wins (no "multiple terminal events"
                // violation/repair path for this combination).
                is ModelEvent.Failed -> failure = event.failure
              }
            }
        }) { e ->
          modelError = e
        }
      }
    // finish() is only ever called here, after the timeout block has returned - never from
    // inside it - so a deadline racing an in-progress finish()/persist cannot double-finish the
    // run (call finish twice, or race a second RunFinished emission against the first).
    if (completedInTime == null) {
      return Outcome.Stopped(
        finish(RunResult.Exhausted(runId, BudgetLimit.WALL_DEADLINE, tracker.usage))
      )
    }
    modelError?.let { e ->
      return Outcome.Stopped(
        finish(
          RunResult.Failed(
            runId,
            RunFailure(FailureCodes.MODEL_ERROR, e.message ?: "model error", e),
            tracker.usage,
          )
        )
      )
    }
    sinkFailure?.let {
      return Outcome.Stopped(Step.Stop(hostFailure(it)))
    }
    failure?.let { f ->
      return Outcome.Stopped(
        finish(
          RunResult.Failed(
            runId,
            RunFailure(FailureCodes.MODEL_ERROR, f.message, f.cause),
            tracker.usage,
          )
        )
      )
    }
    return Outcome.Value(
      when {
        sawSecondComplete -> GenOutcome.Violation("multiple completions in one response")
        complete == null -> GenOutcome.Violation("missing completion")
        else -> GenOutcome.Ok(complete)
      }
    )
  }

  /**
   * `policy.decide`, deadline-wrapped: `null` from [withTimeoutOrNull] is the wall deadline (mapped
   * to [RunResult.Exhausted], same as generation/allowedTools/sink boundaries - nothing has run yet
   * for this action, so there is no barrier to prefer over exhaustion here).
   */
  private suspend fun decideWithDeadline(validated: ValidatedAction): Outcome<PolicyDecision> {
    val decision =
      withTimeoutOrNull(tracker.remainingWall()) {
        config.policy.decide(validated, PolicyContext(sessionId, runId, turnCounter))
      }
    return if (decision == null) {
      Outcome.Stopped(finish(RunResult.Exhausted(runId, BudgetLimit.WALL_DEADLINE, tracker.usage)))
    } else {
      Outcome.Value(decision)
    }
  }

  private fun protocolViolationReason(response: ModelResponse): String? =
    when {
      response.finishReason == FinishReason.LENGTH -> "truncated"
      response.finishReason == FinishReason.ERROR -> "model reported an error finish reason"
      response.actions.size > 1 ->
        "batch of ${response.actions.size} actions rejected; send one action per turn"
      response.actions.size == 1 && isDuplicateActionId(response.actions.single().id) ->
        "duplicate action id ${response.actions.single().id.value}"
      else -> null
    }

  private fun isDuplicateActionId(id: ActionId): Boolean =
    tracked.value.activeRun!!.actions.any { it.actionId == id }

  // ---- step 6-7: validate, policy, dedupe ------------------------------------------------

  private data class PendingExecution(
    val action: ActionRequest,
    val registered: RegisteredTool,
    val decodedInput: Any?,
    val idempotencyKey: String,
    val actionKey: ActionKey,
  )

  /** Either an action ready to execute, or a step that halts (continues the loop or stops it). */
  private sealed interface PrepareOutcome {
    data class Execute(val pending: PendingExecution) : PrepareOutcome

    data class Halt(val step: Step) : PrepareOutcome
  }

  private fun buildActionRecord(
    action: ActionRequest,
    registered: RegisteredTool?,
    idempotencyKey: String,
    status: ActionStatus,
    key: ActionKey,
    committed: Boolean = false,
  ): ActionRecord =
    ActionRecord(
      actionId = action.id,
      key = key,
      toolName = action.toolName,
      toolVersion = registered?.spec?.version ?: 0,
      kind = registered?.kind ?: ToolKind.READ,
      arguments = action.arguments,
      idempotencyKey = idempotencyKey,
      status = status,
      committed = committed,
    )

  private suspend fun prepareAction(action: ActionRequest, allowed: Set<String>): PrepareOutcome {
    // Runtime-owned durable identity for this attempt, generated once here (the first point an
    // ActionRecord is built for it) and threaded through every later status update for the same
    // record - never regenerated, never derived from the model's own (reusable) call id (R-42).
    val actionKey = ActionKey(config.idGenerator.next())
    val argsCanonical = action.arguments.canonicalString()
    val argsBytes = argsCanonical.encodeToByteArray().size
    val registeredMaybe = config.tools[action.toolName]
    // Fallback identity, used only before a typed input is available (schema/tool-not-available
    // rejections and a DecodeFailure itself): canonical arguments, per Tool.operationKey's default.
    val preDecodeKey = "${action.toolName}@${registeredMaybe?.spec?.version ?: 0}:$argsCanonical"

    suspend fun reject(code: String, message: String, retry: RetryHint): Step {
      val step =
        persistAction(
          buildActionRecord(
            action,
            registeredMaybe,
            preDecodeKey,
            ActionStatus.Rejected(code, message),
            actionKey,
          ),
          transcriptMessage =
            Message.ToolResult(
              action.id,
              action.toolName,
              ToolOutcome.Failure(code, message, retry),
            ),
        )
      if (step is Step.Stop) return step
      emit(RunEvent.ActionRejected(runId, action.id, action.toolName, code, message, actionKey))
        ?.let {
          return it
        }
      return Step.Continue
    }

    if (argsBytes > config.budgets.maxArgumentBytes) {
      return PrepareOutcome.Halt(
        reject(
          ErrorCodes.ARGUMENTS_TOO_LARGE,
          "arguments of $argsBytes bytes exceed the ${config.budgets.maxArgumentBytes} byte limit",
          RetryHint.NEVER,
        )
      )
    }
    if (action.toolName !in allowed) {
      return PrepareOutcome.Halt(
        reject(ErrorCodes.TOOL_NOT_AVAILABLE, "unknown tool", RetryHint.ADJUST_ARGUMENTS)
      )
    }
    val registered =
      registeredMaybe
        ?: return PrepareOutcome.Halt(
          reject(ErrorCodes.TOOL_NOT_AVAILABLE, "unknown tool", RetryHint.ADJUST_ARGUMENTS)
        )
    val violations = registered.validateSchema(action.arguments)
    if (violations.isNotEmpty()) {
      return PrepareOutcome.Halt(
        reject(
          ErrorCodes.SCHEMA_INVALID,
          "schema violations: ${violations.joinToString()}",
          RetryHint.ADJUST_ARGUMENTS,
        )
      )
    }
    val decodedInput: Any? =
      recoverError({ registered.decode(action.arguments) }) { failure ->
        val step =
          when (failure) {
            is DecodeFailure.Malformed ->
              reject(ErrorCodes.DECODE_FAILED, failure.message, RetryHint.ADJUST_ARGUMENTS)
            is DecodeFailure.Invalid ->
              reject(ErrorCodes.INVALID_ARGUMENTS, failure.message, RetryHint.ADJUST_ARGUMENTS)
          }
        return PrepareOutcome.Halt(step)
      }
    // Final identity, now that a typed input is available: the tool's own operationKey if it
    // supplies one, else the canonical-arguments fallback. Model call ids never participate.
    val idempotencyKey =
      "${action.toolName}@${registered.spec.version}:" +
        (registered.operationKey(decodedInput) ?: argsCanonical)

    tracker.canCallTool()?.let { limit ->
      return PrepareOutcome.Halt(finish(RunResult.Exhausted(runId, limit, tracker.usage)))
    }

    val validateStep =
      persistAction(
        buildActionRecord(action, registered, idempotencyKey, ActionStatus.Validated, actionKey),
        phase = RunPhase.VALIDATING,
      )
    if (validateStep is Step.Stop) return PrepareOutcome.Halt(validateStep)
    val validated =
      ValidatedAction(
        action.id,
        action.toolName,
        registered.spec.version,
        action.arguments,
        decodedInput,
      )
    emit(RunEvent.ActionValidated(runId, validated, actionKey))?.let {
      return PrepareOutcome.Halt(it)
    }

    val decision =
      when (val o = decideWithDeadline(validated)) {
        is Outcome.Stopped -> return PrepareOutcome.Halt(o.step)
        is Outcome.Value -> o.value
      }
    when (decision) {
      is PolicyDecision.Deny -> {
        return PrepareOutcome.Halt(reject(ErrorCodes.DENIED, decision.reason, RetryHint.NEVER))
      }
      is PolicyDecision.RequireConfirmation -> {
        val createdAt = config.epochClock.nowMillis()
        val pending =
          PendingConfirmation(
            actionId = action.id,
            actionKey = actionKey,
            toolName = action.toolName,
            toolVersion = registered.spec.version,
            arguments = action.arguments,
            prompt = decision.prompt,
            createdAtMillis = createdAt,
            expiresAtMillis = decision.ttl?.let { createdAt + it.inWholeMilliseconds },
          )
        val step = persist { s ->
          val run = s.activeRun!!
          s.copy(
            activeRun =
              run.copy(
                actions =
                  replaceOrAppendAction(
                    run.actions,
                    buildActionRecord(
                      action,
                      registered,
                      idempotencyKey,
                      ActionStatus.AwaitingConfirmation,
                      actionKey,
                    ),
                  ),
                phase = RunPhase.AWAITING_CONFIRMATION,
                pendingConfirmation = pending,
                usage = tracker.usage,
              )
          )
        }
        if (step is Step.Stop) return PrepareOutcome.Halt(step)
        emit(RunEvent.ConfirmationRequired(runId, pending))?.let {
          return PrepareOutcome.Halt(it)
        }
        return PrepareOutcome.Halt(
          finish(RunResult.AwaitingConfirmation(runId, pending, tracker.usage))
        )
      }
      PolicyDecision.Allow -> {}
    }

    return dedupeOrExecute(action, registered, decodedInput, idempotencyKey, actionKey)
  }

  /**
   * Dedupe check (WRITE tools) then build a [PendingExecution], or short-circuit via the prior
   * completion. Shared by [prepareAction]'s Allow path and [resumeTurn]'s Approve recheck.
   */
  private suspend fun dedupeOrExecute(
    action: ActionRequest,
    registered: RegisteredTool,
    decodedInput: Any?,
    idempotencyKey: String,
    actionKey: ActionKey,
  ): PrepareOutcome {
    // The unresolved-write barrier (Blocked, below) is enforced for every WRITE regardless of
    // config.deduplicateWrites; the flag gates only reuse of a prior *committed* outcome (Reuse) -
    // disabling memoisation must not also let a replay past an unresolved prior attempt through
    // (R-43/G3).
    if (registered.kind == ToolKind.WRITE) {
      val records = tracked.value.completedActions + tracked.value.activeRun!!.actions
      when (val decision = RunStateTransitions.dedupeDecision(records, idempotencyKey, actionKey)) {
        is DedupeDecision.Reuse -> {
          if (!config.deduplicateWrites) {
            // Fall through to Execute: memoisation is disabled, so a matching committed write
            // runs again rather than being reused.
          } else {
            val step =
              persistAction(
                buildActionRecord(
                  action,
                  registered,
                  idempotencyKey,
                  ActionStatus.Completed(decision.outcome),
                  actionKey,
                  committed = true,
                ),
                transcriptMessage =
                  Message.ToolResult(action.id, action.toolName, decision.outcome),
              )
            if (step is Step.Stop) return PrepareOutcome.Halt(step)
            emit(
                RunEvent.ActionDeduplicated(
                  runId,
                  action.id,
                  decision.originalActionId,
                  actionKey,
                )
              )
              ?.let {
                return PrepareOutcome.Halt(it)
              }
            emit(RunEvent.ActionCompleted(runId, action.id, decision.outcome, actionKey))?.let {
              return PrepareOutcome.Halt(it)
            }
            return PrepareOutcome.Halt(Step.Continue)
          }
        }
        is DedupeDecision.Blocked -> {
          val message =
            "a previous attempt at this operation has an unknown outcome; the host must " +
              "reconcile it"
          val step =
            persistAction(
              buildActionRecord(
                action,
                registered,
                idempotencyKey,
                ActionStatus.Rejected(ErrorCodes.UNRESOLVED_WRITE, message),
                actionKey,
              ),
              phase = RunPhase.GENERATING,
              transcriptMessage =
                Message.ToolResult(
                  action.id,
                  action.toolName,
                  ToolOutcome.Failure(ErrorCodes.UNRESOLVED_WRITE, message, RetryHint.LATER),
                ),
            )
          if (step is Step.Stop) return PrepareOutcome.Halt(step)
          emit(
              RunEvent.ActionRejected(
                runId,
                action.id,
                action.toolName,
                ErrorCodes.UNRESOLVED_WRITE,
                message,
                actionKey,
              )
            )
            ?.let {
              return PrepareOutcome.Halt(it)
            }
          return PrepareOutcome.Halt(Step.Continue)
        }
        DedupeDecision.Execute -> {}
      }
    }

    return PrepareOutcome.Execute(
      PendingExecution(action, registered, decodedInput, idempotencyKey, actionKey)
    )
  }

  // ---- step 8: execution ------------------------------------------------------------------

  private suspend fun executeAction(pending: PendingExecution): Step {
    val (action, registered, decodedInput, idempotencyKey, actionKey) = pending
    // Recheck immediately before dispatch: budgets/cancellation may have changed since this
    // action was validated (e.g. across a resume() boundary). Exhaustion here happens before
    // Started is persisted - no record change, zero invocations.
    tracker.canCallTool()?.let { limit ->
      return finish(RunResult.Exhausted(runId, limit, tracker.usage))
    }
    currentCoroutineContext().ensureActive()
    tracker.recordToolCall()
    val startStep =
      persistAction(
        buildActionRecord(action, registered, idempotencyKey, ActionStatus.Started, actionKey),
        phase = RunPhase.EXECUTING,
      )
    if (startStep is Step.Stop) return startStep
    emit(RunEvent.ActionStarted(runId, action.id, action.toolName, actionKey))?.let {
      return it
    }

    val context = ToolContext(sessionId, runId, action.id, idempotencyKey, tracker.snapshot())
    var toolFailure: ToolFailure? = null
    var deadlineExceeded = false
    val value: JsonElement? =
      try {
        recoverError({
          withTimeoutOrNull(tracker.remainingWall()) { registered.execute(decodedInput, context) }
            ?: run {
              deadlineExceeded = true
              null
            }
        }) { f ->
          toolFailure = f
          null
        }
      } catch (e: CancellationException) {
        cancellationHandledInExecution = true
        if (registered.kind == ToolKind.READ) {
          // Route through the same normaliseInterrupted+archive pair every other exit path
          // uses, so this run also gets a lastRun summary and identical archival semantics. The
          // record itself stays Cancelled (R-41 keeps that distinction from a rejected action),
          // but the transcript still gets the same paired "interrupted" ToolResult every other
          // interrupted exit path appends, via RunStateTransitions.interruptedToolResult, so
          // reopening never leaves an assistant tool call without a matching result.
          persistBestEffort { s ->
            val run = s.activeRun ?: return@persistBestEffort s
            val cancelledRun =
              run.copy(
                actions =
                  replaceOrAppendAction(
                    run.actions,
                    buildActionRecord(
                      action,
                      registered,
                      idempotencyKey,
                      ActionStatus.Cancelled,
                      actionKey,
                    ),
                  )
              )
            val normalised =
              RunStateTransitions.normaliseInterrupted(
                s.copy(
                  activeRun = cancelledRun,
                  transcript =
                    s.transcript +
                      RunStateTransitions.interruptedToolResult(
                        action.id,
                        action.toolName,
                        "run cancelled",
                      ),
                ),
                "run cancelled",
              )
            RunStateTransitions.archive(
              normalised,
              RunSummary(
                runId = runId,
                outcome = RunOutcome.CANCELLED,
                message = "run cancelled",
                usage = tracker.usage,
                finishedAtMillis = config.epochClock.nowMillis(),
              ),
            )
          }
        } else {
          persistBestEffort { s ->
            val run = s.activeRun ?: return@persistBestEffort s
            s.copy(
              activeRun =
                run.copy(
                  phase = RunPhase.RECOVERY_REQUIRED,
                  actions =
                    replaceOrAppendAction(
                      run.actions,
                      buildActionRecord(
                        action,
                        registered,
                        idempotencyKey,
                        ActionStatus.Uncertain("cancelled during execution"),
                        actionKey,
                      ),
                    ),
                  recoveryActionKey = actionKey,
                  usage = tracker.usage,
                )
            )
          }
        }
        throw e
      }

    // The wall deadline elapsed while the tool call was in flight (not an external
    // cancellation - withTimeoutOrNull rethrows that instead of returning null): a READ tool's
    // outcome is unaffected by the runtime giving up on it, so it is interrupted exactly like any
    // other exit path; a WRITE tool's side effect may or may not have committed, so the barrier
    // takes priority over the exhaustion (R-32/R-35).
    if (deadlineExceeded) {
      return if (registered.kind == ToolKind.READ) {
        finish(RunResult.Exhausted(runId, BudgetLimit.WALL_DEADLINE, tracker.usage))
      } else {
        val record =
          buildActionRecord(
            action,
            registered,
            idempotencyKey,
            ActionStatus.Uncertain("deadline exceeded during execution"),
            actionKey,
          )
        // Remaining wall is already zero here (the deadline just fired): persistAction's ordinary
        // remainingWall()-bounded CAS would never even start (see persistRaw), silently losing
        // this branch's specific message to persistFinalOrFail's later generic re-normalisation.
        // persistCheckpoint uses cleanupDeadline instead, so this checkpoint is actually written.
        val step = persistCheckpoint { s ->
          val run = s.activeRun!!
          s.copy(
            activeRun =
              run.copy(
                actions = replaceOrAppendAction(run.actions, record),
                phase = RunPhase.RECOVERY_REQUIRED,
                recoveryActionKey = actionKey,
                usage = tracker.usage,
              )
          )
        }
        if (step is Step.Stop) step
        else finish(RunResult.RecoveryRequired(runId, record, tracker.usage))
      }
    }

    // The tool call itself has already returned (successfully or with a ToolFailure) by this
    // point: a cancellation arriving during the persist/emit below is NOT a cancellation of
    // the tool call and must not be reinterpreted as one (that would risk mislabeling an
    // already-completed WRITE as Uncertain/RECOVERY_REQUIRED - a duplicate-write hazard on a
    // later recover()). executeAction() is invoked outside runTurn's/resumeTurn's own try
    // blocks, so such a cancellation instead propagates up to send's/resume's/recover's own
    // CancellationException handler (see below), which calls stopOnCancellation().
    return when (val failure = toolFailure) {
      is ToolFailure.Uncertain -> {
        val record =
          buildActionRecord(
            action,
            registered,
            idempotencyKey,
            ActionStatus.Uncertain(failure.message),
            actionKey,
          )
        val step =
          persistAction(record, phase = RunPhase.RECOVERY_REQUIRED, recoveryActionKey = actionKey)
        if (step is Step.Stop) step
        else finish(RunResult.RecoveryRequired(runId, record, tracker.usage))
      }
      is ToolFailure.Failure -> {
        // The tool itself raised a failure (never reached the runtime's own success path): not
        // committed, so a later identical WRITE can retry rather than being memoised forever.
        val outcome = ToolOutcome.Failure(failure.code, failure.message, failure.retry)
        val step =
          persistAction(
            buildActionRecord(
              action,
              registered,
              idempotencyKey,
              ActionStatus.Completed(outcome),
              actionKey,
              committed = false,
            ),
            transcriptMessage = Message.ToolResult(action.id, action.toolName, outcome),
          )
        if (step is Step.Stop) step
        else emit(RunEvent.ActionCompleted(runId, action.id, outcome, actionKey)) ?: Step.Continue
      }
      null -> {
        val result = value!!
        val outputBytes = result.canonicalString().encodeToByteArray().size
        val outcome: ToolOutcome =
          if (outputBytes > config.budgets.maxToolResultBytes) {
            ToolOutcome.Failure(
              ErrorCodes.RESULT_TOO_LARGE,
              "tool result of $outputBytes bytes exceeds the ${config.budgets.maxToolResultBytes} byte limit",
              RetryHint.NEVER,
            )
          } else {
            ToolOutcome.Success(result)
          }
        // The tool returned normally (whether or not the runtime then rejected the result for
        // size): the side effect committed, so a matching later WRITE must reuse this outcome
        // rather than run again (R-29).
        val step =
          persistAction(
            buildActionRecord(
              action,
              registered,
              idempotencyKey,
              ActionStatus.Completed(outcome),
              actionKey,
              committed = true,
            ),
            transcriptMessage = Message.ToolResult(action.id, action.toolName, outcome),
          )
        if (step is Step.Stop) step
        else emit(RunEvent.ActionCompleted(runId, action.id, outcome, actionKey)) ?: Step.Continue
      }
    }
  }

  // ---- persistence & finishing --------------------------------------------------------

  /**
   * Deadline-wrapped [EventSink.emit]: a sink is host code and may suspend. Returns a [Step.Stop]
   * if the wall deadline elapsed during the emit (mapped to [RunResult.Exhausted] like every other
   * generation/policy/sink boundary), or `null` to proceed (including when there is no sink).
   */
  private suspend fun emit(event: RunEvent): Step.Stop? {
    val sink = events ?: return null
    val completed = withTimeoutOrNull(tracker.remainingWall()) { sink.emit(event) }
    return if (completed == null) {
      finish(RunResult.Exhausted(runId, BudgetLimit.WALL_DEADLINE, tracker.usage))
    } else {
      null
    }
  }

  private fun replaceOrAppendAction(
    actions: List<ActionRecord>,
    record: ActionRecord,
  ): List<ActionRecord> {
    // Matched by the runtime-owned durable key, never the (reusable-across-runs) provider
    // actionId (R-42).
    val index = actions.indexOfFirst { it.key == record.key }
    return if (index >= 0) actions.toMutableList().also { it[index] = record } else actions + record
  }

  private fun publish() {
    snapshotsFlow.value = SessionSnapshot(sessionId, tracked.revision, tracked.value)
  }

  /**
   * Maps a raised [StoreFailure] to its [RunResult.Failed] per the Global Constraints' engine
   * mapping.
   */
  private fun storeFailureResult(
    runId: RunId,
    failure: StoreFailure,
    usage: BudgetUsage,
  ): RunResult.Failed =
    when (failure) {
      is StoreFailure.Conflict ->
        RunResult.Failed(
          runId,
          RunFailure(FailureCodes.STORE_CONFLICT, "concurrent modification"),
          usage,
        )
      is StoreFailure.Io ->
        RunResult.Failed(
          runId,
          RunFailure(FailureCodes.STORE_ERROR, failure.message, failure.cause),
          usage,
        )
      is StoreFailure.IncompatibleFormat ->
        RunResult.Failed(
          runId,
          RunFailure(
            FailureCodes.STORE_INCOMPATIBLE_FORMAT,
            "session format ${failure.found}, expected ${failure.expected}",
          ),
          usage,
        )
    }

  /**
   * Loads (and reopen-normalises) the tracked state for an entry point (`tracked` is set and
   * published on success). Returns the [storeFailureResult]-mapped [RunResult.Failed] if the store
   * itself fails - a crash/fault here surfaces as a result, never an uncaught exception - or `null`
   * on success. No run exists yet at this point, so this never goes through [finish] (there is
   * nothing to fold, and no [RunEvent.RunFinished] to emit for a session that never started a run).
   */
  private suspend fun loadTracked(): RunResult.Failed? {
    // No BudgetTracker exists yet at this entry point (it is built from whatever this load
    // returns), so the full configured deadline - not a tracked remainder - bounds a store that
    // never returns here.
    val loaded =
      recoverError({
        withTimeoutOrNull(config.budgets.wallDeadline) {
          loadNormalisedSessionState(
            config.store,
            sessionId,
            config.adapter.identity.id,
            config.epochClock,
            config.maxTranscriptMessages,
          )
        }
          ?: return RunResult.Failed(
            RunId("none"),
            RunFailure(FailureCodes.STORE_ERROR, "store did not respond before the wall deadline"),
            BudgetUsage(),
          )
      }) { failure: StoreFailure ->
        return storeFailureResult(RunId("none"), failure, BudgetUsage())
      }
    tracked = loaded
    publish()
    return null
  }

  /**
   * The one commit point for transcript retention: every state this engine writes passes through
   * [RunStateTransitions.retainTranscript] at the configured cap here, so `newState` - the value
   * CAS'd, made `tracked`, and published - is always the retained one, and the cap lives in exactly
   * one place.
   */
  private fun retained(state: SessionState): SessionState =
    RunStateTransitions.retainTranscript(state, config.maxTranscriptMessages)

  /**
   * `null` means [persistRaw]'s CAS did not return before the wall deadline elapsed - `tracked` is
   * left untouched in that case, so a caller mapping this to a result via [finish] sees the same
   * pre-persist state [persistFinalOrFail] already knows how to fold safely. When no wall time
   * remains at all, `withTimeoutOrNull(Duration.ZERO)` never even starts the CAS - the store is not
   * called and `null` is returned immediately, exactly like every other zero-remaining-wall
   * boundary in this file.
   */
  context(_: Raise<StoreFailure>)
  private suspend fun persistRaw(transform: (SessionState) -> SessionState): SessionState? {
    val newState = retained(transform(tracked.value))
    // Bounded like every other suspending host boundary (generation, policy, sink, tool): a store
    // that never returns from this CAS must not hold the run (and the session lock) forever.
    val revision =
      withTimeoutOrNull(tracker.remainingWall()) {
        config.store.compareAndSet(sessionId, tracked.revision, newState)
      } ?: return null
    tracked = Versioned(revision, newState)
    publish()
    return newState
  }

  /**
   * Persists a transform of the whole session state via CAS against the tracked revision. A store
   * failure here goes through [finish] (not a bare [Step.Stop]) so `RunFinished` is emitted and the
   * STORE_* skip-persist branch in [finish] applies, exactly as before this run was rewritten onto
   * [Step]. A `null` from [persistRaw] (the CAS itself never returned before the wall deadline)
   * also goes through [finish] as a plain [RunResult.Exhausted] - `persistFinalOrFail` inspects the
   * still-untouched `tracked` state and already knows to prefer [RunResult.RecoveryRequired]
   * instead when an unresolved WRITE is found there, exactly as it does for every other exhaustion.
   */
  private suspend fun persist(transform: (SessionState) -> SessionState): Step {
    val persisted =
      recoverError({ persistRaw(transform) }) { failure ->
        return finish(storeFailureResult(runId, failure, tracker.usage))
      }
    if (persisted == null) {
      return finish(RunResult.Exhausted(runId, BudgetLimit.WALL_DEADLINE, tracker.usage))
    }
    return Step.Continue
  }

  /**
   * Like [persistRaw], but bounded by [es.wiyarmir.pizco.budget.Budgets.cleanupDeadline] instead of
   * the tracker's remaining wall. Used only for the WRITE-deadline recovery checkpoint in
   * [executeAction]: by the time that branch runs, remaining wall is (by definition) already zero,
   * so the ordinary [persistRaw]/[persist] would never even start this CAS (`withTimeoutOrNull`
   * with a zero duration returns immediately without calling the store), and the specific
   * `Uncertain("deadline exceeded during execution")` record would never survive to the durable
   * checkpoint - only [persistFinalOrFail]'s own later, generic re-normalisation would (R-44/G4).
   */
  context(_: Raise<StoreFailure>)
  private suspend fun persistCheckpointRaw(
    transform: (SessionState) -> SessionState
  ): SessionState? {
    val newState = retained(transform(tracked.value))
    val revision =
      withTimeoutOrNull(config.budgets.cleanupDeadline) {
        config.store.compareAndSet(sessionId, tracked.revision, newState)
      } ?: return null
    tracked = Versioned(revision, newState)
    publish()
    return newState
  }

  /**
   * [persistCheckpointRaw] wrapped like [persist]: a store failure goes through [finish] as
   * [RunResult.Failed]. A `null` (the CAS did not return before [cleanupDeadline][
   * es.wiyarmir.pizco.budget.Budgets.cleanupDeadline]) is best-effort here, like
   * [persistBestEffort] - the caller still returns its already-computed
   * [RunResult.RecoveryRequired] to the immediate caller even if the checkpoint did not durably
   * persist within the bound.
   */
  private suspend fun persistCheckpoint(transform: (SessionState) -> SessionState): Step {
    recoverError({ persistCheckpointRaw(transform) }) { failure ->
      return finish(storeFailureResult(runId, failure, tracker.usage))
    }
    return Step.Continue
  }

  /** Convenience: persist a transform of just the active run's fields, keeping usage in sync. */
  private suspend fun persistRun(transform: (RunState) -> RunState): Step = persist { s ->
    s.copy(activeRun = transform(s.activeRun!!).copy(usage = tracker.usage))
  }

  /**
   * Convenience: upsert an [ActionRecord] into the active run, optionally moving its phase and/or
   * appending a transcript message.
   */
  private suspend fun persistAction(
    record: ActionRecord,
    phase: RunPhase? = null,
    transcriptMessage: Message? = null,
    recoveryActionKey: ActionKey? = null,
  ): Step = persist { s ->
    val run = s.activeRun!!
    s.copy(
      activeRun =
        run.copy(
          actions = replaceOrAppendAction(run.actions, record),
          phase = phase ?: run.phase,
          usage = tracker.usage,
          recoveryActionKey = recoveryActionKey ?: run.recoveryActionKey,
        ),
      transcript =
        if (transcriptMessage != null) s.transcript + transcriptMessage else s.transcript,
    )
  }

  /**
   * Best-effort persist; never raises and never throws (a throwing store is ignored), and is itself
   * bounded by [Budgets.cleanupDeadline] under `withContext(NonCancellable)` so a store that
   * suspends forever on this call cannot block a caller's `cancelAndJoin()` indefinitely. Three
   * callers: [executeAction]'s `CancellationException` handler, [stopOnCancellation], and
   * [hostFailure].
   */
  private suspend fun persistBestEffort(transform: (SessionState) -> SessionState) {
    withContext(NonCancellable) {
      withTimeoutOrNull(config.budgets.cleanupDeadline) {
        // Best effort: a throwing transform (e.g. a throwing epochClock), a StoreFailure, a
        // throwing store, or the cleanup deadline itself simply drops the update (result stays
        // null) rather than raising or throwing - a throwing transform must not escape this
        // guard and replace an in-flight CancellationException already being handled by the
        // caller (executeAction's cancellation handler, stopOnCancellation, hostFailure).
        val result: Pair<Long, SessionState>? =
          catch<Pair<Long, SessionState>?>({
            val newState = retained(transform(tracked.value))
            val revision: Long? =
              recoverError({ config.store.compareAndSet(sessionId, tracked.revision, newState) }) {
                null
              }
            revision?.let { it to newState }
          }) {
            null
          }
        if (result != null) {
          val (revision, newState) = result
          tracked = Versioned(revision, newState)
          publish()
        }
      }
    }
  }

  /** Maps a terminal [RunResult] to the [RunSummary] [RunStateTransitions.archive] records. */
  private fun runSummary(result: RunResult): RunSummary {
    val outcome =
      when (result) {
        is RunResult.Completed -> RunOutcome.COMPLETED
        is RunResult.AwaitingInput -> RunOutcome.AWAITING_INPUT
        is RunResult.Exhausted -> RunOutcome.EXHAUSTED
        is RunResult.Failed ->
          if (result.failure.code == FailureCodes.RECOVERY_ABORTED) RunOutcome.ABORTED
          else RunOutcome.FAILED
        is RunResult.AwaitingConfirmation,
        is RunResult.RecoveryRequired,
        is RunResult.Busy -> RunOutcome.FAILED // unreachable: only terminal results are archived
      }
    return RunSummary(
      runId = result.runId,
      outcome = outcome,
      failureCode = (result as? RunResult.Failed)?.failure?.code,
      message =
        when (result) {
          is RunResult.Completed -> result.text
          is RunResult.AwaitingInput -> result.question
          is RunResult.Failed -> result.failure.message
          else -> null
        },
      usage = tracker.usage,
      finishedAtMillis = config.epochClock.nowMillis(),
    )
  }

  /**
   * Persists the final state transition (if any) for [result] via [RunStateTransitions], emits
   * RunFinished, then returns [Step.Stop].
   */
  private suspend fun finish(result: RunResult): Step.Stop {
    val finalResult =
      when (result) {
        is RunResult.Completed,
        is RunResult.AwaitingInput,
        is RunResult.Exhausted -> persistFinalOrFail(result)
        is RunResult.Failed ->
          if (
            result.failure.code == FailureCodes.STORE_CONFLICT ||
              result.failure.code == FailureCodes.STORE_ERROR ||
              result.failure.code == FailureCodes.STORE_INCOMPATIBLE_FORMAT
          ) {
            result
          } else {
            persistFinalOrFail(result)
          }
        is RunResult.AwaitingConfirmation,
        is RunResult.RecoveryRequired,
        is RunResult.Busy -> result
      }
    // Bounded like persistBestEffort's cleanup persist: a sink that suspends forever on
    // RunFinished must not hold the session lock forever (this is the terminal emit - nothing
    // downstream can time it out for us).
    withContext(NonCancellable) {
      withTimeoutOrNull(config.budgets.cleanupDeadline) {
        events?.emit(RunEvent.RunFinished(runId, finalResult))
      }
    }
    return Step.Stop(finalResult)
  }

  /**
   * Normalises the active run (if any), then either archives it (recording [result]'s [runSummary])
   * or - if normalisation left an unresolved WRITE - keeps it as [RunPhase.RECOVERY_REQUIRED] and
   * returns [RunResult.RecoveryRequired] instead of [result].
   */
  private suspend fun persistFinalOrFail(result: RunResult): RunResult {
    val current = tracked.value
    val originalRun = current.activeRun ?: return result
    // A run that was already paused (e.g. RECOVERY_REQUIRED being deliberately finished by
    // recover(Abort)) is left untouched by normaliseInterrupted - it must still be archived here,
    // not mistaken for a freshly-discovered unresolved WRITE.
    val alreadyPaused =
      originalRun.phase == RunPhase.AWAITING_CONFIRMATION ||
        originalRun.phase == RunPhase.RECOVERY_REQUIRED
    val normalised =
      RunStateTransitions.normaliseInterrupted(
        current,
        "run finished before action was resolved",
        tracker.usage,
      )
    val normalisedRun = normalised.activeRun
    val (foldedState, finalResult) =
      if (
        !alreadyPaused && normalisedRun != null && normalisedRun.phase == RunPhase.RECOVERY_REQUIRED
      ) {
        val action = normalisedRun.actions.first { it.key == normalisedRun.recoveryActionKey }
        normalised to RunResult.RecoveryRequired(runId, action, tracker.usage)
      } else {
        // An AWAITING_CONFIRMATION pause reaching a terminal archival (e.g. Approve's resume-time
        // recheck hitting Exhausted before the action ever dispatched) is otherwise archived as-is
        // by normaliseInterrupted's own early return for paused phases - leaving the record
        // AwaitingConfirmation with no paired ToolResult, an R-41 violation archive()'s own
        // precondition does not guard against (only Started is guarded).
        // archivePausedConfirmation converts it to Rejected(INTERRUPTED) with a paired transcript
        // result first; a RECOVERY_REQUIRED
        // pause (e.g. recover(Abort)) is untouched by it and keeps its existing Uncertain-as-is
        // archival.
        val toArchive =
          RunStateTransitions.archivePausedConfirmation(
            normalised,
            "run finished before action was resolved",
          )
        RunStateTransitions.archive(toArchive, runSummary(result)) to result
      }
    val newState = retained(foldedState)
    // Bounded by cleanupDeadline, not remainingWall (which is typically already zero by the time
    // a terminal result is being persisted): a store that never returns from this CAS must not
    // hold the run forever either. On timeout, `tracked` is left untouched (best-effort, like
    // persistBestEffort) and the already-computed `finalResult` is still returned to the caller.
    // withTimeoutOrNull's block cannot carry a non-local `return` (unlike a plain inline lambda),
    // so a raised StoreFailure is stashed here and mapped to a result afterwards instead.
    var storeFailure: StoreFailure? = null
    val revision: Long? =
      withTimeoutOrNull(config.budgets.cleanupDeadline) {
        recoverError({ config.store.compareAndSet(sessionId, tracked.revision, newState) }) {
          failure ->
          storeFailure = failure
          null
        }
      }
    storeFailure?.let { failure ->
      return storeFailureResult(runId, failure, tracker.usage)
    }
    if (revision == null) return finalResult
    tracked = Versioned(revision, newState)
    publish()
    return finalResult
  }

  /**
   * Handles a [Throwable] (never [CancellationException], which is rethrown by the caller before
   * reaching here; a store failure never reaches here either - it surfaces as a [RunResult.Failed]
   * via [storeFailureResult]) thrown by a host-supplied callback (`ExecutionPolicy`,
   * `ContextSelector`, `EventSink`, ...) that escaped the run loop.
   *
   * If the run had already reached a paused, durable phase - [RunPhase.AWAITING_CONFIRMATION] or
   * [RunPhase.RECOVERY_REQUIRED] - the exception can only have come from [finish]'s own
   * `RunFinished` emission for that already-persisted pause (e.g. a sink that throws on
   * `RunFinished`). The pause must not be destroyed: the store is left untouched and
   * `resume()`/`recover()` remain usable. Likewise, if `activeRun` is already `null` (a terminal
   * result was already persisted by [finish]), no persist is needed. Only when the run is still
   * genuinely active does this normalise and fold it best-effort into session history (or, if
   * normalisation finds an unresolved WRITE, keep it as a recovery checkpoint instead), under
   * `withContext(NonCancellable)` like [stopOnCancellation]. Either way, this emits
   * [RunEvent.RunFinished] (guarding the sink call itself so a throwing sink cannot recurse) and
   * returns a terminal [RunResult.Failed].
   */
  private suspend fun hostFailure(e: Throwable): RunResult {
    val run = tracked.value.activeRun
    val result =
      RunResult.Failed(
        runId,
        RunFailure(
          FailureCodes.HOST_ERROR,
          "host callback threw: ${e::class.simpleName}: ${e.message}",
          e,
        ),
        tracker.usage,
      )
    if (
      run != null &&
        run.phase != RunPhase.AWAITING_CONFIRMATION &&
        run.phase != RunPhase.RECOVERY_REQUIRED
    ) {
      persistBestEffort { s ->
        if (s.activeRun == null) return@persistBestEffort s
        val normalised =
          RunStateTransitions.normaliseInterrupted(
            s,
            "host callback failed before run finished",
            tracker.usage,
          )
        val normalisedRun = normalised.activeRun
        if (normalisedRun != null && normalisedRun.phase == RunPhase.RECOVERY_REQUIRED) {
          normalised
        } else {
          RunStateTransitions.archive(normalised, runSummary(result))
        }
      }
    }
    // Guard: a throwing or forever-suspending sink must not recurse, propagate out of failure
    // handling, or hold the session lock forever.
    withContext(NonCancellable) {
      withTimeoutOrNull(config.budgets.cleanupDeadline) {
        catch({ events?.emit(RunEvent.RunFinished(runId, result)) }) { _ -> }
      }
    }
    return result
  }

  /**
   * Cancellation during generation or validation (any boundary other than step 8's own handling).
   *
   * If the run had already reached a paused, durable phase - [RunPhase.AWAITING_CONFIRMATION] or
   * [RunPhase.RECOVERY_REQUIRED] - by the time this cancellation is handled (e.g. an [EventSink]
   * that cancels the caller's job upon observing that pause's [RunEvent.RunFinished]), the pause
   * must not be destroyed: the store is left untouched and `resume()`/`recover()` remain usable.
   * Likewise, if `activeRun` is already `null` (a terminal result was already persisted), no
   * persist is needed. Only when the run is still genuinely active does this normalise and fold it
   * best-effort into session history (or, if normalisation finds an unresolved WRITE, keep it as a
   * recovery checkpoint instead), under `withContext(NonCancellable)` like [hostFailure].
   */
  private suspend fun stopOnCancellation() {
    val run = tracked.value.activeRun
    if (
      run == null ||
        run.phase == RunPhase.AWAITING_CONFIRMATION ||
        run.phase == RunPhase.RECOVERY_REQUIRED
    ) {
      return
    }
    persistBestEffort { s ->
      if (s.activeRun == null) return@persistBestEffort s
      val normalised = RunStateTransitions.normaliseInterrupted(s, "run cancelled", tracker.usage)
      val normalisedRun = normalised.activeRun
      if (normalisedRun != null && normalisedRun.phase == RunPhase.RECOVERY_REQUIRED) {
        normalised
      } else {
        RunStateTransitions.archive(
          normalised,
          RunSummary(
            runId = runId,
            outcome = RunOutcome.CANCELLED,
            message = "run cancelled",
            usage = tracker.usage,
            finishedAtMillis = config.epochClock.nowMillis(),
          ),
        )
      }
    }
  }
}
