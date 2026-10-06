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
  /**
   * The streamed transcript of the current operation: its
   * [es.wiyarmir.pizco.runtime.RunEvent.TextDelta]s, in order.
   */
  val streamedText: String = "",
  /**
   * The message the operation's terminal result carried — the answer of a `Completed` run, the
   * question of an `AwaitingInput` one — or null while it runs and for a result that says nothing.
   * It is kept apart from [streamedText] because a run streams a preamble and *then* asks (R-149);
   * [displayAnswer] is the rule the screen draws them by.
   */
  val terminalText: String? = null,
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
   * The code of the last [es.wiyarmir.pizco.runtime.RunResult] **core** returned to this owner —
   * `completed`, `awaiting_input`, `awaiting_confirmation`, `recovery_required`, `exhausted`,
   * `busy`, or a `Failed` result's own failure code. Null before the first operation and while one
   * runs.
   *
   * It is kept apart from [phase] because the two answer different questions: the phase is the
   * state the session is *in*, and this is what the last call *returned*. A `send` refused with
   * `invalid_resume` while a run is paused at a recovery barrier is exactly that case — core
   * refused before generating and the barrier is untouched, so the phase stays the barrier and the
   * refusal shows up here (design §5 step 5).
   */
  val lastResultCode: String? = null,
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

/**
 * The terminal message to draw as the answer block, or null when there is nothing to draw beside
 * the streamed transcript.
 *
 * A run that streamed its whole answer ends with a terminal text equal to the accumulation, and
 * showing both would print it twice; anything else — a question after a streamed preamble, a final
 * answer the model did not stream, a run that streamed nothing at all — is a message the streamed
 * node cannot show, so the answer block carries it.
 */
fun displayAnswer(streamed: String, terminal: String?): String? =
  if (terminal.isNullOrEmpty() || terminal == streamed) null else terminal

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

  /**
   * The run ended by asking the user something: core's `RunResult.AwaitingInput`. The prompt field
   * stays usable and the next [SessionOwner.send] is the answer, which is what core expects.
   */
  data class AwaitingInput(val question: String) : Phase

  /**
   * [operationKey] is the host's own key for the barrier's action — `add_item:<request_id>` — or
   * null when this app cannot key it (R-133 refuses to answer from the ledger in that case). It is
   * carried here so the screen, and the black-box death test reading the screen, can name the
   * operation the ledger answers for and not only the tool.
   */
  data class RecoveryRequired(
    val actionKey: ActionKey,
    val toolName: String,
    val operationKey: String? = null,
  ) : Phase

  data class Failed(val code: String, val message: String) : Phase

  /** The owner was cleared; no further operation will be admitted. */
  data object Closed : Phase
}
