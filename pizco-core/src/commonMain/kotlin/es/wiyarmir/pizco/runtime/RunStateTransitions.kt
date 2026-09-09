package es.wiyarmir.pizco.runtime

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.RetryHint
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.RunOutcome
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.RunState
import es.wiyarmir.pizco.session.RunSummary
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.answeredActions
import es.wiyarmir.pizco.session.indexedTranscriptGroups
import es.wiyarmir.pizco.session.transcriptGroups
import es.wiyarmir.pizco.session.unansweredActions
import es.wiyarmir.pizco.tool.ToolKind
import kotlinx.serialization.json.JsonObject

/** The pure decision made by [RunStateTransitions.dedupeDecision] for a WRITE tool call. */
internal sealed interface DedupeDecision {
  /** A prior committed completion with the same idempotency key exists; reuse its outcome. */
  data class Reuse(val outcome: ToolOutcome, val originalActionId: ActionId) : DedupeDecision

  /**
   * A prior attempt at this operation has an unresolved (`Started`/`Uncertain`) outcome: it is a
   * replay barrier until a host reconciles it via [Session.reconcile] (or `recover()` while it is
   * still the active run's own checkpoint).
   */
  data class Blocked(val record: ActionRecord) : DedupeDecision

  /** No matching prior completion (or only non-committed ones); the tool must actually run. */
  data object Execute : DedupeDecision
}

/**
 * Pure state-transition rules shared by every run exit path (normal completion, cancellation, host
 * failure, reopen after a crash, and - in a later task - deadline/recovery exits). Holds no
 * suspend, store, or clock dependency: every input the rules need is passed in.
 */
internal object RunStateTransitions {

  /**
   * The single shape of an "interrupted" tool result: every path that resolves an in-flight action
   * without a genuine tool outcome (rejected-as-interrupted or cancelled) appends this to the
   * transcript, so the model context always has a paired result for every assistant tool call
   * (R-41).
   */
  fun interruptedToolResult(
    actionId: ActionId,
    toolName: String,
    reason: String,
  ): Message.ToolResult =
    Message.ToolResult(
      actionId,
      toolName,
      ToolOutcome.Failure(ErrorCodes.INTERRUPTED, reason, RetryHint.LATER),
    )

