package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.testing.LedgerFault
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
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
  fun readProbeRecordIsNotJudgedAsAWrite() = runTest {
    val h =
      runSequence(
        this,
        Sequence(dedupe = true, listOf(Operation.Send(Script(listOf(Turn.Read, Turn.Text))))),
      )
    assertTrue(h.ledger.commits.isEmpty())
    val records = h.durableState()!!.completedActions
    assertTrue(records.any { it.toolName != "ledger_write" && it.committed })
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
    val h =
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
    assertEquals(listOf("A" to 0), h.ledger.entries.map { it.op to it.ordinal })
    assertEquals(1, h.ledger.commits.size)
    assertNotNull(h.actionIdFor(3, "A", 0))
    assertEquals(h.actionIdFor(3, "A", 0), h.ledger.commits.single().actionId)
    assertEquals(AttemptStatus.REFUSED, h.model.attempts.single { it.step == 1 }.status)
    assertEquals(AttemptStatus.COMMITTED, h.model.attempts.single { it.step == 3 }.status)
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
      val h =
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
      val (entries, commits) =
        when (point) {
          BarrierPoint.PERSIST_BEGINS,
          BarrierPoint.PERSIST_COMMITS -> 0 to 0
          BarrierPoint.WRITE_STARTS -> 1 to 0
          BarrierPoint.DOMAIN_COMMITS,
          BarrierPoint.TOOL_RETURNS,
          BarrierPoint.RESULT_DELIVERED -> 1 to 1
        }
      assertEquals(entries, h.ledger.entries.size, "entries at $point")
      assertEquals(commits, h.ledger.commits.size, "commits at $point")
      // The verdicts spec §2.4 permits for what the ledger shows; never IN_FLIGHT after reopen.
      val allowed =
        when {
          point == BarrierPoint.RESULT_DELIVERED -> setOf(AttemptStatus.COMMITTED)
          commits == 1 -> setOf(AttemptStatus.COMMITTED, AttemptStatus.UNRESOLVED)
          entries == 1 -> setOf(AttemptStatus.UNRESOLVED)
          else -> setOf(AttemptStatus.REFUSED, AttemptStatus.UNRESOLVED)
        }
      val status = h.model.attempts.single { it.step == 1 && it.op == "A" }.status
      assertTrue(status in allowed, "status $status at $point not in $allowed")
      if (status != AttemptStatus.UNRESOLVED)
        assertEquals(Phase.IDLE, h.model.phase, "phase at $point")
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
    val h =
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
    assertEquals(listOf("A" to 0, "B" to 0), h.ledger.entries.map { it.op to it.ordinal })
    assertEquals(2, h.ledger.commits.size)
    assertEquals(AttemptStatus.COMMITTED, h.model.attempts.single { it.op == "A" }.status)
    assertEquals(AttemptStatus.COMMITTED, h.model.attempts.single { it.op == "B" }.status)
    assertEquals(
      listOf(1, 2, 3, 5, 6, 7, 8, 11, 12, 13, 16),
      h.trace.filter { it.prediction.refusal != null }.map { it.step },
    )
  }

  @Test
  fun legalReconcileWhileAnotherRunIsInRecovery() = runTest {
    val h =
      runSequence(
        this,
        Sequence(
          dedupe = true,
          listOf(
            Operation.Send(s(w("A", fault = Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))),
            Operation.Recover(Binding.FromStep(1), Resolution.ABORT),
            Operation.Send(s(w("B", fault = Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))),
            Operation.Reconcile(Binding.FromStep(1), Resolution.SUCCEEDED),
          ),
        ),
      )
    assertEquals(2, h.ledger.commits.size)
    assertEquals(AttemptStatus.COMMITTED, h.model.attempts.single { it.op == "A" }.status)
    assertEquals(AttemptStatus.UNRESOLVED, h.model.attempts.single { it.op == "B" }.status)
    assertEquals(Phase.RECOVERY_REQUIRED, h.model.phase)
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

  @Test
  fun aSendAfterAFiredStoreRefusalIsRejectedAsMalformed() = runTest {
    val e =
      assertFailsWith<SequenceFailure> {
        runSequence(
          this,
          Sequence(
            dedupe = true,
            listOf(Operation.Send(s(w("A", fault = Fault.StoreRefusal))), Operation.Send(s())),
          ),
        )
      }
    assertEquals("MALFORMED", e.id)
  }
}
