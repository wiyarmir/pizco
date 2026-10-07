package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.testing.LedgerFault

enum class Policy {
  ALLOW,
  DENY,
  CONFIRM,
}

sealed interface Fault {
  data object NoFault : Fault

  data class Ledger(val fault: LedgerFault) : Fault

  /** The first persist after this attempt's successful return is refused. */
  data object StoreRefusal : Fault
}

sealed interface Turn {
  data object Text : Turn

  data object Ask : Turn

  data object Read : Turn

  data class Write(val op: String, val policy: Policy, val fault: Fault) : Turn

  data object ModelError : Turn
}

/** One run's adapter programme. Always ends with Text, Ask or ModelError. */
data class Script(val turns: List<Turn>) {
  init {
    require(turns.isNotEmpty())
    require(
      turns.last() is Turn.Text || turns.last() is Turn.Ask || turns.last() is Turn.ModelError
    )
  }
}

enum class Resolution {
  SUCCEEDED,
  DID_NOT_HAPPEN,
  ABORT,
}

enum class BarrierPoint {
  WRITE_STARTS,
  DOMAIN_COMMITS,
  TOOL_RETURNS,
  PERSIST_BEGINS,
  PERSIST_COMMITS,
  RESULT_DELIVERED,
}

/** How a decision names the thing it targets. Steps are 1-based indices into the sequence. */
sealed interface Binding {
  /** The key captured at [step] (a confirmation, a recovery or an aborted barrier). */
  data class FromStep(val step: Int) : Binding

  /** A key that no record carries. */
  data object Unknown : Binding
}

sealed interface Operation {
  data class Send(val script: Script) : Operation

  data class Approve(val confirmation: Binding) : Operation

  data class Reject(val confirmation: Binding) : Operation

  data class Recover(val recovery: Binding, val resolution: Resolution) : Operation

  data class Reconcile(val target: Binding, val resolution: Resolution) : Operation

  /** [overlap] is an optional illegal call issued while the run is held at the barrier. */
  data class CancelRun(val script: Script, val barrier: BarrierPoint, val overlap: Operation?) :
    Operation

  data object Reopen : Operation
}

data class Sequence(val dedupe: Boolean, val operations: List<Operation>)

fun Sequence.render(): String = buildString {
  appendLine("dedupe = ${if (dedupe) "on" else "off"}")
  operations.forEachIndexed { i, op -> appendLine("${i + 1}. $op") }
}