  /**
   * Normalises an interrupted active run: an in-flight action is resolved to a terminal or
   * checkpointed status so it is never silently lost or replayed. Superset of the reopen table that
   * also runs on cancellation, host failure and (later) deadline exits.
   *
   * - No active run, or a paused phase ([RunPhase.AWAITING_CONFIRMATION],
   *   [RunPhase.RECOVERY_REQUIRED]): returned unchanged - those describe a durable pause a host
   *   resolves explicitly via `resume()`/`recover()`.
   * - [RunPhase.GENERATING]: no `ActionRecord` to account for - unchanged by this rule (the caller
   *   archives it), but see the orphan pairing below.
   * - [RunPhase.VALIDATING] with a `Validated` action record: rejected as interrupted (with a
   *   model-facing tool result), run kept for the caller to archive.
   * - [RunPhase.EXECUTING] with a `Started` record on a READ tool: rejected as interrupted (with a
   *   model-facing tool result), run kept for the caller to archive.
   * - [RunPhase.EXECUTING] with a `Started` record on a WRITE tool: the tool may or may not have
   *   committed - marked `Uncertain`, run moved to [RunPhase.RECOVERY_REQUIRED] and kept (not
   *   archived) so a host resolves it via `recover()`.
   *
   * For every phase above except the already-paused ones - and except a run this very call just
   * checkpointed as [RunPhase.RECOVERY_REQUIRED] - this also runs [pairOrphanedAssistantToolCalls]
   * once the phase-specific rule has been applied - this is what covers a tool call whose assistant
   * message was persisted and then the run was interrupted before any `ActionRecord` for it existed
   * at all (still [RunPhase.GENERATING]), so the model context stays valid after reopening even for
   * that window. An action with an unresolved `Started`/`Uncertain` record is never paired here -
   * its barrier is the record itself, and it is paired later with the record's own outcome once it
   * is resolved (by a later `normaliseInterrupted` call, once `recover()`/`reconcile()` has moved
   * it to `Completed`).
   *
   * [usage], when non-null, replaces [RunState.usage] on the [RunPhase.RECOVERY_REQUIRED]
   * transition above with the live tracker usage at the moment of interruption - the caller's
   * last-persisted `run.usage` would otherwise understate elapsed time and let a later `recover()`
   * restore spent budget (R-44/G4). Callers that hold a live
   * [es.wiyarmir.pizco.budget.BudgetTracker] for the run being normalised pass its `usage`; a
   * reopen (no tracker exists yet) passes `null`.
   */
  fun normaliseInterrupted(
    state: SessionState,
    reason: String,
    usage: BudgetUsage? = null,
  ): SessionState {
    val run = state.activeRun ?: return state
    val result =
      when (run.phase) {
        RunPhase.GENERATING -> state
        RunPhase.VALIDATING -> {
          val validated = run.actions.lastOrNull { it.status is ActionStatus.Validated }
          if (validated == null) state else rejectInterrupted(state, run, validated, reason)
        }
        RunPhase.EXECUTING -> {
          val started = run.actions.lastOrNull { it.status is ActionStatus.Started }
          when {
            started == null -> state
            started.kind == ToolKind.READ -> rejectInterrupted(state, run, started, reason)
            else -> {
              val uncertain = started.copy(status = ActionStatus.Uncertain(reason))
              state.copy(
                activeRun =
                  run.copy(
                    actions = replaceAction(run.actions, uncertain),
                    phase = RunPhase.RECOVERY_REQUIRED,
                    recoveryActionKey = uncertain.key,
                    // The recovery checkpoint must reflect the live tracker usage at the moment
                    // this WRITE was interrupted, not the last-persisted (pre-execution) usage -
                    // otherwise a later recover() would restore spent time (R-44/G4).
                    usage = usage ?: run.usage,
                  )
              )
            }
          }
        }
        RunPhase.AWAITING_CONFIRMATION,
        RunPhase.RECOVERY_REQUIRED,
        RunPhase.COMPLETED,
        RunPhase.STOPPED -> return state
      }
    // A WRITE this very call just checkpointed as Uncertain (phase -> RECOVERY_REQUIRED above) is
    // not an orphan to pair - its barrier *is* the record, and the paired result is written by a
    // later recover()/reconcile(), never fabricated here.
    if (result.activeRun?.phase == RunPhase.RECOVERY_REQUIRED) return result
    return pairOrphanedAssistantToolCalls(result, reason)
  }

