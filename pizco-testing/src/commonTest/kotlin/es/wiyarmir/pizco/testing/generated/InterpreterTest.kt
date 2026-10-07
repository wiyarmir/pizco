package es.wiyarmir.pizco.testing.generated

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InterpreterTest {
  @Test
  fun shortChoiceListsInterpret() {
    assertEquals(Sequence(dedupe = false, emptyList()), interpret(emptyList()))
    val one = interpret(listOf(0))
    assertTrue(one.operations.size <= 1)
    val two = interpret(listOf(1, 0))
    assertEquals(true, two.dedupe)
  }

  @Test
  fun zerosGiveTheSimplestSequence() {
    val seq = interpret(List(8) { 0 })
    assertEquals(false, seq.dedupe)
    val first = seq.operations.first()
    assertEquals(Operation.Send(Script(listOf(Turn.Text))), first)
  }

  @Test
  fun isDeterministic() {
    val xs = listOf(1, 17, 200, 3, 99, 4, 250, 8, 0, 12, 77)
    assertEquals(interpret(xs), interpret(xs))
  }

  @Test
  fun neverSelectsAnUnreachableBarrier() {
    repeat(500) { i ->
      val xs = List(24) { j -> (i * 31 + j * 17) % 256 }
      for (op in interpret(xs).operations.filterIsInstance<Operation.CancelRun>()) {
        val writes = op.script.turns.filterIsInstance<Turn.Write>()
        if (
          op.barrier in
            setOf(BarrierPoint.WRITE_STARTS, BarrierPoint.DOMAIN_COMMITS, BarrierPoint.TOOL_RETURNS)
        ) {
          assertTrue(writes.isNotEmpty(), "tool barrier without a write: $op")
        }
        assertTrue(
          writes.none { it.fault == Fault.StoreRefusal },
          "store refusal inside CancelRun: $op",
        )
      }
    }
  }

  @Test
  fun reopenFollowsEveryCancelRun() {
    var cancels = 0
    repeat(500) { i ->
      val ops = interpret(List(24) { j -> (i * 31 + j * 17) % 256 }).operations
      ops.forEachIndexed { k, op ->
        if (op is Operation.CancelRun) {
          cancels++
          assertEquals(Operation.Reopen, ops.getOrNull(k + 1), "no reopen after $op")
        }
      }
    }
    assertTrue(cancels > 0)
  }

  @Test
  fun legalFlagSelectsOnlyPhaseMeaningfulKinds() {
    // Flag 0 (legal) then kind 1 from IDLE {SEND, CANCEL_RUN, REOPEN}: never a decision.
    repeat(256) { k ->
      val first = interpret(listOf(0, 0, k, 0, 0, 0, 0, 0)).operations.first()
      assertTrue(
        first is Operation.Send || first is Operation.CancelRun || first == Operation.Reopen,
        "kind choice $k gave $first from idle",
      )
    }
  }

  @Test
  fun replayThroughHarnessRunsEveryInterpretedSequence() =
    kotlinx.coroutines.test.runTest {
      repeat(30) { i ->
        val xs = List(20) { j -> (i * 53 + j * 7) % 256 }
        runSequence(this, interpret(xs))
      }
    }

  /**
   * A (non-denied) write a `CancelRun` attempted is settled by the interpreter as unresolved with
   * no binding, so no later Recover or Reconcile can resolve it in the interpreter's model: once a
   * cancel script has written `X`, no later `Send` may carry a `StoreRefusal` write on `X`.
   */
  @Test
  fun neverDrawsAStoreRefusalOnACancelTouchedOp() {
    val random = Random(7)
    repeat(300) {
      val xs = List(random.nextInt(1, 65)) { random.nextInt(0, 256) }
      val seq = interpret(xs)
      val cancelTouched = mutableSetOf<String>()
      seq.operations.forEachIndexed { i, op ->
        when (op) {
          is Operation.CancelRun ->
            // A denied write never becomes an attempt; a cancel script has no Confirm write.
            cancelTouched +=
              op.script.turns
                .filterIsInstance<Turn.Write>()
                .filter { it.policy != Policy.DENY }
                .map { it.op }
          is Operation.Send -> {
            val refused =
              op.script.turns.filterIsInstance<Turn.Write>().filter {
                it.fault == Fault.StoreRefusal
              }
            val bad = refused.filter { it.op in cancelTouched }
            assertTrue(
              bad.isEmpty(),
              "step ${i + 1} draws $bad after a cancel wrote it\n${seq.render()}",
            )
          }
          else -> {}
        }
      }
    }
  }
}
