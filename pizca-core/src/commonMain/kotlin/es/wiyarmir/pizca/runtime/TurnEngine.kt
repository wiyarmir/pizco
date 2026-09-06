package es.wiyarmir.pizca.runtime

import es.wiyarmir.pizca.ActionId
import es.wiyarmir.pizca.ActionRequest
import es.wiyarmir.pizca.ErrorCodes
import es.wiyarmir.pizca.Message
import es.wiyarmir.pizca.RetryHint
import es.wiyarmir.pizca.RunId
import es.wiyarmir.pizca.SessionId
import es.wiyarmir.pizca.ToolOutcome
import es.wiyarmir.pizca.budget.BudgetTracker
import es.wiyarmir.pizca.budget.BudgetUsage
import es.wiyarmir.pizca.model.FinishReason
import es.wiyarmir.pizca.model.GenerationLimits
import es.wiyarmir.pizca.model.ModelEvent
import es.wiyarmir.pizca.model.ModelFailure
import es.wiyarmir.pizca.model.ModelRequest
import es.wiyarmir.pizca.model.ModelResponse
import es.wiyarmir.pizca.policy.PolicyContext
import es.wiyarmir.pizca.policy.PolicyDecision
import es.wiyarmir.pizca.policy.ValidatedAction
import es.wiyarmir.pizca.session.ActionRecord
import es.wiyarmir.pizca.session.ActionStatus
import es.wiyarmir.pizca.session.PendingConfirmation
import es.wiyarmir.pizca.session.RunPhase
import es.wiyarmir.pizca.session.RunState
import es.wiyarmir.pizca.session.SessionState
import es.wiyarmir.pizca.session.SessionStore
import es.wiyarmir.pizca.session.StoreFailure
import es.wiyarmir.pizca.session.Versioned
import arrow.core.raise.DelicateRaiseApi
import arrow.core.raise.Raise
import arrow.core.raise.RaiseCancellationException
import arrow.core.raise.catch
import arrow.core.raise.context.raise
import arrow.core.raise.context.withError
import arrow.core.raise.either
import arrow.core.raise.recover as recoverError
import es.wiyarmir.pizca.tool.DecodeFailure
import es.wiyarmir.pizca.tool.RegisteredTool
import es.wiyarmir.pizca.tool.ToolContext
import es.wiyarmir.pizca.tool.ToolFailure
import es.wiyarmir.pizca.tool.ToolKind
import es.wiyarmir.pizca.tool.canonicalString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement

/** Loads a session's state, creating it if absent. Shared by [Session.open] and [TurnEngine]. */
context(_: Raise<StoreFailure>)
internal suspend fun loadOrCreateSessionState(store: SessionStore, sessionId: SessionId, modelId: String): Versioned<SessionState> {
    store.load(sessionId)?.let { return it }
    val initial = SessionState(sessionId = sessionId, modelId = modelId)
    return either { store.compareAndSet(sessionId, null, initial) }.fold(
        ifLeft = { failure ->
            when (failure) {
                is StoreFailure.Conflict -> failure.current ?: store.load(sessionId) ?: Versioned(1L, initial)
                else -> raise(failure)
            }
        },
        ifRight = { revision -> Versioned(revision, initial) },
    )
}

/**
 * Runs a single [Session.send]/[Session.resume]/[Session.recover] invocation to completion.
 * Constructed fresh per run; owns the [BudgetTracker] for that run and is the sole writer to the
 * tracked [SessionStore] revision while it is active.
 */
