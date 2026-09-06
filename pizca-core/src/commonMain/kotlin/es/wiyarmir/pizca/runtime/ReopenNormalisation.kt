package es.wiyarmir.pizca.runtime

import es.wiyarmir.pizca.SessionId
import es.wiyarmir.pizca.budget.BudgetUsage
import es.wiyarmir.pizca.session.ActionRecord
import es.wiyarmir.pizca.session.ActionStatus
import es.wiyarmir.pizca.session.RunPhase
import es.wiyarmir.pizca.session.RunState
import es.wiyarmir.pizca.session.SessionState
import es.wiyarmir.pizca.session.SessionStore
import es.wiyarmir.pizca.session.StoreFailure
import es.wiyarmir.pizca.session.Versioned
import es.wiyarmir.pizca.tool.ToolKind
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.either

/**
 * Loads (or creates) a session's state and applies the reopen-normalisation table below to any
 * dangling active run, persisting the result via CAS. Shared by [Session.open] and every
 * [TurnEngine] entry point so a host that skips `open()` sees identical behaviour.
 *
 * If a concurrent writer wins the CAS race, the original (un-normalised) snapshot is returned
 * unchanged rather than retried - the caller's own next write against that stale revision will
 * then fail with a store conflict, which is a simple and sufficient way to surface the race.
 */
context(_: Raise<StoreFailure>)
internal suspend fun loadNormalisedSessionState(store: SessionStore, sessionId: SessionId, modelId: String): Versioned<SessionState> {
    val loaded = loadOrCreateSessionState(store, sessionId, modelId)
    val normalised = normaliseReopenedState(loaded.value)
    if (normalised == loaded.value) return loaded
    return either { store.compareAndSet(sessionId, loaded.revision, normalised) }.fold(
        ifLeft = { failure ->
            when (failure) {
                is StoreFailure.Conflict -> loaded
                else -> raise(failure)
            }
        },
        ifRight = { revision -> Versioned(revision, normalised) },
    )
}

/**
 * Pure reopen-normalisation table for a dangling active run left behind by a crash or store
 * failure. `Completed` action records are never re-executed. AWAITING_CONFIRMATION and
 * RECOVERY_REQUIRED runs are left untouched - they already describe a paused/checkpointed state a
 * host resumes explicitly via `resume()`/`recover()`.
 *
 * - GENERATING: no in-flight action to account for - fold the run (its actions and usage) into
 *   the session's completed history with no transcript change.
 * - VALIDATING with a `Validated` action record: the assistant message that proposed it is
 *   already in the transcript and stays; reject that action as interrupted, then fold the run.
 * - EXECUTING with a `Started` record on a READ tool: the tool has no durable side effect to
 *   account for - reject the action as interrupted, then fold the run.
 * - EXECUTING with a `Started` record on a WRITE tool: the tool may or may not have committed -
 *   mark it `Uncertain` and move the run to RECOVERY_REQUIRED so a host resolves it via `recover()`.
 */
internal fun normaliseReopenedState(state: SessionState): SessionState {
    val run = state.activeRun ?: return state
    return when (run.phase) {
        RunPhase.GENERATING -> foldDanglingRun(state, run)
        RunPhase.VALIDATING -> {
            val validated = run.actions.lastOrNull { it.status is ActionStatus.Validated }
            val runToFold = if (validated == null) run else run.copy(actions = replaceAction(run.actions, rejectedInterrupted(validated)))
            foldDanglingRun(state, runToFold)
        }
        RunPhase.EXECUTING -> {
            val started = run.actions.lastOrNull { it.status is ActionStatus.Started }
            when {
                started == null -> foldDanglingRun(state, run)
                started.kind == ToolKind.READ ->
                    foldDanglingRun(state, run.copy(actions = replaceAction(run.actions, rejectedInterrupted(started))))
                else -> {
                    val uncertain = started.copy(status = ActionStatus.Uncertain("interrupted before result was recorded"))
                    state.copy(
                        activeRun = run.copy(
                            actions = replaceAction(run.actions, uncertain),
                            phase = RunPhase.RECOVERY_REQUIRED,
                            recoveryActionId = uncertain.actionId,
                        ),
                    )
                }
            }
        }
        RunPhase.AWAITING_CONFIRMATION, RunPhase.RECOVERY_REQUIRED, RunPhase.COMPLETED, RunPhase.STOPPED -> state
    }
}

private fun rejectedInterrupted(record: ActionRecord): ActionRecord =
    record.copy(status = ActionStatus.Rejected("interrupted", "run interrupted before execution"))

private fun replaceAction(actions: List<ActionRecord>, record: ActionRecord): List<ActionRecord> {
    val index = actions.indexOfFirst { it.actionId == record.actionId }
    return if (index >= 0) actions.toMutableList().also { it[index] = record } else actions + record
}

private fun foldDanglingRun(state: SessionState, run: RunState): SessionState =
    state.copy(
        activeRun = null,
        completedActions = state.completedActions + run.actions,
        cumulativeUsage = sumUsage(state.cumulativeUsage, run.usage),
    )

private fun sumUsage(a: BudgetUsage, b: BudgetUsage): BudgetUsage =
    BudgetUsage(a.turns + b.turns, a.toolCalls + b.toolCalls, a.repairs + b.repairs, a.elapsedMillis + b.elapsedMillis)