  /**
   * Pairs every [Message.Assistant] action in [state]'s transcript that has no [Message.ToolResult]
   * assigned to its own group by [es.wiyarmir.pizco.session.transcriptGroups] - the single
   * definition of pairing, shared with transcript retention. Two calls in different groups that
   * reuse the same provider action id are therefore paired independently - e.g. a tool call whose
   * assistant message was persisted and then the run was interrupted before [Session]/[TurnEngine]
   * ever created an [ActionRecord] for it at all (still [RunPhase.GENERATING]). An orphan with no
   * matching record at all - or one whose record is unresolved (`Started`/`Uncertain`) - gets
   * [interruptedToolResult]: the `Started`/`Uncertain` exclusion covers both the run this very call
   * just checkpointed (belt-and-braces with the `RECOVERY_REQUIRED` skip in [normaliseInterrupted])
   * and a *historical* unresolved WRITE left in `completedActions` by an earlier `recover(Abort)` -
   * such a barrier's real outcome is still unknown, so a later, unrelated normalisation (e.g. of a
   * plain `Completed` run) must not fabricate an `interrupted` result for it.
   *
   * A `Completed` record is reused for an orphan (e.g. after `reconcile()`, which resolves the
   * record without ever touching the transcript) only when it belongs to *that call occurrence*:
   * its `(actionId, toolName, arguments)` triple must equal the call's, and it must not already be
   * accounted for by an earlier occurrence of the same triple that is answered within its own
   * group. Provider ids repeat across runs, so an id-only lookup could otherwise hand a brand-new
   * call the success of an earlier, already-paired one - telling the model an operation succeeded
   * that never executed. Orphans are resolved earliest-first and take the oldest record not already
   * accounted for, since a record is created when its call is dispatched; every reuse is accounted
   * for, so no record answers two calls. When ownership cannot be established - no matching record,
   * or more than one that could be the source - the orphan gets [interruptedToolResult].
   * Idempotent: an action id that already has a paired result (including one just appended by the
   * phase-specific rule above) is never paired twice.
   *
   * Each fabricated result is inserted into its *own group*, directly after the group's existing
   * messages - never at the transcript tail. A result appended after its owner's group has closed
   * (an orphan with later turns behind it, e.g. an `Uncertain` WRITE abandoned by `recover(Abort)`
   * and later resolved by `reconcile()`) would be an ownerless group: the owner would stay
   * unanswered, its group protected forever, and every later normalisation would append yet another
   * result. Not run for [RunPhase.AWAITING_CONFIRMATION]/[RunPhase.RECOVERY_REQUIRED] (the caller
   * returns before reaching here) - those phases' own pending action is legitimately unpaired until
   * a host resolves it.
   */
  private fun pairOrphanedAssistantToolCalls(state: SessionState, reason: String): SessionState {
    val activeActions = state.activeRun?.actions ?: emptyList()
    // Grouped (not associateBy/"last wins"): two different runs can reuse the same provider
    // actionId (R-42 covers durable identity via ActionRecord.key, not this transcript-pairing
    // fallback), and a "last wins" map could silently drop an earlier run's still-unresolved
    // Started/Uncertain record from unresolvedIds below.
    val unresolvedIds =
      (activeActions + state.completedActions)
        .groupBy { it.actionId }
        .filterValues { records ->
          records.any { it.status is ActionStatus.Started || it.status is ActionStatus.Uncertain }
        }
        .keys
    // Completed records that could account for a call occurrence, keyed by the (actionId, toolName,
    // arguments) triple of the call they were built from and ordered oldest-first (archived runs,
    // then the active run): occurrences consume them oldest-first, in the order they were created.
    val candidates =
      (state.completedActions + activeActions)
        .filter { it.status is ActionStatus.Completed }
        .groupBy { CallTriple(it.actionId, it.toolName, it.arguments) }
    // Occurrences of each triple that already have a result in their own group: those consumed a
    // record each, and what they consumed can never answer a later orphan.
    val groups = transcriptGroups(state.transcript)
    val accounted = mutableMapOf<CallTriple, Int>()
    for (group in groups) {
      for (call in group.answeredActions()) {
        val triple = CallTriple(call.id, call.toolName, call.arguments)
        accounted[triple] = (accounted[triple] ?: 0) + 1
      }
    }
    val orphansByGroup = groups.map { group ->
      group.unansweredActions().filter { it.id !in unresolvedIds }
    }
    if (orphansByGroup.all { it.isEmpty() }) return state
    // Earliest orphan first: a record is created when its call is dispatched, so the oldest
    // unaccounted record belongs to the oldest unaccounted occurrence of that triple. Each reuse is
    // accounted for, so a later orphan of the same triple cannot reuse the same record.
    fun resultFor(call: ActionRequest): Message.ToolResult {
      val triple = CallTriple(call.id, call.toolName, call.arguments)
      val records = candidates[triple] ?: emptyList()
      val used = accounted[triple] ?: 0
      // Exactly one unaccounted record can be this call's: reuse its real outcome. None, or more
      // than one (two archived runs' completions could each be the source), and the call may never
      // have run - the model is told it was interrupted rather than handed a guess.
      if (records.size - used != 1) return interruptedToolResult(call.id, call.toolName, reason)
      accounted[triple] = used + 1
      val status = records[used].status as ActionStatus.Completed
      return Message.ToolResult(call.id, call.toolName, status.outcome)
    }
    val transcript = groups.flatMapIndexed { index, group ->
      group.messages + orphansByGroup[index].map(::resultFor)
    }
    return state.copy(transcript = transcript)
  }

  /** The identity an orphaned call and an [ActionRecord] must share for the record to answer it. */
  private data class CallTriple(
    val actionId: ActionId,
    val toolName: String,
    val arguments: JsonObject,
  )