@OptIn(DelicateRaiseApi::class)
internal class TurnEngine(
    private val sessionId: SessionId,
    private val config: SessionConfig,
    private val snapshotsFlow: MutableStateFlow<SessionSnapshot?>,
    private val onRunIdAssigned: (RunId) -> Unit = {},
) {
    private lateinit var tracked: Versioned<SessionState>
    private lateinit var tracker: BudgetTracker
    private var _runId: RunId? = null
    private val runId: RunId get() = _runId!!
    private var events: EventSink? = null
    private var turnCounter: Int = 0

    /** Set before rethrowing a cancellation already handled by [runTurn] or [executeAction]: that
     * handler already persisted the run's terminal/paused state itself, so the generic
     * [stopOnCancellation] in [send] must not also run - it would clobber a WRITE tool's
     * RECOVERY_REQUIRED, or double-persist an already-STOPPED run. */
    private var cancellationHandledInExecution = false

    // ---- entry points -------------------------------------------------------------------

    suspend fun send(text: String, events: EventSink?): RunResult {
        this.events = events

        // Deliberately outside the Arrow `catch` below: a throwing host `IdGenerator` (or a store
        // fault surfaced by loadTracked()) must propagate as-is here, exactly as at base, rather
        // than reach hostFailure() before `_runId`/`tracker` are initialised - which would raise a
        // misleading lateinit/NPE instead of the original exception.
        recoverError({
            loadTracked()

            val existingRun = tracked.value.activeRun
            if (existingRun != null &&
                (existingRun.phase == RunPhase.AWAITING_CONFIRMATION || existingRun.phase == RunPhase.RECOVERY_REQUIRED)
            ) {
                raise(
                    RunResult.Failed(
                        existingRun.runId,
                        RunFailure(FailureCodes.INVALID_RESUME, "use resume()/recover()"),
                        existingRun.usage,
                    ),
                )
            }
        }) { terminal: RunResult -> return terminal }

        _runId = RunId(config.idGenerator.next())
        onRunIdAssigned(runId)
        turnCounter = 0
        tracker = BudgetTracker(config.budgets, BudgetUsage(), config.timeSource)
        val newRun = RunState(runId = runId, phase = RunPhase.GENERATING, budgets = config.budgets, usage = tracker.usage, turn = 0)

        return try {
            catch({
                recoverError({
                    loop {
                        // Fold a dangling run left behind by a prior crash/store failure (never a paused
                        // run - those were rejected above) so its actions and usage are not silently lost.
                        persist { s ->
                            val stale = s.activeRun
                            s.copy(
                                transcript = s.transcript + Message.User(text),
                                activeRun = newRun,
                                completedActions = if (stale != null) s.completedActions + stale.actions else s.completedActions,
                                cumulativeUsage = if (stale != null) sumUsage(s.cumulativeUsage, stale.usage) else s.cumulativeUsage,
                            )
                        }
                        events?.emit(RunEvent.RunStarted(runId))
                    }
                }) { terminal: RunResult -> terminal }
            }) { e -> hostFailure(e) }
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
        val (pending, actionRecord) =
            recoverError({
                loadTracked()

                val run = tracked.value.activeRun
                run?.let { onRunIdAssigned(it.runId) }
                val pending = run?.pendingConfirmation
                if (run == null || run.phase != RunPhase.AWAITING_CONFIRMATION || pending == null) {
                    raise(
                        RunResult.Failed(
                            run?.runId ?: RunId("none"),
                            RunFailure(FailureCodes.INVALID_RESUME, "no confirmation is pending"),
                            run?.usage ?: BudgetUsage(),
                        ),
                    )
                }
                val actionRecord = run.actions.firstOrNull { it.actionId == pending.actionId }
                if (actionRecord == null ||
                    actionRecord.toolName != pending.toolName ||
                    actionRecord.toolVersion != pending.toolVersion ||
                    actionRecord.arguments != pending.arguments
                ) {
                    raise(
                        RunResult.Failed(
                            run.runId,
                            RunFailure(FailureCodes.INVALID_RESUME, "pending confirmation does not match recorded action"),
                            run.usage,
                        ),
                    )
                }

                _runId = run.runId
                turnCounter = run.turn
                tracker = BudgetTracker(config.budgets, run.usage, config.timeSource)

                pending to actionRecord
            }) { terminal: RunResult -> return terminal }

        return try {
            catch({
                recoverError({
                    loop { resumeTurn(decision, pending, actionRecord) }
                }) { terminal: RunResult -> terminal }
            }) { e -> hostFailure(e) }
        } catch (e: CancellationException) {
            if (!cancellationHandledInExecution) {
                stopOnCancellation()
            }
            throw e
        }
    }

    suspend fun recover(resolution: RecoveryResolution, events: EventSink?): RunResult {
        this.events = events

        // See send(): deliberately outside the Arrow `catch` below.
        val actionRecord =
            recoverError({
                loadTracked()

                val run = tracked.value.activeRun
                run?.let { onRunIdAssigned(it.runId) }
                val recoveryActionId = run?.recoveryActionId
                val actionRecord = recoveryActionId?.let { id -> run.actions.firstOrNull { it.actionId == id } }
                if (run == null || run.phase != RunPhase.RECOVERY_REQUIRED || recoveryActionId == null || actionRecord == null) {
                    raise(
                        RunResult.Failed(
                            run?.runId ?: RunId("none"),
                            RunFailure(FailureCodes.INVALID_RESUME, "no recovery is pending"),
                            run?.usage ?: BudgetUsage(),
                        ),
                    )
                }

                _runId = run.runId
                turnCounter = run.turn
                tracker = BudgetTracker(config.budgets, run.usage, config.timeSource)

                actionRecord
            }) { terminal: RunResult -> return terminal }

        return try {
            catch({
                recoverError({
                    loop { recoverTurn(resolution, actionRecord) }
                }) { terminal: RunResult -> terminal }
            }) { e -> hostFailure(e) }
        } catch (e: CancellationException) {
            if (!cancellationHandledInExecution) {
                stopOnCancellation()
            }
            throw e
        }
    }

    // ---- the turn loop (steps 2-9) -------------------------------------------------------

    context(_: Raise<RunResult>)
    private suspend fun loop(firstTurn: suspend () -> Unit): Nothing {
        firstTurn()
        while (true) {
            runTurn()
        }
    }

    // ---- resume: recheck + dedupe/execute + continue the loop ---------------------------

    context(_: Raise<RunResult>)
    private suspend fun resumeTurn(decision: ConfirmationDecision, pending: PendingConfirmation, actionRecord: ActionRecord) {
        var pendingExecution: PendingExecution? = null
        try {
            val now = config.epochClock.nowMillis()
            if (pending.expiresAtMillis != null && now > pending.expiresAtMillis) {
                rejectResumeAction(actionRecord, FailureCodes.CONFIRMATION_EXPIRED, "confirmation expired", ErrorCodes.DENIED, RetryHint.LATER)
                return
            }
            when (decision) {
                is ConfirmationDecision.Reject -> {
                    rejectResumeAction(actionRecord, ErrorCodes.DENIED_BY_USER, decision.reason, ErrorCodes.DENIED_BY_USER, RetryHint.NEVER)
                    return
                }
                ConfirmationDecision.Approve -> {
                    val registered =
                        config.tools[pending.toolName]
                            ?: finish(RunResult.Failed(runId, RunFailure(FailureCodes.INVALID_RESUME, "tool changed"), tracker.usage))
                    if (registered.spec.version != pending.toolVersion) {
                        finish(RunResult.Failed(runId, RunFailure(FailureCodes.INVALID_RESUME, "tool changed"), tracker.usage))
                    }
                    val violations = registered.validateSchema(pending.arguments)
                    if (violations.isNotEmpty()) {
                        finish(
                            RunResult.Failed(
                                runId,
                                RunFailure(FailureCodes.INVALID_RESUME, "schema violations: ${violations.joinToString()}"),
                                tracker.usage,
                            ),
                        )
                    }
                    val decodedInput: Any? =
                        recoverError({ registered.decode(pending.arguments) }) { failure ->
                            val message = when (failure) {
                                is DecodeFailure.Malformed -> failure.message
                                is DecodeFailure.Invalid -> failure.message
                            }
                            finish(RunResult.Failed(runId, RunFailure(FailureCodes.INVALID_RESUME, message), tracker.usage))
                        }

                    val action = ActionRequest(pending.actionId, pending.toolName, pending.arguments)
                    val validated = ValidatedAction(action.id, action.toolName, registered.spec.version, action.arguments, decodedInput)
                    events?.emit(RunEvent.ActionValidated(runId, validated))

                    when (val redecision = config.policy.decide(validated, PolicyContext(sessionId, runId, turnCounter))) {
                        is PolicyDecision.Deny -> {
                            rejectResumeAction(actionRecord, ErrorCodes.DENIED, redecision.reason, ErrorCodes.DENIED, RetryHint.NEVER)
                            return
                        }
                        is PolicyDecision.RequireConfirmation, PolicyDecision.Allow -> {}
                    }

                    val idempotencyKey = actionRecord.idempotencyKey
                    persist { s ->
                        val run = s.activeRun!!
                        s.copy(
                            activeRun = run.copy(
                                actions = replaceOrAppendAction(run.actions, buildActionRecord(action, registered, idempotencyKey, ActionStatus.Validated)),
                                phase = RunPhase.VALIDATING,
                                pendingConfirmation = null,
                                usage = tracker.usage,
                            ),
                        )
                    }
                    pendingExecution = dedupeOrExecute(action, registered, decodedInput, idempotencyKey)
                }
            }
        } catch (e: CancellationException) {
            if (e is RaiseCancellationException) throw e
            cancellationHandledInExecution = true
            stopOnCancellation()
            throw e
        }
        if (pendingExecution != null) {
            executeAction(pendingExecution)
        }
    }

    /** Clears the pending confirmation, records [actionRecord] as rejected with [code]/[message], and appends model-facing feedback. Used by [resumeTurn]'s expiry/reject/deny paths. */
    context(_: Raise<RunResult>)
    private suspend fun rejectResumeAction(actionRecord: ActionRecord, code: String, message: String, outcomeCode: String, retry: RetryHint) {
        val record = actionRecord.copy(status = ActionStatus.Rejected(code, message))
        persist { s ->
            val run = s.activeRun!!
            s.copy(
                activeRun = run.copy(
                    actions = replaceOrAppendAction(run.actions, record),
                    phase = RunPhase.GENERATING,
                    pendingConfirmation = null,
                    usage = tracker.usage,
                ),
                transcript = s.transcript + Message.ToolResult(actionRecord.actionId, actionRecord.toolName, ToolOutcome.Failure(outcomeCode, message, retry)),
            )
        }
        events?.emit(RunEvent.ActionRejected(runId, actionRecord.actionId, actionRecord.toolName, code, message))
    }

    // ---- recover: resolve a checkpointed WRITE and continue (or abort) the loop ----------

    context(_: Raise<RunResult>)
    private suspend fun recoverTurn(resolution: RecoveryResolution, actionRecord: ActionRecord) {
        when (resolution) {
            is RecoveryResolution.Succeeded -> completeRecovery(actionRecord, ToolOutcome.Success(resolution.output))
            is RecoveryResolution.DidNotHappen ->
                completeRecovery(actionRecord, ToolOutcome.Failure(ErrorCodes.TOOL_ERROR, resolution.message, RetryHint.LATER))
            RecoveryResolution.Abort ->
                finish(RunResult.Failed(runId, RunFailure(FailureCodes.RECOVERY_ABORTED, "recovery aborted by host"), tracker.usage))
        }
    }

    /** Records [actionRecord] as Completed with [outcome], clears the recovery checkpoint, and lets the loop continue generating. */
    context(_: Raise<RunResult>)
    private suspend fun completeRecovery(actionRecord: ActionRecord, outcome: ToolOutcome) {
        persist { s ->
            val run = s.activeRun!!
            s.copy(
                activeRun = run.copy(
                    actions = replaceOrAppendAction(run.actions, actionRecord.copy(status = ActionStatus.Completed(outcome))),
                    phase = RunPhase.GENERATING,
                    recoveryActionId = null,
                    usage = tracker.usage,
                ),
                transcript = s.transcript + Message.ToolResult(actionRecord.actionId, actionRecord.toolName, outcome),
            )
        }
        events?.emit(RunEvent.ActionCompleted(runId, actionRecord.actionId, outcome))
    }

    context(_: Raise<RunResult>)
    private suspend fun runTurn() {
        var pendingExecution: PendingExecution? = null
        try {
            tracker.canStartTurn()?.let { finish(RunResult.Exhausted(runId, it, tracker.usage)) }
            tracker.recordTurn()
            turnCounter += 1
            persistRun { it.copy(phase = RunPhase.GENERATING, turn = turnCounter) }

            val policyAllowed = config.policy.allowedTools(PolicyContext(sessionId, runId, turnCounter), config.tools.names)
            val allowed = policyAllowed intersect config.tools.names
            events?.emit(RunEvent.TurnStarted(runId, turnCounter, allowed))

            val context = config.contextSelector.select(tracked.value.transcript, config.budgets)
            if (allowed.isNotEmpty() && !config.adapter.capabilities.structuredActions) {
                finish(RunResult.Failed(runId, RunFailure(FailureCodes.ADAPTER_UNSUPPORTED, "adapter does not support structured actions"), tracker.usage))
            }

            val response = generateWithRepairs(context, allowed)

            val assistantMessage = Message.Assistant(response.text, response.actions)
            persist { s -> s.copy(transcript = s.transcript + assistantMessage) }
            events?.emit(RunEvent.AssistantMessage(runId, assistantMessage))

            if (response.finishReason == FinishReason.ASK_USER) {
                finish(RunResult.AwaitingInput(runId, response.text, tracker.usage))
            }
            if (response.actions.isEmpty()) {
                finish(RunResult.Completed(runId, response.text, tracker.usage))
            }

            pendingExecution = prepareAction(response.actions.single(), allowed)
        } catch (e: CancellationException) {
            // A raise (e.g. finish()) unwinds via a RaiseCancellationException, which IS-A
            // CancellationException; it must pass through untouched rather than be treated as a
            // real cancellation - only a genuine cancellation reaches the branch below.
            if (e is RaiseCancellationException) throw e
            // Mark handled so send()'s outer handler (below the loop) does not also call
            // stopOnCancellation() as this exception unwinds through it, which would otherwise
            // perform a second, redundant persist.
            cancellationHandledInExecution = true
            stopOnCancellation()
            throw e
        }
        if (pendingExecution != null) {
            executeAction(pendingExecution)
        }
    }

    // ---- step 3-4: generation with repairs -----------------------------------------------

    private sealed interface GenOutcome {
        data class Ok(val response: ModelResponse) : GenOutcome
        data class Violation(val reason: String) : GenOutcome
    }

    context(_: Raise<RunResult>)
    private suspend fun generateWithRepairs(context: List<Message>, allowed: Set<String>): ModelResponse {
        var repairHint: String? = null
        while (true) {
            val request = ModelRequest(config.instructions, context, config.tools.specs(allowed), GenerationLimits(config.budgets.maxOutputTokens), repairHint)
            val outcome = collect(request)
            val reason =
                when (outcome) {
                    is GenOutcome.Violation -> outcome.reason
                    is GenOutcome.Ok -> protocolViolationReason(outcome.response)
                }
            if (reason == null) return (outcome as GenOutcome.Ok).response

            events?.emit(RunEvent.RepairRequested(runId, reason))
            tracker.canRepair()?.let { limit -> finish(RunResult.Exhausted(runId, limit, tracker.usage)) }
            tracker.recordRepair()
            repairHint = reason
        }
    }

    context(_: Raise<RunResult>)
    private suspend fun collect(request: ModelRequest): GenOutcome {
        var complete: ModelResponse? = null
        var sawSecondComplete = false
        var failure: ModelFailure? = null
        var sinkFailure: Throwable? = null
        catch({
            config.adapter.generate(request)
                .transformWhile { event -> emit(event); event !is ModelEvent.Failed && sinkFailure == null }
                .collect { event ->
                    if (sinkFailure != null) return@collect
                    when (event) {
                        // The sink call is wrapped in its own Arrow `catch`, but its exception is
                        // only stashed here - not raised yet. Raising immediately would unwind a
                        // RaiseCancellationException through the adapter's own flow/collect
                        // frames (host code we don't control), where a generic host exception
                        // handler could mistake it for an ordinary exception and swallow or
                        // mishandle it. Instead we let this `catch({...})` block return normally
                        // and raise once we are back in this function's own frame, below.
                        is ModelEvent.TextDelta ->
                            catch({ events?.emit(RunEvent.TextDelta(runId, event.text)) }) { e -> sinkFailure = e }
                        is ModelEvent.Complete -> if (complete != null) sawSecondComplete = true else complete = event.response
                        // Asymmetric with the multi-Complete check above: a Failed event received
                        // after an earlier Complete simply wins (no "multiple terminal events"
                        // violation/repair path for this combination).
                        is ModelEvent.Failed -> failure = event.failure
                    }
                }
        }) { e ->
            finish(RunResult.Failed(runId, RunFailure(FailureCodes.MODEL_ERROR, e.message ?: "model error", e), tracker.usage))
        }
        sinkFailure?.let { raise(hostFailure(it)) }
        failure?.let { f -> finish(RunResult.Failed(runId, RunFailure(FailureCodes.MODEL_ERROR, f.message, f.cause), tracker.usage)) }
        return when {
            sawSecondComplete -> GenOutcome.Violation("multiple completions in one response")
            complete == null -> GenOutcome.Violation("missing completion")
            else -> GenOutcome.Ok(complete)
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

    private fun isDuplicateActionId(id: ActionId): Boolean = tracked.value.activeRun!!.actions.any { it.actionId == id }

    // ---- step 6-7: validate, policy, dedupe ------------------------------------------------

    private data class PendingExecution(
        val action: ActionRequest,
        val registered: RegisteredTool,
        val decodedInput: Any?,
        val idempotencyKey: String,
    )

    private fun buildActionRecord(action: ActionRequest, registered: RegisteredTool?, idempotencyKey: String, status: ActionStatus): ActionRecord =
        ActionRecord(
            actionId = action.id,
            toolName = action.toolName,
            toolVersion = registered?.spec?.version ?: 0,
            kind = registered?.kind ?: ToolKind.READ,
            arguments = action.arguments,
            idempotencyKey = idempotencyKey,
            status = status,
        )

    context(_: Raise<RunResult>)
    private suspend fun prepareAction(action: ActionRequest, allowed: Set<String>): PendingExecution? {
        val argsCanonical = action.arguments.canonicalString()
        val argsBytes = argsCanonical.encodeToByteArray().size
        val registeredMaybe = config.tools[action.toolName]
        val idempotencyKey = "${action.toolName}@${registeredMaybe?.spec?.version ?: 0}:$argsCanonical"

        suspend fun reject(code: String, message: String, retry: RetryHint) {
            persistAction(
                buildActionRecord(action, registeredMaybe, idempotencyKey, ActionStatus.Rejected(code, message)),
                transcriptMessage = Message.ToolResult(action.id, action.toolName, ToolOutcome.Failure(code, message, retry)),
            )
            events?.emit(RunEvent.ActionRejected(runId, action.id, action.toolName, code, message))
        }

        if (argsBytes > config.budgets.maxArgumentBytes) {
            reject(ErrorCodes.ARGUMENTS_TOO_LARGE, "arguments of $argsBytes bytes exceed the ${config.budgets.maxArgumentBytes} byte limit", RetryHint.NEVER)
            return null
        }
        if (action.toolName !in allowed) {
            reject(ErrorCodes.TOOL_NOT_AVAILABLE, "unknown tool", RetryHint.ADJUST_ARGUMENTS)
            return null
        }
        val registered = registeredMaybe ?: run {
            reject(ErrorCodes.TOOL_NOT_AVAILABLE, "unknown tool", RetryHint.ADJUST_ARGUMENTS)
            return null
        }
        val violations = registered.validateSchema(action.arguments)
        if (violations.isNotEmpty()) {
            reject(ErrorCodes.SCHEMA_INVALID, "schema violations: ${violations.joinToString()}", RetryHint.ADJUST_ARGUMENTS)
            return null
        }
        val decodedInput: Any? =
            recoverError({ registered.decode(action.arguments) }) { failure ->
                when (failure) {
                    is DecodeFailure.Malformed -> reject(ErrorCodes.DECODE_FAILED, failure.message, RetryHint.ADJUST_ARGUMENTS)
                    is DecodeFailure.Invalid -> reject(ErrorCodes.INVALID_ARGUMENTS, failure.message, RetryHint.ADJUST_ARGUMENTS)
                }
                return null
            }

        tracker.canCallTool()?.let { limit -> finish(RunResult.Exhausted(runId, limit, tracker.usage)) }

        persistAction(buildActionRecord(action, registered, idempotencyKey, ActionStatus.Validated), phase = RunPhase.VALIDATING)
        val validated = ValidatedAction(action.id, action.toolName, registered.spec.version, action.arguments, decodedInput)
        events?.emit(RunEvent.ActionValidated(runId, validated))

        when (val decision = config.policy.decide(validated, PolicyContext(sessionId, runId, turnCounter))) {
            is PolicyDecision.Deny -> {
                reject(ErrorCodes.DENIED, decision.reason, RetryHint.NEVER)
                return null
            }
            is PolicyDecision.RequireConfirmation -> {
                val createdAt = config.epochClock.nowMillis()
                val pending =
                    PendingConfirmation(
                        actionId = action.id,
                        toolName = action.toolName,
                        toolVersion = registered.spec.version,
                        arguments = action.arguments,
                        prompt = decision.prompt,
                        createdAtMillis = createdAt,
                        expiresAtMillis = decision.ttl?.let { createdAt + it.inWholeMilliseconds },
                    )
                persist { s ->
                    val run = s.activeRun!!
                    s.copy(
                        activeRun = run.copy(
                            actions = replaceOrAppendAction(run.actions, buildActionRecord(action, registered, idempotencyKey, ActionStatus.AwaitingConfirmation)),
                            phase = RunPhase.AWAITING_CONFIRMATION,
                            pendingConfirmation = pending,
                            usage = tracker.usage,
                        ),
                    )
                }
                events?.emit(RunEvent.ConfirmationRequired(runId, pending))
                finish(RunResult.AwaitingConfirmation(runId, pending, tracker.usage))
            }
            PolicyDecision.Allow -> {}
        }

        return dedupeOrExecute(action, registered, decodedInput, idempotencyKey)
    }

    /** Dedupe check (WRITE tools) then build a [PendingExecution], or short-circuit via the prior completion. Shared by [prepareAction]'s Allow path and [resumeTurn]'s Approve recheck. */
    context(_: Raise<RunResult>)
    private suspend fun dedupeOrExecute(action: ActionRequest, registered: RegisteredTool, decodedInput: Any?, idempotencyKey: String): PendingExecution? {
        if (config.deduplicateWrites && registered.kind == ToolKind.WRITE) {
            val existing =
                (tracked.value.completedActions + tracked.value.activeRun!!.actions).firstOrNull {
                    it.idempotencyKey == idempotencyKey && it.status is ActionStatus.Completed && it.actionId != action.id
                }
            if (existing != null) {
                val outcome = (existing.status as ActionStatus.Completed).outcome
                persistAction(
                    buildActionRecord(action, registered, idempotencyKey, ActionStatus.Completed(outcome)),
                    transcriptMessage = Message.ToolResult(action.id, action.toolName, outcome),
                )
                events?.emit(RunEvent.ActionDeduplicated(runId, action.id, existing.actionId))
                events?.emit(RunEvent.ActionCompleted(runId, action.id, outcome))
                return null
            }
        }

        return PendingExecution(action, registered, decodedInput, idempotencyKey)
    }

    // ---- step 8: execution ------------------------------------------------------------------

    context(_: Raise<RunResult>)
    private suspend fun executeAction(pending: PendingExecution) {
        val (action, registered, decodedInput, idempotencyKey) = pending
        tracker.recordToolCall()
        persistAction(buildActionRecord(action, registered, idempotencyKey, ActionStatus.Started), phase = RunPhase.EXECUTING)
        events?.emit(RunEvent.ActionStarted(runId, action.id, action.toolName))

        val context = ToolContext(sessionId, runId, action.id, idempotencyKey, tracker.snapshot())
        var toolFailure: ToolFailure? = null
        val value: JsonElement? =
            try {
                recoverError({ registered.execute(decodedInput, context) }) { f -> toolFailure = f; null }
            } catch (e: CancellationException) {
                // A finish()/raise() cannot unwind through this try (only the tool call itself is
                // inside it - see below), but recoverError's own ToolFailure raise could in
                // principle surface as a RaiseCancellationException too if a Tool implementation
                // misused a foreign Raise scope; guard defensively, same as runTurn/resumeTurn.
                if (e is RaiseCancellationException) throw e
                cancellationHandledInExecution = true
                withContext(NonCancellable) {
                    if (registered.kind == ToolKind.READ) {
                        persistBestEffort { s ->
                            val run = s.activeRun ?: return@persistBestEffort s
                            s.copy(
                                activeRun = null,
                                completedActions = s.completedActions +
                                    replaceOrAppendAction(run.actions, buildActionRecord(action, registered, idempotencyKey, ActionStatus.Cancelled)),
                                cumulativeUsage = sumUsage(s.cumulativeUsage, tracker.usage),
                            )
                        }
                    } else {
                        persistBestEffort { s ->
                            val run = s.activeRun ?: return@persistBestEffort s
                            s.copy(
                                activeRun = run.copy(
                                    phase = RunPhase.RECOVERY_REQUIRED,
                                    actions = replaceOrAppendAction(
                                        run.actions,
                                        buildActionRecord(action, registered, idempotencyKey, ActionStatus.Uncertain("cancelled during execution")),
                                    ),
                                    recoveryActionId = action.id,
                                    usage = tracker.usage,
                                ),
                            )
                        }
                    }
                }
                throw e
            }

        // The tool call itself has already returned (successfully or with a ToolFailure) by this
        // point: a cancellation arriving during the persist/emit below is NOT a cancellation of
        // the tool call and must not be reinterpreted as one (that would risk mislabeling an
        // already-completed WRITE as Uncertain/RECOVERY_REQUIRED - a duplicate-write hazard on a
        // later recover()). It is handled like any other mid-run cancellation, by runTurn's/
        // resumeTurn's own try/catch(CancellationException).
        when (val failure = toolFailure) {
            is ToolFailure.Uncertain -> {
                val record = buildActionRecord(action, registered, idempotencyKey, ActionStatus.Uncertain(failure.message))
                persistAction(record, phase = RunPhase.RECOVERY_REQUIRED, recoveryActionId = action.id)
                finish(RunResult.RecoveryRequired(runId, record, tracker.usage))
            }
            is ToolFailure.Failure -> {
                val outcome = ToolOutcome.Failure(failure.code, failure.message, failure.retry)
                persistAction(
                    buildActionRecord(action, registered, idempotencyKey, ActionStatus.Completed(outcome)),
                    transcriptMessage = Message.ToolResult(action.id, action.toolName, outcome),
                )
                events?.emit(RunEvent.ActionCompleted(runId, action.id, outcome))
            }
            null -> {
                val result = value!!
                val outputBytes = result.canonicalString().encodeToByteArray().size
                val outcome: ToolOutcome =
                    if (outputBytes > config.budgets.maxToolResultBytes) {
                        ToolOutcome.Failure(ErrorCodes.RESULT_TOO_LARGE, "tool result of $outputBytes bytes exceeds the ${config.budgets.maxToolResultBytes} byte limit", RetryHint.NEVER)
                    } else {
                        ToolOutcome.Success(result)
                    }
                persistAction(
                    buildActionRecord(action, registered, idempotencyKey, ActionStatus.Completed(outcome)),
                    transcriptMessage = Message.ToolResult(action.id, action.toolName, outcome),
                )
                events?.emit(RunEvent.ActionCompleted(runId, action.id, outcome))
            }
        }
    }

    // ---- persistence & finishing --------------------------------------------------------

    private fun replaceOrAppendAction(actions: List<ActionRecord>, record: ActionRecord): List<ActionRecord> {
        val index = actions.indexOfFirst { it.actionId == record.actionId }
        return if (index >= 0) actions.toMutableList().also { it[index] = record } else actions + record
    }

    private fun sumUsage(a: BudgetUsage, b: BudgetUsage): BudgetUsage =
        BudgetUsage(a.turns + b.turns, a.toolCalls + b.toolCalls, a.repairs + b.repairs, a.elapsedMillis + b.elapsedMillis)

    private fun publish() {
        snapshotsFlow.value = SessionSnapshot(sessionId, tracked.revision, tracked.value)
    }

    /** Maps a raised [StoreFailure] to its [RunResult.Failed] per the Global Constraints' engine mapping. */
    private fun storeFailureResult(runId: RunId, failure: StoreFailure, usage: BudgetUsage): RunResult.Failed =
        when (failure) {
            is StoreFailure.Conflict -> RunResult.Failed(runId, RunFailure(FailureCodes.STORE_CONFLICT, "concurrent modification"), usage)
            is StoreFailure.Io -> RunResult.Failed(runId, RunFailure(FailureCodes.STORE_ERROR, failure.message, failure.cause), usage)
            is StoreFailure.IncompatibleFormat ->
                RunResult.Failed(
                    runId,
                    RunFailure(FailureCodes.STORE_INCOMPATIBLE_FORMAT, "session format ${failure.found}, expected ${failure.expected}"),
                    usage,
                )
        }

    /**
     * Loads (and reopen-normalises) the tracked state for an entry point (`tracked` is set and
     * published on success). Raises the [storeFailureResult]-mapped [RunResult] if the store
     * itself fails - a crash/fault here surfaces as a result, never an uncaught exception. No run
     * exists yet at this point, so this never goes through [finish] (there is nothing to fold, and
     * no [RunEvent.RunFinished] to emit for a session that never started a run).
     */
    context(_: Raise<RunResult>)
    private suspend fun loadTracked() {
        tracked =
            withError({ failure: StoreFailure -> storeFailureResult(RunId("none"), failure, BudgetUsage()) }) {
                loadNormalisedSessionState(config.store, sessionId, config.adapter.identity.id)
            }
        publish()
    }

    /**
     * Persists a transform of the whole session state via CAS against the tracked revision. A
     * store failure here goes through [finish] (not a bare [withError] raise) so `RunFinished` is
     * emitted and the STORE_* skip-persist branch in [finish] applies, exactly as before this run
     * was rewritten onto `Raise`.
     */
    context(_: Raise<RunResult>)
    private suspend fun persist(transform: (SessionState) -> SessionState): SessionState {
        val newState = transform(tracked.value)
        val revision =
            recoverError({ config.store.compareAndSet(sessionId, tracked.revision, newState) }) { failure ->
                finish(storeFailureResult(runId, failure, tracker.usage))
            }
        tracked = Versioned(revision, newState)
        publish()
        return newState
    }

    /** Convenience: persist a transform of just the active run's fields, keeping usage in sync. */
    context(_: Raise<RunResult>)
    private suspend fun persistRun(transform: (RunState) -> RunState) {
        persist { s -> s.copy(activeRun = transform(s.activeRun!!).copy(usage = tracker.usage)) }
    }

    /** Convenience: upsert an [ActionRecord] into the active run, optionally moving its phase and/or appending a transcript message. */
    context(_: Raise<RunResult>)
    private suspend fun persistAction(record: ActionRecord, phase: RunPhase? = null, transcriptMessage: Message? = null, recoveryActionId: ActionId? = null) {
        persist { s ->
            val run = s.activeRun!!
            s.copy(
                activeRun = run.copy(
                    actions = replaceOrAppendAction(run.actions, record),
                    phase = phase ?: run.phase,
                    usage = tracker.usage,
                    recoveryActionId = recoveryActionId ?: run.recoveryActionId,
                ),
                transcript = if (transcriptMessage != null) s.transcript + transcriptMessage else s.transcript,
            )
        }
    }

    /**
     * Best-effort persist; never raises. Two callers, both under `withContext(NonCancellable)`:
     * [stopOnCancellation] (handling a [CancellationException]) and [hostFailure] (handling a
     * host-callback [Throwable]).
     */
    private suspend fun persistBestEffort(transform: (SessionState) -> SessionState) {
        val newState = transform(tracked.value)
        val revision = recoverError({ config.store.compareAndSet(sessionId, tracked.revision, newState) }) { _ -> return }
        tracked = Versioned(revision, newState)
        publish()
        // best effort on failure: the failure is dropped (the early `return` above skips the
        // update entirely); a CancellationException that led here still propagates untouched
    }

    /** Persists the final state transition (if any) for [result], emits RunFinished, then unwinds via [raise]. */
    context(_: Raise<RunResult>)
    private suspend fun finish(result: RunResult): Nothing {
        val finalResult =
            when (result) {
                is RunResult.Completed, is RunResult.AwaitingInput, is RunResult.Exhausted -> persistFinalOrFail(result)
                is RunResult.Failed ->
                    if (result.failure.code == FailureCodes.STORE_CONFLICT ||
                        result.failure.code == FailureCodes.STORE_ERROR ||
                        result.failure.code == FailureCodes.STORE_INCOMPATIBLE_FORMAT
                    ) {
                        result
                    } else {
                        persistFinalOrFail(result)
                    }
                is RunResult.AwaitingConfirmation, is RunResult.RecoveryRequired, is RunResult.Busy -> result
            }
        events?.emit(RunEvent.RunFinished(runId, finalResult))
        raise(finalResult)
    }

    private suspend fun persistFinalOrFail(result: RunResult): RunResult {
        val current = tracked.value
        val run = current.activeRun ?: return result
        val newState =
            current.copy(
                activeRun = null,
                completedActions = current.completedActions + run.actions,
                cumulativeUsage = sumUsage(current.cumulativeUsage, tracker.usage),
            )
        val revision =
            recoverError({ config.store.compareAndSet(sessionId, tracked.revision, newState) }) { failure ->
                return storeFailureResult(runId, failure, tracker.usage)
            }
        tracked = Versioned(revision, newState)
        publish()
        return result
    }

    /**
     * Handles a [Throwable] (never [CancellationException], which is rethrown by the caller
     * before reaching here; a store failure never reaches here either - it surfaces as a
     * [RunResult.Failed] via [storeFailureResult]) thrown by a host-supplied callback
     * (`ExecutionPolicy`, `ContextSelector`, `EventSink`, ...) that escaped the run loop.
     *
     * If the run had already reached a paused, durable phase - [RunPhase.AWAITING_CONFIRMATION] or
     * [RunPhase.RECOVERY_REQUIRED] - the exception can only have come from [finish]'s own
     * `RunFinished` emission for that already-persisted pause (e.g. a sink that throws on
     * `RunFinished`). The pause must not be destroyed: the store is left untouched and
     * `resume()`/`recover()` remain usable. Likewise, if `activeRun` is already `null` (a terminal
     * result was already persisted by [finish]), no persist is needed. Only when the run is still
     * genuinely active does this fold it best-effort into session history, under
     * `withContext(NonCancellable)` like [stopOnCancellation]. Either way, this emits
     * [RunEvent.RunFinished] (guarding the sink call itself so a throwing sink cannot recurse) and
     * returns a terminal [RunResult.Failed].
     */
    private suspend fun hostFailure(e: Throwable): RunResult {
        val run = tracked.value.activeRun
        if (run != null && run.phase != RunPhase.AWAITING_CONFIRMATION && run.phase != RunPhase.RECOVERY_REQUIRED) {
            withContext(NonCancellable) {
                persistBestEffort { s ->
                    val active = s.activeRun ?: return@persistBestEffort s
                    s.copy(
                        activeRun = null,
                        completedActions = s.completedActions + active.actions,
                        cumulativeUsage = sumUsage(s.cumulativeUsage, tracker.usage),
                    )
                }
            }
        }
        val result =
            RunResult.Failed(runId, RunFailure(FailureCodes.HOST_ERROR, "host callback threw: ${e::class.simpleName}: ${e.message}", e), tracker.usage)
        // Guard: a throwing sink must not recurse or propagate out of failure handling.
        catch({ events?.emit(RunEvent.RunFinished(runId, result)) }) { _ -> }
        return result
    }

    /** Cancellation during generation or validation (any boundary other than step 8's own handling). */
    private suspend fun stopOnCancellation() {
        withContext(NonCancellable) {
            persistBestEffort { s ->
                val run = s.activeRun ?: return@persistBestEffort s
                s.copy(
                    activeRun = null,
                    completedActions = s.completedActions + run.actions,
                    cumulativeUsage = sumUsage(s.cumulativeUsage, tracker.usage),
                )
            }
        }
    }
}
