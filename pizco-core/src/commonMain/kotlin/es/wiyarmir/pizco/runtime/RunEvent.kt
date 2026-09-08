package es.wiyarmir.pizco.runtime

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.policy.ValidatedAction
import es.wiyarmir.pizco.session.PendingConfirmation

public sealed interface RunEvent {
  public val runId: RunId

  public data class RunStarted(override val runId: RunId) : RunEvent

  public data class TurnStarted(
    override val runId: RunId,
    val turn: Int,
    val allowedTools: Set<String>,
  ) : RunEvent

  public data class TextDelta(override val runId: RunId, val text: String) : RunEvent

  public data class AssistantMessage(override val runId: RunId, val message: Message.Assistant) :
    RunEvent

  public data class RepairRequested(override val runId: RunId, val reason: String) : RunEvent

  public data class ActionRejected(
    override val runId: RunId,
    val actionId: ActionId,
    val toolName: String,
    val code: String,
    val message: String,
    val actionKey: ActionKey,
  ) : RunEvent

  public data class ActionValidated(
    override val runId: RunId,
    val action: ValidatedAction,
    val actionKey: ActionKey,
  ) : RunEvent

  public data class ConfirmationRequired(
    override val runId: RunId,
    val pending: PendingConfirmation,
  ) : RunEvent

  public data class ActionStarted(
    override val runId: RunId,
    val actionId: ActionId,
    val toolName: String,
    val actionKey: ActionKey,
  ) : RunEvent

  public data class ActionDeduplicated(
    override val runId: RunId,
    val actionId: ActionId,
    val originalActionId: ActionId,
    val actionKey: ActionKey,
  ) : RunEvent

  public data class ActionCompleted(
    override val runId: RunId,
    val actionId: ActionId,
    val outcome: ToolOutcome,
    val actionKey: ActionKey,
  ) : RunEvent

  public data class RunFinished(override val runId: RunId, val result: RunResult) : RunEvent
}

/**
 * Invoked inline on the run's coroutine; a slow sink applies backpressure to the run. Hosts wanting
 * coalescing wrap it themselves.
 */
public fun interface EventSink {
  public suspend fun emit(event: RunEvent)
}