  /**
   * Drops unprotected transcript groups (see [es.wiyarmir.pizco.session.transcriptGroups])
   * oldest-first while the transcript is longer than [cap], and increments
   * [SessionState.droppedMessages] by the number of messages removed. A group holding an unresolved
   * assistant tool call is never dropped, so the retained transcript may still exceed [cap] once no
   * unprotected group remains - the bound is soft. Deterministic and idempotent; returns the same
   * instance when nothing is dropped.
   *
   * The kept messages are emitted in their original transcript order: the rebuild marks the dropped
   * groups' indices and filters the original list, rather than concatenating the surviving groups'
   * messages, which would reorder a defensive ownerless [Message.ToolResult] sitting between an
   * assistant call and its own result. Ownerless results are defensive; the engine does not produce
   * them now that orphan pairing inserts every fabricated result inside its owner's group.
   */
  internal fun retainTranscript(state: SessionState, cap: Int): SessionState {
    if (state.transcript.size <= cap) return state
    val groups = indexedTranscriptGroups(state.transcript)
    val dropped = mutableSetOf<Int>()
    var size = state.transcript.size
    for (group in groups) {
      if (size <= cap) break
      if (group.group.protected) continue
      dropped += group.indices
      size -= group.group.messages.size
    }
    val removed = state.transcript.size - size
    if (removed == 0) return state
    val kept = state.transcript.filterIndexed { index, _ -> index !in dropped }
    return state.copy(transcript = kept, droppedMessages = state.droppedMessages + removed)
  }

  /**
   * Archives a terminal run: moves its actions into [SessionState.completedActions], adds
   * [RunSummary.usage] (the live usage at the moment the run finished, not the last-persisted
   * [RunState.usage]) into [SessionState.cumulativeUsage], and records [summary] as
   * [SessionState.lastRun]. Precondition: no `Started` action remains in the run - call
   * [normaliseInterrupted] first.
   */
  fun archive(state: SessionState, summary: RunSummary): SessionState {
    val run = state.activeRun
    require(run == null || run.actions.none { it.status is ActionStatus.Started }) {
      "archive precondition violated: an unresolved Started action remains " +
        "(actionId=${run?.actions?.first { it.status is ActionStatus.Started }?.actionId}); " +
        "call normaliseInterrupted first"
    }
    return if (run == null) {
      state.copy(lastRun = summary)
    } else {
      state.copy(
        activeRun = null,
        completedActions = state.completedActions + run.actions,
        cumulativeUsage = sumUsage(state.cumulativeUsage, summary.usage),
        lastRun = summary,
      )
    }
  }

  /**
   * Converts an `AWAITING_CONFIRMATION` pause into an archivable `Rejected(INTERRUPTED)` record
   * with a paired transcript `ToolResult`, for use ONLY by a terminal archival path
   * ([TurnEngine.persistFinalOrFail]) - every other exit (reopen, cancellation, host failure) must
   * leave the pause alone so `resume()` remains usable, which is exactly why [normaliseInterrupted]
   * itself early-returns unchanged for this phase. Not applied to [RunPhase.RECOVERY_REQUIRED]: an
   * unresolved WRITE's real outcome is genuinely unknown and must never be fabricated - archiving
   * it (e.g. via `recover(Abort)`) keeps the record `Uncertain` as-is, a barrier a host resolves
   * later via `reconcile()`. A no-op if there is no active run, the run isn't paused on a
   * confirmation, or (defensively) the pending action's record is missing.
   */
  fun archivePausedConfirmation(state: SessionState, reason: String): SessionState {
    val run = state.activeRun ?: return state
    if (run.phase != RunPhase.AWAITING_CONFIRMATION) return state
    val pending = run.pendingConfirmation ?: return state
    val record = run.actions.firstOrNull { it.key == pending.actionKey } ?: return state
    val rejected = record.copy(status = ActionStatus.Rejected(ErrorCodes.INTERRUPTED, reason))
    return state.copy(
      activeRun =
        run.copy(actions = replaceAction(run.actions, rejected), pendingConfirmation = null),
      transcript =
        state.transcript + interruptedToolResult(record.actionId, record.toolName, reason),
    )
  }

