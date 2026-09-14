package es.wiyarmir.pizco.example.session

import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.example.domain.Item
import es.wiyarmir.pizco.session.RunOutcome

/**
 * Everything [es.wiyarmir.pizco.example.ui.SessionScreen] draws, derived from three sources: the
 * repository's snapshot, the session's [es.wiyarmir.pizco.runtime.SessionSnapshot], and the owner's
 * own [Phase]. Nothing here is authoritative — the ViewModel never edits a field of this class, it
 * recomputes the whole value.
 */
data class SessionUiState(
  val streamedText: String = "",
  val items: List<Item> = emptyList(),
  val ledgerSize: Int = 0,
  val phase: Phase = Phase.Idle,
  val revision: Long? = null,
  val lastRun: RunSummaryView? = null,
  /**
   * How many operations this owner refused because one was already running. The spec's "Busy UI
   * state": a refusal never disturbs [phase], because the operation that holds the slot is still
   * running and the screen must keep offering Cancel for it.
   */
  val busyRefusals: Int = 0,
  /** The most recent refusal, or null if none. Refusals are reported here, never as a [Phase]. */
  val lastRefusal: String? = null,
  /**
   * The identity of the adapter the session is running over — `no-model` until a base URL and a
   * model are configured, `openai-chat:<model>@<baseUrl>` afterwards. It changes only through
   * [SessionOwner.applySettings], so it is how the screen shows that saved settings took effect.
   */
  val adapterIdentity: String = "",
)

/**
 * The last archived run, flattened out of [es.wiyarmir.pizco.session.RunSummary] for the screen.
 */
data class RunSummaryView(
  val runId: RunId,
  val outcome: RunOutcome,
  val failureCode: String?,
  val message: String?,
)

sealed interface Phase {
  data object Idle : Phase

  /** [runId] is null between admission and the run's first event. */
  data class Running(val runId: RunId?) : Phase

  data class AwaitingConfirmation(
    val prompt: String,
    val actionKey: ActionKey,
    val toolName: String,
    val quantity: Int?,
  ) : Phase

  data class RecoveryRequired(val actionKey: ActionKey, val toolName: String) : Phase

  data class Failed(val code: String, val message: String) : Phase

  /** The owner was cleared; no further operation will be admitted. */
  data object Closed : Phase
}
