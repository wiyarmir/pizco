package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.testing.LedgerFault

/** Spec §4.2: every required event must be observed at least once across one test-owned run. */
class Coverage {
  private val counts = HashMap<String, Int>()

  private fun hit(key: String) {
    counts[key] = (counts[key] ?: 0) + 1
  }

  /** Called right after `h.execute` for [rec]; refused operations leave the model unadvanced. */
  fun record(h: Harness, rec: StepRecord) {
    hit("dedupe=${h.model.dedupe}")
    val p = rec.prediction
    val o = rec.observations
    val legal = p.refusal == null
    when (val op = rec.op) {
      is Operation.Approve ->
        if (legal) {
          // The approved write is the turn just before the continuation's first index.
          val approved = p.turnOutcomes[p.startIndex - 1] as? TurnOutcome.Entry
          if (approved != null && (approved.entry.op to approved.entry.ordinal) in o.entries)
            hit("approve-entered")
        } else decisionRefused(p)
      is Operation.Reject -> if (legal) hit("reject") else decisionRefused(p)
      is Operation.Recover ->
        if (legal) hit("recover-${op.resolution}")
        else if (p.phaseAfter == Phase.RECOVERY_REQUIRED) hit("illegal-recover-stale")
        else hit("illegal-recover-nothing-pending")
      is Operation.Reconcile ->
        if (legal) hit("reconcile-${op.resolution}") else reconcileRefused(h, rec, op)
      is Operation.CancelRun ->
        when {
          !legal -> hit("illegal-send-while-paused")
          rec.result is Outcome.Cancelled -> {
            hit("cancel-${op.barrier}")
            when (op.overlap) {
              null -> {}
              is Operation.Reconcile -> hit("illegal-overlap-reconcile-busy")
              else -> hit("illegal-overlap-busy")
            }
          }
        }
      Operation.Reopen -> {
        // A reopen after a cancel is the §2.4 oracle's reopen, not one of the three rows; the
        // rows are judged on the phase the model held before this reopen (its prediction).
        val prev = h.trace.getOrNull(rec.step - 2)?.op
        if (prev !is Operation.CancelRun)
          when (p.phaseAfter) {
            Phase.AWAITING_CONFIRMATION -> hit("reopen-awaiting-confirmation")
            Phase.RECOVERY_REQUIRED -> hit("reopen-recovery-required")
            Phase.IDLE -> if (h.model.unresolvedSteps().isNotEmpty()) hit("reopen-idle-unresolved")
            Phase.HELD -> {}
          }
      }
      is Operation.Send -> if (!legal) hit("illegal-send-while-paused")
    }
    for ((op, ord) in o.ledgerFaultsFired) {
      val entry = p.entries.firstOrNull { it.op == op && it.ordinal == ord } ?: continue
      val fault = entry.fault as? Fault.Ledger ?: continue
      hit("fault-${fault.fault}")
    }
    if (o.storeRefusalsFired > 0) hit("fault-STORE_REFUSAL")
    // A cancelled run is judged by the §2.4 oracle, not against its prediction's refusals/reuses.
    if (legal && rec.op !is Operation.CancelRun) {
      if ("unresolved_write" in p.refusedCodes) hit("refused-unresolved-write")
      if (p.reused.isNotEmpty()) hit("dedupe-reuse")
    }
  }

  /** Spec §1.5: a decision while nothing is pending, or a stale one while a confirmation is. */
  private fun decisionRefused(p: Prediction) {
    if (p.phaseAfter == Phase.AWAITING_CONFIRMATION) hit("illegal-decision-stale")
    else hit("illegal-decision-nothing-pending")
  }

  /** Spec §1.5 reconcile families, told apart by where the target's record sits. */
  private fun reconcileRefused(h: Harness, rec: StepRecord, op: Operation.Reconcile) {
    when (rec.prediction.refusal) {
      Refusal.RECONCILE_NOT_FOUND -> hit("illegal-reconcile-unknown")
      Refusal.RECONCILE_NOT_UNRESOLVED -> {
        val key = h.model.keyOf(op.target) ?: return
        val state = rec.snapshotAfter?.state ?: return
        when {
          state.activeRun?.actions?.any { it.key == key } == true -> hit("illegal-reconcile-active")
          state.completedActions.any {
            it.key == key &&
              (it.status is ActionStatus.Completed ||
                it.status is ActionStatus.Rejected ||
                it.status is ActionStatus.Cancelled)
          } -> hit("illegal-reconcile-resolved")
        }
      }
      else -> {}
    }
  }

  fun missing(): List<String> = REQUIRED.filter { (counts[it] ?: 0) == 0 }

  companion object {
    val REQUIRED: List<String> =
      listOf("dedupe=true", "dedupe=false", "approve-entered", "reject") +
        LedgerFault.entries.map { "fault-$it" } +
        listOf("fault-STORE_REFUSAL") +
        Resolution.entries.map { "recover-$it" } +
        listOf(
          "reconcile-SUCCEEDED",
          "reconcile-DID_NOT_HAPPEN",
          "refused-unresolved-write",
          "dedupe-reuse",
        ) +
        BarrierPoint.entries.map { "cancel-$it" } +
        listOf(
          "reopen-awaiting-confirmation",
          "reopen-recovery-required",
          "reopen-idle-unresolved",
        ) +
        listOf(
          "illegal-decision-nothing-pending",
          "illegal-decision-stale",
          "illegal-recover-nothing-pending",
          "illegal-recover-stale",
          "illegal-send-while-paused",
          "illegal-overlap-busy",
          "illegal-overlap-reconcile-busy",
          "illegal-reconcile-unknown",
          "illegal-reconcile-resolved",
          "illegal-reconcile-active",
        )
  }
}
