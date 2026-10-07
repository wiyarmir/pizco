package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.testing.LedgerFault
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlinx.coroutines.test.runTest

class ChecksTest {
  private fun w(op: String, policy: Policy = Policy.ALLOW, fault: Fault = Fault.NoFault) =
    Turn.Write(op, policy, fault)

  private fun s(vararg t: Turn) = Script(t.toList() + Turn.Text)

  @Test
  fun rejectThenAllowExecutesAgain() = runTest {
    val h =
      runSequence(
        this,
        Sequence(
          dedupe = true,
          listOf(
            Operation.Send(s(w("A", Policy.CONFIRM))),
            Operation.Reject(Binding.FromStep(1)),
            Operation.Send(s(w("A"))),
          ),
        ),
      )
    assertEquals(1, h.ledger.commits.size)
  }

  @Test
  fun dedupeOffAllowsSecondCommitWithDistinctRecords() = runTest {
    val h =
      runSequence(
        this,
        Sequence(
          dedupe = false,
          listOf(
            Operation.Send(s(w("A", fault = Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))),
            Operation.Recover(Binding.FromStep(1), Resolution.SUCCEEDED),
            Operation.Send(s(w("A"))),
          ),
        ),
      )
    assertEquals(2, h.ledger.commits.size)
    assertEquals(2, h.ledger.commits.map { it.actionId }.distinct().size)
  }

  @Test
  fun dedupeOnReusesAfterRecoverSucceeded() = runTest {
    val h =
      runSequence(
        this,
        Sequence(
          dedupe = true,
          listOf(
            Operation.Send(s(w("A", fault = Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))),
            Operation.Recover(Binding.FromStep(1), Resolution.SUCCEEDED),
            Operation.Send(s(w("A"))),
          ),
        ),
      )
    assertEquals(1, h.ledger.entries.size)
  }

  @Test
  fun abortLeavesBarrierAndRepeatIsRefused() = runTest {
    val h =
      runSequence(
        this,
        Sequence(
          dedupe = false,
          listOf(
            Operation.Send(s(w("A", fault = Fault.Ledger(LedgerFault.THROW_BEFORE_COMMIT)))),
            Operation.Recover(Binding.FromStep(1), Resolution.ABORT),
            Operation.Send(s(w("A"))),
            Operation.Reconcile(Binding.FromStep(1), Resolution.DID_NOT_HAPPEN),
            Operation.Send(s(w("A"))),
          ),
        ),
      )
    assertEquals(2, h.ledger.entries.size)
    assertEquals(1, h.ledger.commits.size)
  }

  @Test
  fun reconcileAfterAbortBindsAbortedKey() = runTest {
    val h =
      runSequence(
        this,
        Sequence(
          dedupe = true,
          listOf(
            Operation.Send(s(w("A", Policy.CONFIRM, Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))),
            Operation.Approve(Binding.FromStep(1)),
            Operation.Recover(Binding.FromStep(2), Resolution.ABORT),
            Operation.Reopen,
            Operation.Reconcile(Binding.FromStep(2), Resolution.SUCCEEDED),
          ),
        ),
      )
    assertEquals(AttemptStatus.COMMITTED, h.model.attempts.single { it.op == "A" }.status)
  }

  @Test
  fun cancelBeforeStartedPersistLeavesNoExecution() = runTest {
    runSequence(
      this,
      Sequence(
        dedupe = true,
        listOf(
          Operation.CancelRun(s(w("A")), BarrierPoint.PERSIST_BEGINS, overlap = null),
          Operation.Reopen,
          Operation.Send(s(w("A"))),
        ),
      ),
    )
  }

