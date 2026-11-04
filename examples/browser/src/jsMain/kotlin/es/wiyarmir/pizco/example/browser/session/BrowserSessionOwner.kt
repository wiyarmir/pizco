package es.wiyarmir.pizco.example.browser.session

import arrow.core.Either
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.examples.dinner.DinnerInstructions
import es.wiyarmir.pizco.examples.dinner.DinnerService
import es.wiyarmir.pizco.examples.dinner.DinnerTools
import es.wiyarmir.pizco.examples.dinner.PlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.SavedPlan
import es.wiyarmir.pizco.examples.dinner.ToolDecorator
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.RunOutcome
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import kotlin.js.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One admitted operation at a time (spec §3). The slot is a plain field: the browser's event loop
 * is single-threaded, so the check-and-set below cannot interleave with another admission.
 * Cancellation is cooperative — [cancel] joins the job and the slot stays occupied until it
 * terminates; no deadline is claimed. Recreation replaces only the [Session].
 */
class BrowserSessionOwner(
  private val scope: CoroutineScope,
  private val store: SessionStore,
  private val repository: PlanRepository,
  private val adapter: ModelAdapter,
  private val sessionId: SessionId,
  decorator: ToolDecorator,
  private val onState: (UiState) -> Unit,
) {
  private val clock = EpochClock { Date.now().toLong() }
  private val service = DinnerService(RecipeCatalogues.V1, repository)
  private val tools = DinnerTools.registry(service, clock, decorator)

  var state: UiState = UiState()
    private set

  var session: Session = newSession()
    private set

  private var active: Job? = null

  private var opening: Job? = null

  private fun newSession() =
    Session(
      sessionId,
      SessionConfig(
        adapter = adapter,
        tools = tools,
        instructions = DinnerInstructions.SYSTEM,
        store = store,
        epochClock = clock,
      ),
    )

  private fun publish(transform: UiState.() -> UiState) {
    state = state.transform()
    onState(state)
  }

  private val sink = EventSink { event ->
    when (event) {
      is RunEvent.TextDelta -> publish { copy(streamed = streamed + event.text) }
      else -> {}
    }
  }

  /**
   * The first open; not admitted (it would refuse the first send), but every operation joins it.
   */
  fun open(): Job {
    publish { copy(phase = "opening") }
    val job = scope.launch { openSession() }
    opening = job
    return job
  }

  /**
   * What a reopened state is waiting for. An active run in RECOVERY_REQUIRED is resolved with
   * [Session.recover]; an active run awaiting confirmation keeps that phase; an unresolved WRITE
   * archived in `completedActions` (a run that already finished) is resolved with
   * [Session.reconcile]. The three are different APIs and are never conflated.
   */
  private sealed interface Pending {
    val key: ActionKey
    val record: ActionRecord?
    val kind: String

    data class Recover(override val key: ActionKey, override val record: ActionRecord?) : Pending {
      override val kind: String
        get() = "recover"
    }

    data class Confirm(override val key: ActionKey) : Pending {
      override val record: ActionRecord?
        get() = null

      override val kind: String
        get() = "confirm"
    }

    data class Reconcile(override val key: ActionKey, override val record: ActionRecord) : Pending {
      override val kind: String
        get() = "reconcile"
    }
  }

  private fun pendingOf(state: SessionState): Pending? {
    val run = state.activeRun
    if (run != null) {
      when (run.phase) {
        RunPhase.RECOVERY_REQUIRED ->
          run.recoveryActionKey?.let { key ->
            return Pending.Recover(key, run.actions.lastOrNull { it.key == key })
          }
        RunPhase.AWAITING_CONFIRMATION ->
          run.pendingConfirmation?.let {
            return Pending.Confirm(it.actionKey)
          }
        else -> {}
      }
    }
    state.completedActions
      .lastOrNull { it.status is ActionStatus.Started || it.status is ActionStatus.Uncertain }
      ?.let {
        return Pending.Reconcile(it.key, it)
      }
    return null
  }

  /**
   * The question an unanswered run asked. Core keeps no active run for it: the run is archived with
   * outcome AWAITING_INPUT and the question as its summary message, and the next send starts a new
   * run, so the archived summary is the question still waiting while no run is active.
   */
  private fun questionOf(state: SessionState): String? {
    val last = state.lastRun
    return if (state.activeRun == null && last?.outcome == RunOutcome.AWAITING_INPUT) {
      last.message.orEmpty()
    } else {
      null
    }
  }

  private fun phaseOf(pending: Pending?): String =
    when (pending) {
      null -> "idle"
      is Pending.Recover -> "recovery_required"
      is Pending.Confirm -> "awaiting_confirmation"
      is Pending.Reconcile -> "reconcile_required"
    }

  private suspend fun openSession() {
    when (val opened = session.open()) {
      is Either.Left ->
        publish {
          copy(phase = "failed", detail = "store: ${opened.value}", lastResultCode = "store_error")
        }
      is Either.Right -> {
        val snapshot = opened.value
        val pending = pendingOf(snapshot.state)
        val question = if (pending == null) questionOf(snapshot.state) else null
        refreshDomainOrWarn("on open")
        publish {
          copy(
            phase = if (question != null) "awaiting_input" else phaseOf(pending),
            revision = snapshot.revision,
            pendingActionKey = pending?.key,
            pendingKind = pending?.kind,
            pendingQuestion = question,
            ready = "checkpointed",
          )
        }
      }
    }
  }

  private suspend fun refreshDomain() {
    val ledger = repository.ledger()
    val plan = repository.get(PLAN_ID)
    publish { copy(ledgerSize = ledger.size, planRevision = plan?.revision) }
  }

  /**
   * Best-effort: the domain counters are informational, so a repository failure here (the IndexedDB
   * connection closed under the page, say) is logged and the caller still publishes the phase it
   * owes.
   */
  private suspend fun refreshDomainOrWarn(where: String) {
    try {
      refreshDomain()
    } catch (e: Throwable) {
      if (e is CancellationException) throw e
      console.warn("domain refresh $where failed: $e")
    }
  }

  fun send(text: String): Admission = admit { session.send(text, sink) }

  fun answer(text: String): Admission = admit { session.send(text, sink) }

  /** Only a pending confirmation is answered; a recovery or reconcile key is never resumed. */
  fun approve(): Admission {
    if (state.pendingKind != "confirm") return Admission.Busy
    val key = state.pendingActionKey ?: return Admission.Busy
    return admit { session.resume(ConfirmationDecision.Approve(key), sink) }
  }

  fun reject(): Admission {
    if (state.pendingKind != "confirm") return Admission.Busy
    val key = state.pendingActionKey ?: return Admission.Busy
    return admit { session.resume(ConfirmationDecision.Reject(key), sink) }
  }

  /**
   * Resolves the pending WRITE from durable evidence: the ledger entry under the record's
   * idempotency key proves the commit; its absence proves nothing happened. An active run is
   * resolved with [Session.recover] and continues; an archived record is resolved with
   * [Session.reconcile], which touches no transcript and starts no run. A recovery whose action
   * record is missing has no idempotency key to look up, so there is no evidence either way: it is
   * refused as `recovery_record_missing` and core is not touched.
   */
  fun recoverFromLedger(): Admission {
    val current = session.snapshots.value?.state ?: return Admission.Busy
    val pending = pendingOf(current) ?: return Admission.Busy
    if (pending is Pending.Recover && pending.record == null) {
      publish {
        copy(
          phase = "failed",
          detail = "no action record for ${pending.key.value}",
          lastResultCode = "recovery_record_missing",
        )
      }
      return Admission.Busy
    }
    suspend fun resolution(): RecoveryResolution {
      val record = checkNotNull(pending.record)
      val entry = repository.ledger().firstOrNull { it.idempotencyKey == record.idempotencyKey }
      return if (entry != null) {
        RecoveryResolution.Succeeded(
          PizcoJson.encodeToJsonElement(
            SavedPlan.serializer(),
            SavedPlan(entry.planId, entry.revision, entry.recipeIds.size),
          )
        )
      } else {
        RecoveryResolution.DidNotHappen("no ledger entry for ${record.idempotencyKey}")
      }
    }
    return when (pending) {
      is Pending.Recover -> admit { session.recover(pending.key, resolution(), sink) }
      is Pending.Reconcile ->
        admitUnit {
          when (val r = session.reconcile(pending.key, resolution())) {
            is Either.Left ->
              publish {
                copy(
                  phase = "failed",
                  detail = "reconcile: ${r.value}",
                  lastResultCode = "reconcile_failed",
                )
              }
            is Either.Right -> {
              refreshDomainOrWarn("after reconcile")
              publish {
                copy(
                  phase = "idle",
                  revision = r.value.revision,
                  pendingActionKey = null,
                  pendingKind = null,
                )
              }
            }
          }
        }
      is Pending.Confirm -> Admission.Busy
    }
  }

  fun recreate(): Admission = admitUnit {
    session = newSession()
    publish {
      copy(streamed = "", pendingActionKey = null, pendingKind = null, pendingQuestion = null)
    }
    openSession()
  }

  /**
   * Cancels the admitted operation and joins it; the slot is released only when the job has
   * terminated. An operation that is not a run (recreate, reconcile) has no cancellation handler of
   * its own, so its terminal phase is published here once the join returns.
   */
  suspend fun cancel() {
    val job = active ?: return
    publish { copy(phase = "cancelling") }
    job.cancelAndJoin()
    if (state.phase == "cancelling") publish { copy(phase = "cancelled") }
  }

  /** Unload (spec §3): the page is going away, so nothing waits for the job. */
  fun cancelWithoutJoin() {
    active?.cancel()
  }

  private fun admit(block: suspend () -> RunResult): Admission = admitUnit { runOperation(block) }

  private fun admitUnit(block: suspend () -> Unit): Admission {
    if (active != null) {
      publish { copy(busyRefusals = busyRefusals + 1) }
      return Admission.Busy
    }
    val job =
      scope.launch(start = CoroutineStart.LAZY) {
        opening?.join()
        block()
      }
    active = job
    job.invokeOnCompletion { if (active === job) active = null }
    job.start()
    return Admission.Started
  }

  private suspend fun runOperation(block: suspend () -> RunResult) {
    publish {
      copy(phase = "running", streamed = "", lastResultCode = null, pendingQuestion = null)
    }
    val result =
      try {
        block()
      } catch (e: CancellationException) {
        // Termination is published first and without suspending: the coroutine is already
        // cancelled, so any suspension here (an IndexedDB read included) throws again and would
        // leave the UI at "cancelling". The domain refresh is best-effort under NonCancellable.
        val snapshot = session.snapshots.value
        val pending = snapshot?.state?.let(::pendingOf)
        publish {
          copy(
            phase = "cancelled",
            revision = snapshot?.revision ?: revision,
            pendingActionKey = pending?.key,
            pendingKind = pending?.kind,
            lastResultCode = "cancelled",
          )
        }
        withContext(NonCancellable) { refreshDomainOrWarn("after cancellation") }
        throw e
      } catch (e: Throwable) {
        // Core reports host failures as RunResult.Failed; anything still escaping is reported
        // the same way instead of leaving the phase at "running".
        publish {
          copy(
            phase = "failed",
            detail = e.message ?: "$e",
            lastResultCode = FailureCodes.HOST_ERROR,
          )
        }
        return
      }
    refreshDomainOrWarn("after the run")
    val revision = session.snapshots.value?.revision
    publish {
      when (result) {
        is RunResult.Completed ->
          copy(
            phase = "completed",
            detail = result.text,
            revision = revision,
            lastResultCode = "completed",
            pendingActionKey = null,
            pendingKind = null,
          )
        is RunResult.AwaitingInput ->
          copy(
            phase = "awaiting_input",
            pendingQuestion = result.question,
            revision = revision,
            lastResultCode = "awaiting_input",
          )
        is RunResult.AwaitingConfirmation ->
          copy(
            phase = "awaiting_confirmation",
            pendingActionKey = result.pending.actionKey,
            pendingKind = "confirm",
            revision = revision,
            lastResultCode = "awaiting_confirmation",
          )
        is RunResult.RecoveryRequired ->
          copy(
            phase = "recovery_required",
            pendingActionKey = result.action.key,
            pendingKind = "recover",
            revision = revision,
            lastResultCode = "recovery_required",
          )
        is RunResult.Exhausted ->
          copy(
            phase = "failed",
            detail = "exhausted: ${result.limit}",
            revision = revision,
            lastResultCode = "exhausted",
          )
        is RunResult.Failed ->
          copy(
            phase = "failed",
            detail = result.failure.message,
            revision = revision,
            lastResultCode = result.failure.code,
          )
        is RunResult.Busy ->
          copy(
            phase = "failed",
            detail = "another run owns the session",
            revision = revision,
            lastResultCode = "busy",
          )
      }
    }
  }

  private companion object {
    const val PLAN_ID = "week-1"
  }
}
