package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.testing.LedgerFault
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

class GeneratedSequenceTest {
  @OptIn(ExperimentalKotest::class)
  @Test
  fun generatedSequencesCoverRequiredEvents() =
    runTest(timeout = 120.seconds) {
      val coverage = Coverage()
      MandatoryPrefixes.all.forEachIndexed { i, seq ->
        diagnosed({ "mandatory prefix #${i + 1}\n${seq.render()}" }) {
          runSequence(this, seq, coverage)
        }
      }
      val seed = sequenceSeedOverride() ?: 41L
      checkAll(200, PropTestConfig(seed = seed), Arb.list(Arb.int(0..255), 1..64)) { xs ->
        val seq = interpret(xs)
        diagnosed({ "choices=$xs\n${seq.render()}" }) { runSequence(this@runTest, seq, coverage) }
      }
      val missing = coverage.missing()
      assertTrue(missing.isEmpty(), "required events never observed: $missing")
    }

  /**
   * Spec §4.4: a failure is rethrown with the choice list (or prefix) and the rendered sequence
   * ahead of the check id and the harness diagnostics, so kotest's shrunk report stands alone.
   */
  private suspend fun diagnosed(context: () -> String, body: suspend () -> Unit) {
    try {
      body()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      throw AssertionError("${context()}\n${e.message}", e)
    }
  }
}

/** Spec §4.2: fixed symbolic sequences that alone satisfy every coverage row. */
object MandatoryPrefixes {
  private fun w(op: String, policy: Policy = Policy.ALLOW, fault: Fault = Fault.NoFault) =
    Turn.Write(op, policy, fault)

  private fun s(vararg t: Turn) = Script(t.toList() + Turn.Text)

  val all: List<Sequence> =
    listOf(
      Sequence(
        true,
        listOf(
          Operation.Send(s(w("A", Policy.CONFIRM))),
          Operation.Approve(Binding.FromStep(1)),
          Operation.Send(s(w("A"))),
        ),
      ),
      Sequence(
        false,
        listOf(
          Operation.Send(s(w("A", Policy.CONFIRM))),
          Operation.Reject(Binding.FromStep(1)),
          Operation.Send(s(w("A"))),
        ),
      ),
      Sequence(
        true,
        listOf(Operation.Send(s(w("A", fault = Fault.Ledger(LedgerFault.FAILURE_BEFORE_COMMIT))))),
      ),
      Sequence(
        true,
        listOf(
          Operation.Send(s(w("A", fault = Fault.Ledger(LedgerFault.THROW_BEFORE_COMMIT)))),
          Operation.Recover(Binding.FromStep(1), Resolution.DID_NOT_HAPPEN),
        ),
      ),
      Sequence(
        true,
        listOf(
          Operation.Send(s(w("A", fault = Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))),
          Operation.Recover(Binding.FromStep(1), Resolution.SUCCEEDED),
        ),
      ),
      Sequence(
        false,
        listOf(
          Operation.Send(s(w("A", fault = Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))),
          Operation.Recover(Binding.FromStep(1), Resolution.ABORT),
          Operation.Send(s(w("A"))),
          Operation.Reopen,
          Operation.Reconcile(Binding.FromStep(1), Resolution.SUCCEEDED),
        ),
      ),
      Sequence(
        true,
        listOf(
          Operation.Send(s(w("B", fault = Fault.Ledger(LedgerFault.THROW_BEFORE_COMMIT)))),
          Operation.Recover(Binding.FromStep(1), Resolution.ABORT),
          Operation.Reconcile(Binding.FromStep(1), Resolution.DID_NOT_HAPPEN),
        ),
      ),
      Sequence(
        true,
        listOf(
          Operation.Send(s(w("A", fault = Fault.StoreRefusal))),
          Operation.Reopen,
          Operation.Recover(Binding.FromStep(2), Resolution.SUCCEEDED),
        ),
      ),
      Sequence(
        true,
        listOf(
          Operation.Send(s(w("A", Policy.CONFIRM))),
          Operation.Reopen,
          Operation.Approve(Binding.FromStep(1)),
        ),
      ),
    ) +
      BarrierPoint.entries.map {
        Sequence(
          true,
          listOf(
            Operation.CancelRun(s(w("A")), it, overlap = Operation.Send(s())),
            Operation.Reopen,
          ),
        )
      } +
      listOf(
        Sequence(
          true,
          listOf(
            Operation.Approve(Binding.Unknown),
            Operation.Recover(Binding.Unknown, Resolution.ABORT),
            Operation.Reconcile(Binding.Unknown, Resolution.DID_NOT_HAPPEN),
          ),
        ),
        Sequence(
          true,
          listOf(
            Operation.Send(s(w("A", Policy.CONFIRM))),
            Operation.Send(s()),
            Operation.Recover(Binding.FromStep(1), Resolution.ABORT),
            Operation.Reconcile(Binding.FromStep(1), Resolution.DID_NOT_HAPPEN),
            Operation.Approve(Binding.FromStep(1)),
          ),
        ),
        Sequence(
          true,
          listOf(
            Operation.CancelRun(
              s(w("A")),
              BarrierPoint.WRITE_STARTS,
              overlap = Operation.Reconcile(Binding.Unknown, Resolution.DID_NOT_HAPPEN),
            ),
            Operation.Reopen,
          ),
        ),
        // Stale decision, stale recovery and reconcile of a resolved record (ChecksTest's family
        // walk): a stale Approve while a confirmation is pending, a Recover naming the earlier
        // confirmation while a recovery is pending, and a second Reconcile of a lifted barrier.
        Sequence(
          true,
          listOf(
            Operation.Send(s(w("A", Policy.CONFIRM))),
            Operation.Approve(Binding.Unknown),
            Operation.Approve(Binding.FromStep(1)),
            Operation.Send(s(w("B", fault = Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))),
            Operation.Recover(Binding.FromStep(1), Resolution.ABORT),
            Operation.Recover(Binding.FromStep(4), Resolution.ABORT),
            Operation.Reconcile(Binding.FromStep(4), Resolution.SUCCEEDED),
            Operation.Reconcile(Binding.FromStep(4), Resolution.SUCCEEDED),
          ),
        ),
      )
}