  /**
   * Review Focus 3 companion: cancelling after the Started checkpoint is durable but before the
   * handler is entered must still be inspected through its record, not skipped as "never entered".
   */
  @Test
  fun cancelAtPersistCommitsInspectsDurableStartedRecord() = runTest {
    val h =
      runSequence(
        this,
        Sequence(
          dedupe = true,
          listOf(
            Operation.CancelRun(s(w("A")), BarrierPoint.PERSIST_COMMITS, overlap = null),
            Operation.Reopen,
          ),
        ),
      )
    val id = assertNotNull(h.actionIdFor(1, "A", 0), "the scripted action id must be recorded")
    val durable = assertNotNull(h.durableState())
    val record =
      (durable.activeRun?.actions.orEmpty() + durable.completedActions).singleOrNull {
        it.actionId == id
      }
    assertNotNull(
      record,
      "the Started record persisted before entry must be found through the scripted id",
    )
    val attempt = h.model.attempts.single { it.step == 1 && it.op == "A" }
    val expected =
      when (val st = record.status) {
        is ActionStatus.Started,
        is ActionStatus.Uncertain -> AttemptStatus.UNRESOLVED
        is ActionStatus.Completed ->
          if (record.committed) AttemptStatus.COMMITTED else AttemptStatus.NOT_COMMITTED
        is ActionStatus.Cancelled,
        is ActionStatus.Rejected -> AttemptStatus.REFUSED
        else -> error("unexpected durable status after cancel: $st")
      }
    assertEquals(
      expected,
      attempt.status,
      "the oracle must settle the attempt from its durable record, never leave it IN_FLIGHT",
    )
  }

  @Test
  fun cancelAtEveryPointSatisfiesGuarantee() = runTest {
    for (point in BarrierPoint.entries) {
      runSequence(
        this,
        Sequence(
          dedupe = true,
          listOf(
            Operation.CancelRun(s(w("A")), point, overlap = Operation.Send(s())),
            Operation.Reopen,
          ),
        ),
      )
    }
  }

  @Test
  fun storeRefusalAfterReturnForcesReopenIntoRecovery() = runTest {
    val h =
      runSequence(
        this,
        Sequence(
          dedupe = true,
          listOf(
            Operation.Send(s(w("A", fault = Fault.StoreRefusal))),
            Operation.Reopen,
            Operation.Recover(Binding.FromStep(2), Resolution.SUCCEEDED),
          ),
        ),
      )
    assertEquals(listOf("store-A-0"), h.counting.refusals)
    assertEquals(AttemptStatus.COMMITTED, h.model.attempts.single().status)
  }

  @Test
  fun everyIllegalFamilyIsRefusedWithoutEffect() = runTest {
    runSequence(
      this,
      Sequence(
        dedupe = true,
        listOf(
          Operation.Approve(Binding.Unknown),
          Operation.Recover(Binding.Unknown, Resolution.ABORT),
          Operation.Reconcile(Binding.Unknown, Resolution.DID_NOT_HAPPEN),
          Operation.Send(s(w("A", Policy.CONFIRM))),
          Operation.Send(s()),
          Operation.Recover(Binding.FromStep(4), Resolution.ABORT),
          Operation.Reconcile(Binding.FromStep(4), Resolution.DID_NOT_HAPPEN),
          Operation.Approve(Binding.Unknown),
          Operation.Approve(Binding.FromStep(4)),
          Operation.Send(s(w("B", fault = Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))),
          Operation.Approve(Binding.FromStep(10)),
          Operation.Recover(Binding.FromStep(4), Resolution.ABORT),
          Operation.Reconcile(Binding.FromStep(10), Resolution.SUCCEEDED),
          Operation.Recover(Binding.FromStep(10), Resolution.ABORT),
          Operation.Reconcile(Binding.FromStep(10), Resolution.SUCCEEDED),
          Operation.Reconcile(Binding.FromStep(10), Resolution.SUCCEEDED),
        ),
      ),
    )
  }

  @Test
  fun aViolatedInvariantReportsDiagnostics() = runTest {
    val e =
      assertFailsWith<SequenceFailure> {
        Checks.invariantsOver(
          entries = listOf("A" to 0, "A" to 0),
          authorised = listOf("A" to 0),
          diagnostics = "diag",
        )
      }
    assertEquals("I1", e.id)
  }
}
