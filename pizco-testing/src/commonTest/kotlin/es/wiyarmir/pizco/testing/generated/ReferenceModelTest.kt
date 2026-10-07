package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.testing.LedgerFault
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReferenceModelTest {
  private fun write(op: String, policy: Policy = Policy.ALLOW, fault: Fault = Fault.NoFault) =
    Turn.Write(op, policy, fault)

  private fun script(vararg turns: Turn) = Script(turns.toList() + Turn.Text)

  @Test
  fun allowedWriteIsPredictedToEnterAndCommit() {
    val m = ReferenceModel(dedupe = true)
    val p = m.predict(1, Operation.Send(script(write("A"))))
    assertEquals(listOf(PredictedEntry("A", 0, commits = true, fault = Fault.NoFault)), p.entries)
    assertEquals(Phase.IDLE, p.phaseAfter)
    m.advance(1, Operation.Send(script(write("A"))), p, Observations.of(p))
    assertEquals(AttemptStatus.COMMITTED, m.attempts.single().status)
  }

  @Test
  fun confirmPausesAndApproveExecutes() {
    val m = ReferenceModel(dedupe = true)
    val send = Operation.Send(script(write("A", Policy.CONFIRM)))
    val p1 = m.predict(1, send)
    assertTrue(p1.entries.isEmpty())
    assertEquals(Phase.AWAITING_CONFIRMATION, p1.phaseAfter)
    m.advance(1, send, p1, Observations.of(p1))
    m.bind(1, ActionKey("k1"))
    assertEquals(Kind.entries.toSet(), m.legalKinds())
    val approve = Operation.Approve(Binding.FromStep(1))
    val p2 = m.predict(2, approve)
    assertEquals(1, p2.entries.size)
    assertEquals(Phase.IDLE, p2.phaseAfter)
    m.advance(2, approve, p2, Observations.of(p2))
    assertEquals(Authorization.APPROVED, m.authorizations[1])
  }

  @Test
  fun unresolvedBarrierRefusesRepeatRegardlessOfDedupe() {
    for (dedupe in listOf(true, false)) {
      val m = ReferenceModel(dedupe)
      val s1 =
        Operation.Send(script(write("A", fault = Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT))))
      val p1 = m.predict(1, s1)
      assertEquals(Phase.RECOVERY_REQUIRED, p1.phaseAfter)
      m.advance(1, s1, p1, Observations.of(p1))
      m.bind(1, ActionKey("k1"))
      val abort = Operation.Recover(Binding.FromStep(1), Resolution.ABORT)
      val p2 = m.predict(2, abort)
      m.advance(2, abort, p2, Observations.of(p2))
      assertEquals(AttemptStatus.UNRESOLVED, m.attempts.single().status)
      val s2 = Operation.Send(script(write("A")))
      val p3 = m.predict(3, s2)
      assertTrue(p3.entries.isEmpty(), "dedupe=$dedupe")
      assertEquals(listOf("unresolved_write"), p3.refusedCodes)
    }
  }

  @Test
  fun dedupeOnReusesCommittedAndDedupeOffExecutesAgain() {
    val on = ReferenceModel(dedupe = true)
    val off = ReferenceModel(dedupe = false)
    for (m in listOf(on, off)) {
      val s = Operation.Send(script(write("A")))
      val p = m.predict(1, s)
      m.advance(1, s, p, Observations.of(p))
    }
    val again = Operation.Send(script(write("A")))
    assertTrue(on.predict(2, again).entries.isEmpty())
    assertEquals(1, on.predict(2, again).reused.size)
    assertEquals(1, off.predict(2, again).entries.size)
    assertEquals(1, off.predict(2, again).entries.single().ordinal)
  }

  @Test
  fun illegalApproveWhenIdleIsPredictedAsRefusal() {
    val m = ReferenceModel(dedupe = true)
    val p = m.predict(1, Operation.Approve(Binding.Unknown))
    assertEquals(Refusal.INVALID_RESUME, p.refusal)
    assertFalse(p.entries.isNotEmpty())
  }

  @Test
  fun authorizedByMarksOnlyTheApprovedWritesOwnEntry() {
    for (dedupe in listOf(true, false)) {
      val m = ReferenceModel(dedupe)
      val first = Operation.Send(script(write("A")))
      val p1 = m.predict(1, first)
      m.advance(1, first, p1, Observations.of(p1))
      val send = Operation.Send(script(write("A", Policy.CONFIRM), write("B")))
      val p2 = m.predict(2, send)
      m.advance(2, send, p2, Observations.of(p2))
      m.bind(2, ActionKey("k2"))
      val approve = Operation.Approve(Binding.FromStep(2))
      val p3 = m.predict(3, approve)
      m.advance(3, approve, p3, Observations.of(p3))
      val fromApprove = m.attempts.filter { it.step == 3 && it.ordinal >= 0 }
      // Dedupe on reuses the approved A, so B is the only entry and no entry was authorized by 2.
      val expected = if (dedupe) mapOf("B" to null) else mapOf("A" to 2, "B" to null)
      assertEquals(expected, fromApprove.associate { it.op to it.authorizedBy }, "dedupe=$dedupe")
    }
  }

  @Test
  fun cancelRunWhilePausedIsRefusedAndNotHeld() {
    val m = ReferenceModel(dedupe = true)
    val send = Operation.Send(script(write("A", Policy.CONFIRM)))
    val p1 = m.predict(1, send)
    m.advance(1, send, p1, Observations.of(p1))
    val cancel = Operation.CancelRun(script(write("B")), BarrierPoint.WRITE_STARTS, overlap = null)
    val p2 = m.predict(2, cancel)
    assertEquals(Refusal.INVALID_RESUME, p2.refusal)
    assertEquals(Phase.AWAITING_CONFIRMATION, p2.phaseAfter)
  }

  @Test
  fun ordinalsCountEnteredAttemptsNotStatuses() {
    val m = ReferenceModel(dedupe = false)
    val cancel =
      Operation.CancelRun(script(write("A")), BarrierPoint.PERSIST_COMMITS, overlap = null)
    val p1 = m.predict(1, cancel)
    assertEquals(listOf(PredictedEntry("A", 0, commits = true, fault = Fault.NoFault)), p1.entries)
    val noEntry = Observations(emptyList(), emptyList(), emptyList(), emptyList(), 0, 0)
    m.advance(1, cancel, p1, noEntry)
    val attempt = m.attempts.single()
    assertEquals(AttemptStatus.IN_FLIGHT, attempt.status)
    assertFalse(attempt.entered)
    m.settleAfterCancel(listOf(attempt to AttemptStatus.NOT_COMMITTED), Phase.IDLE, 2)
    assertEquals(AttemptStatus.NOT_COMMITTED, attempt.status)
    val p3 = m.predict(3, Operation.Send(script(write("A"))))
    assertEquals(0, p3.entries.single().ordinal)
  }

  @Test
  fun recoverOnACancelSettledBarrierFailsLoudly() {
    val m = ReferenceModel(dedupe = true)
    val cancel =
      Operation.CancelRun(script(write("A")), BarrierPoint.PERSIST_COMMITS, overlap = null)
    val p1 = m.predict(1, cancel)
    m.advance(1, cancel, p1, Observations.of(p1))
    val reopenStep = 2
    val p2 = m.predict(reopenStep, Operation.Reopen)
    m.advance(reopenStep, Operation.Reopen, p2, Observations.of(p2))
    val attempt = m.attempts.single()
    m.settleAfterCancel(
      listOf(attempt to AttemptStatus.UNRESOLVED),
      Phase.RECOVERY_REQUIRED,
      reopenStep,
    )
    attempt.keyStep = reopenStep
    m.bind(reopenStep, ActionKey("k2"))
    val e =
      assertFailsWith<IllegalStateException> {
        m.predict(3, Operation.Recover(Binding.FromStep(reopenStep), Resolution.SUCCEEDED))
      }
    assertEquals(
      "Recover on a cancel-settled barrier is not supported by the reference model; " +
        "see roadmap 4.1 follow-ups",
      e.message,
    )
  }

  @Test
  fun heldAdmitsOnlyReopen() {
    val m = ReferenceModel(dedupe = false)
    m.markHeld()
    assertEquals(setOf(Kind.REOPEN), m.legalKinds())
  }
}