  /**
   * The dedupe decision for a WRITE tool call with idempotency key [key]: [records] is searched for
   * a matching prior attempt, excluding only the current action's own `Validated` record in the
   * active run (identified by its runtime-owned durable [currentActionKey], never the model call
   * id - a `Validated` status only ever belongs to the live active run, never to an archived one).
   * Model call ids never participate: a historical record sharing the current action's provider id
   * (e.g. a reused call id in a later run) still counts, since its `key` can never equal
   * [currentActionKey].
   *
   * Priority: any matching record with status `Started`/`Uncertain` is an unresolved
   * barrier - [DedupeDecision.Blocked]. Otherwise, a matching `committed` `Completed` record is
   * reused - [DedupeDecision.Reuse]. Otherwise (only non-committed `Completed(Failure)`,
   * `Rejected`, or `Cancelled` matches, or none at all) - [DedupeDecision.Execute].
   */
  fun dedupeDecision(
    records: List<ActionRecord>,
    key: String,
    currentActionKey: ActionKey,
  ): DedupeDecision {
    val matches = records.filter {
      it.idempotencyKey == key &&
        !(it.status is ActionStatus.Validated && it.key == currentActionKey)
    }
    val blocking = matches.firstOrNull {
      it.status is ActionStatus.Started || it.status is ActionStatus.Uncertain
    }
    if (blocking != null) return DedupeDecision.Blocked(blocking)
    val committed = matches.firstOrNull { it.status is ActionStatus.Completed && it.committed }
    if (committed != null) {
      return DedupeDecision.Reuse(
        (committed.status as ActionStatus.Completed).outcome,
        committed.actionId,
      )
    }
    return DedupeDecision.Execute
  }
}

private fun rejectInterrupted(
  state: SessionState,
  run: RunState,
  record: ActionRecord,
  reason: String,
): SessionState =
  state.copy(
    activeRun = run.copy(actions = replaceAction(run.actions, rejectedInterrupted(record, reason))),
    transcript =
      state.transcript +
        RunStateTransitions.interruptedToolResult(record.actionId, record.toolName, reason),
  )

private fun rejectedInterrupted(record: ActionRecord, reason: String): ActionRecord =
  record.copy(status = ActionStatus.Rejected(ErrorCodes.INTERRUPTED, reason))

private fun replaceAction(actions: List<ActionRecord>, record: ActionRecord): List<ActionRecord> {
  // Matched by the runtime-owned durable key, never the (reusable-across-runs) provider actionId
  // (R-42).
  val index = actions.indexOfFirst { it.key == record.key }
  return if (index >= 0) actions.toMutableList().also { it[index] = record } else actions + record
}

private fun sumUsage(a: BudgetUsage, b: BudgetUsage): BudgetUsage =
  BudgetUsage(
    a.turns + b.turns,
    a.toolCalls + b.toolCalls,
    a.repairs + b.repairs,
    a.elapsedMillis + b.elapsedMillis,
  )

/**
 * Reopen-normalisation for a dangling active run left behind by a crash or store failure: applies
 * [RunStateTransitions.normaliseInterrupted] and archives unless the run now requires recovery.
 * Paused phases ([RunPhase.AWAITING_CONFIRMATION], [RunPhase.RECOVERY_REQUIRED]) are left
 * untouched - a host resolves them explicitly via `resume()`/`recover()`.
 */
internal fun normaliseReopenedState(state: SessionState, finishedAtMillis: Long): SessionState {
  val run = state.activeRun ?: return state
  if (run.phase == RunPhase.AWAITING_CONFIRMATION || run.phase == RunPhase.RECOVERY_REQUIRED) {
    return state
  }
  val normalised =
    RunStateTransitions.normaliseInterrupted(state, "session reopened before run completed")
  val normalisedRun = normalised.activeRun
  return if (normalisedRun != null && normalisedRun.phase == RunPhase.RECOVERY_REQUIRED) {
    normalised
  } else {
    RunStateTransitions.archive(
      normalised,
      RunSummary(
        runId = run.runId,
        outcome = RunOutcome.CANCELLED,
        message = "session reopened before run completed",
        usage = run.usage,
        finishedAtMillis = finishedAtMillis,
      ),
    )
  }
}
