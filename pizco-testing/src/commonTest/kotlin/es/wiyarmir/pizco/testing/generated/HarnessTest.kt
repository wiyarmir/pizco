package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.testing.LedgerEvent
import es.wiyarmir.pizco.testing.LedgerFault
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class HarnessTest {
  private fun script(vararg turns: Turn) = Script(turns.toList() + Turn.Text)

  @Test
  fun allowedWriteRunsAndIsObserved() = runTest {
    val h = Harness(this, dedupe = true)
    val rec = h.execute(1, Operation.Send(script(Turn.Write("A", Policy.ALLOW, Fault.NoFault))))
    val run = assertIs<Outcome.Run>(rec.result)
    assertIs<RunResult.Completed>(run.result)
    assertEquals(listOf("A" to 0), rec.observations.entries)
    assertEquals(listOf("A" to 0), rec.observations.commits)
    assertEquals(AttemptStatus.COMMITTED, h.model.attempts.single().status)
    h.close()
  }

  @Test
  fun confirmThenApproveCapturesBindingAndExecutes() = runTest {
    val h = Harness(this, dedupe = true)
    val r1 = h.execute(1, Operation.Send(script(Turn.Write("A", Policy.CONFIRM, Fault.NoFault))))
    assertIs<RunResult.AwaitingConfirmation>((r1.result as Outcome.Run).result)
    assertNotNull(h.model.keyOf(Binding.FromStep(1)))
    val r2 = h.execute(2, Operation.Approve(Binding.FromStep(1)))
    assertIs<RunResult.Completed>((r2.result as Outcome.Run).result)
    assertEquals(1, h.ledger.entries.size)
    h.close()
  }

  @Test
  fun throwAfterCommitPausesForRecoveryAndReopenPreservesIt() = runTest {
    val h = Harness(this, dedupe = true)
    val r1 =
      h.execute(
        1,
        Operation.Send(
          script(Turn.Write("A", Policy.ALLOW, Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))
        ),
      )
    assertIs<RunResult.RecoveryRequired>((r1.result as Outcome.Run).result)
    assertTrue(h.ledger.fired("A", 0))
    val r2 = h.execute(2, Operation.Reopen)
    assertEquals(RunPhase.RECOVERY_REQUIRED, r2.snapshotAfter!!.state.activeRun!!.phase)
    assertEquals(
      h.model.keyOf(Binding.FromStep(1)),
      r2.snapshotAfter.state.activeRun!!.recoveryActionKey,
    )
    h.close()
  }

  @Test
  fun cancelRunAtWriteStartHoldsThenTerminates() = runTest {
    val h = Harness(this, dedupe = true)
    val rec =
      h.execute(
        1,
        Operation.CancelRun(
          script(Turn.Write("A", Policy.ALLOW, Fault.NoFault)),
          BarrierPoint.WRITE_STARTS,
          overlap = Operation.Send(script()),
        ),
      )
    val c = assertIs<Outcome.Cancelled>(rec.result)
    val overlap = assertIs<Outcome.Run>(c.overlap)
    assertIs<RunResult.Busy>(overlap.result)
    assertEquals(1, h.ledger.entries.size)
    val r2 = h.execute(2, Operation.Reopen)
    val record =
      r2.snapshotAfter!!.state.activeRun?.actions?.single()
        ?: r2.snapshotAfter.state.completedActions.single()
    assertTrue(
      record.status is ActionStatus.Uncertain ||
        record.status is ActionStatus.Started ||
        record.status is ActionStatus.Completed
    )
    h.close()
  }

  @Test
  fun approvedWriteThatPausesProgramsNothingAfterThePause() = runTest {
    val h = Harness(this, dedupe = true)
    val confirm = Turn.Write("A", Policy.CONFIRM, Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT))
    h.execute(1, Operation.Send(script(confirm, Turn.Read)))
    assertEquals(1, h.nextCallId)
    val r2 = h.execute(2, Operation.Approve(Binding.FromStep(1)))
    assertIs<RunResult.RecoveryRequired>((r2.result as Outcome.Run).result)
    assertEquals(ActionId("call-0"), h.ledger.entries.single().actionId)
    assertEquals(1, h.nextCallId)
    assertEquals(0, h.programmedTurnsLeft)
    h.close()
  }

  @Test
  fun cancelRunOutsideIdleIsRefusedWithoutArmingABarrier() = runTest {
    val h = Harness(this, dedupe = true)
    h.execute(1, Operation.Send(script(Turn.Write("A", Policy.CONFIRM, Fault.NoFault))))
    val rec =
      h.execute(
        2,
        Operation.CancelRun(
          script(Turn.Write("B", Policy.ALLOW, Fault.NoFault)),
          BarrierPoint.WRITE_STARTS,
          overlap = null,
        ),
      )
    val run = assertIs<RunResult.Failed>(assertIs<Outcome.Run>(rec.result).result)
    assertEquals(FailureCodes.INVALID_RESUME, run.failure.code)
    assertFalse(h.isArmed)
    assertTrue(h.ledger.events.isEmpty())
    h.close()
  }

  @Test
  fun cancelAtFirstPersistCapturesTheHeldRunIdTheOverlapIsRefusedWith() = runTest {
    val h = Harness(this, dedupe = true)
    h.open()
    val rec =
      h.execute(
        1,
        Operation.CancelRun(
          Script(listOf(Turn.Read, Turn.Text)),
          BarrierPoint.PERSIST_BEGINS,
          overlap = Operation.Send(Script(listOf(Turn.Text))),
        ),
      )
    val cancelled = assertIs<Outcome.Cancelled>(rec.result)
    val busy = assertIs<RunResult.Busy>(assertIs<Outcome.Run>(cancelled.overlap).result)
    assertNotNull(cancelled.heldRunId)
    assertEquals(busy.runId, cancelled.heldRunId)
    h.close()
  }

  @Test
  fun cancelUnschedulesFaultsTheRunNeverReached() = runTest {
    val h =
      runSequence(
        this,
        Sequence(
          dedupe = true,
          listOf(
            Operation.CancelRun(
              Script(
                listOf(
                  Turn.Write("A", Policy.ALLOW, Fault.NoFault),
                  Turn.Write("C", Policy.ALLOW, Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)),
                  Turn.Text,
                )
              ),
              BarrierPoint.WRITE_STARTS,
              overlap = null,
            ),
            Operation.Reopen,
            // The cancelled A was entered but never resolved, so the reopen is in recovery; abort
            // it so the next run can reach C#0.
            Operation.Recover(Binding.FromStep(2), Resolution.ABORT),
            Operation.Send(script(Turn.Write("C", Policy.ALLOW, Fault.NoFault))),
          ),
        ),
      )
    assertEquals(
      listOf("C" to 0),
      h.ledger.commits.filter { it.op == "C" }.map { it.op to it.ordinal },
      h.diagnostics(),
    )
    assertFalse(h.ledger.fired("C", 0))
    assertTrue(h.ledger.events.none { it is LedgerEvent.Fault })
  }
}
