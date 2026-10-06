package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.tool.canonicalString
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.Job

/**
 * What a run tells its consumer while it is running (spec §2.3).
 *
 * [EventKind.RUN_FINISHED] is never emitted by core: it is **synthesised** by [RunHandle.nextEvent]
 * once the run's terminal outcome is known, and it is the only kind that carries an
 * [Event.outcome]. Everything else is one core `RunEvent`.
 */
public enum class EventKind {
  RUN_STARTED,
  TURN_STARTED,
  TEXT_DELTA,
  ASSISTANT_MESSAGE,
  REPAIR_REQUESTED,
  ACTION_REJECTED,
  ACTION_VALIDATED,
  CONFIRMATION_REQUIRED,
  ACTION_STARTED,
  ACTION_DEDUPLICATED,
  ACTION_COMPLETED,
  RUN_FINISHED,
}

/**
 * One event of one run. Every field but [kind] is optional: each kind fills exactly the fields it
 * has, listed with [EventKind].
 *
 * [runId] is null only on a synthesised [EventKind.RUN_FINISHED] whose outcome carries no run id
 * either — a run cancelled or refused before core assigned one (spec §2.2). Every event core
 * emitted has one.
 *
 * [reason] carries the kind's one free-text field: the allowed tool names (comma separated) for
 * [EventKind.TURN_STARTED], the repair reason, the rejection's `code: message`, the confirmation
 * prompt, which action a duplicate was folded into, and — for [EventKind.ASSISTANT_MESSAGE] — how
 * many tool calls the accepted message carried, as a decimal count. Grading reads that count from
 * core rather than inferring it from what followed (R-207).
 */
public class Event(
  public val kind: EventKind,
  public val runId: String?,
  public val text: String?,
  public val toolName: String?,
  public val actionId: String?,
  public val actionKey: String?,
  public val argumentsJson: String?,
  public val reason: String?,
  public val resultJson: String?,
  public val outcome: RunOutcome?,
)

/**
 * The push form of event delivery (spec §2.3). A run started with a sink is a **push** run: one
 * drain coroutine calls [onEvent] with one event at a time and waits for it to return, so a slow
 * callback applies backpressure to the run exactly as a slow puller does.
 *
 * A run is either push (a sink was given) or pull ([RunHandle.nextEvent]), never both: on a push
 * run `nextEvent()` returns only the synthesised [EventKind.RUN_FINISHED].
 *
 * [onEvent] never receives [EventKind.RUN_FINISHED]; the terminal outcome comes from
 * [RunHandle.await]. A sink that throws is detached after the first throw — the run continues and
 * `RunOutcome.hostCallbackFailure` names the exception.
 */
public interface EventSink {
  public fun onEvent(event: Event)
}

/**
 * A host's view of the authoritative session state (spec §2.3). [onSnapshot] receives the current
 * value on subscription and then every change, conflated: a slow observer sees the latest state,
 * never a backlog. The initial value is null until the session has been opened or run once.
 *
 * [onCompleted] is called exactly once, when the subscription ends — by [Subscription.cancel], by
 * `SessionHandle.close()`, because [onSnapshot] threw (a throwing observer is detached), or at once
 * when the subscription was refused because the session was already closing (R-112); a refused
 * subscription delivers no snapshot.
 */
public interface SnapshotObserver {
  public fun onSnapshot(snapshot: SessionSnapshot?)

  public fun onCompleted()
}

/** A snapshot subscription, owned by the caller. [cancel] is idempotent. */
@OptIn(ExperimentalAtomicApi::class)
public class Subscription internal constructor() {
  private val job = AtomicReference<Job?>(null)

  internal fun attach(value: Job) {
    job.store(value)
  }

  public fun cancel() {
    job.load()?.cancel()
  }
}

/** Buffer capacity of one run's event channel, in events (spec §2.3). */
internal const val EVENT_BUFFER: Int = 64

/**
 * Core → facade for every `RunEvent` subclass but `RunFinished`, which never travels as an event:
 * the terminal outcome lives in the handle's deferred and `RUN_FINISHED` is synthesised from it.
 */
internal fun RunEvent.toFacade(): Event? =
  when (this) {
    is RunEvent.RunStarted -> event(EventKind.RUN_STARTED, runId.value)
    is RunEvent.TurnStarted ->
      event(EventKind.TURN_STARTED, runId.value, reason = allowedTools.joinToString(","))
    is RunEvent.TextDelta -> event(EventKind.TEXT_DELTA, runId.value, text = text)
    is RunEvent.AssistantMessage ->
      event(
        EventKind.ASSISTANT_MESSAGE,
        runId.value,
        text = message.text,
        reason = message.actions.size.toString(),
      )
    is RunEvent.RepairRequested -> event(EventKind.REPAIR_REQUESTED, runId.value, reason = reason)
    is RunEvent.ActionRejected ->
      event(
        EventKind.ACTION_REJECTED,
        runId.value,
        toolName = toolName,
        actionId = actionId.value,
        actionKey = actionKey.value,
        // The facade's event has one free-text field and core's rejection has two; the code is
        // the part a host branches on, so it leads.
        reason = "$code: $message",
      )
    is RunEvent.ActionValidated ->
      event(
        EventKind.ACTION_VALIDATED,
        runId.value,
        toolName = action.toolName,
        actionId = action.actionId.value,
        actionKey = actionKey.value,
        argumentsJson = action.arguments.canonicalString(),
      )
    is RunEvent.ConfirmationRequired ->
      event(
        EventKind.CONFIRMATION_REQUIRED,
        runId.value,
        toolName = pending.toolName,
        actionId = pending.actionId.value,
        actionKey = pending.actionKey.value,
        argumentsJson = pending.arguments.canonicalString(),
        reason = pending.prompt,
      )
    is RunEvent.ActionStarted ->
      event(
        EventKind.ACTION_STARTED,
        runId.value,
        toolName = toolName,
        actionId = actionId.value,
        actionKey = actionKey.value,
      )
    is RunEvent.ActionDeduplicated ->
      event(
        EventKind.ACTION_DEDUPLICATED,
        runId.value,
        actionId = actionId.value,
        actionKey = actionKey.value,
        reason = "duplicate of action ${originalActionId.value}",
      )
    is RunEvent.ActionCompleted ->
      event(
        EventKind.ACTION_COMPLETED,
        runId.value,
        actionId = actionId.value,
        actionKey = actionKey.value,
        resultJson = PizcoJson.encodeToString(ToolOutcome.serializer(), outcome),
      )
    is RunEvent.RunFinished -> null
  }

/** The synthesised terminal event; the only one that carries an outcome. */
internal fun finishedEvent(outcome: RunOutcome): Event =
  event(EventKind.RUN_FINISHED, outcome.runId, outcome = outcome)

/** Named-argument builder so each branch above lists exactly the fields its kind carries. */
private fun event(
  kind: EventKind,
  runId: String?,
  text: String? = null,
  toolName: String? = null,
  actionId: String? = null,
  actionKey: String? = null,
  argumentsJson: String? = null,
  reason: String? = null,
  resultJson: String? = null,
  outcome: RunOutcome? = null,
): Event =
  Event(
    kind = kind,
    runId = runId,
    text = text,
    toolName = toolName,
    actionId = actionId,
    actionKey = actionKey,
    argumentsJson = argumentsJson,
    reason = reason,
    resultJson = resultJson,
    outcome = outcome,
  )
