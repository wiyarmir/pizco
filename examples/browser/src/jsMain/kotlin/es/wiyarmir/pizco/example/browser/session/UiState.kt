package es.wiyarmir.pizco.example.browser.session

import es.wiyarmir.pizco.ActionKey

data class UiState(
  val phase: String = "idle",
  val detail: String = "",
  val revision: Long? = null,
  val streamed: String = "",
  val ledgerSize: Int = 0,
  val planRevision: Int? = null,
  val busyRefusals: Int = 0,
  val pendingActionKey: ActionKey? = null,
  /**
   * "recover" (active run, `Session.recover`), "reconcile" (archived record, `Session.reconcile`)
   * or "confirm".
   */
  val pendingKind: String? = null,
  val pendingQuestion: String? = null,
  val lastResultCode: String? = null,
  /**
   * Published to `data-ready`; "checkpointed" after open, "committed" from the afterCommit gate.
   */
  val ready: String? = null,
)

enum class Admission {
  Started,
  Busy,
}
