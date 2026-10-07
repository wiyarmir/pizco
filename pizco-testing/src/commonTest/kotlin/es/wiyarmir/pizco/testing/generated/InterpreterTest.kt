package es.wiyarmir.pizco.testing.generated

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
  fun replayThroughHarnessRunsEveryInterpretedSequence() =
    kotlinx.coroutines.test.runTest {
      repeat(30) { i ->
        val xs = List(20) { j -> (i * 53 + j * 7) % 256 }
        runSequence(this, interpret(xs))
      }
    }
}
