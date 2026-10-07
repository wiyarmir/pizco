package es.wiyarmir.pizco.testing

import arrow.core.raise.either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.tool.BudgetSnapshot
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

class LedgerToolTest {
  private fun context(actionId: String) =
    ToolContext(
      sessionId = SessionId("s"),
      runId = RunId("r1"),
      actionId = ActionId(actionId),
      idempotencyKey = "ledger_write@1:A",
      budget = BudgetSnapshot(8, 8, 60.seconds),
    )

  @Test
  fun successRecordsEntryCommitReturnInOrder() = runTest {
    val tool = LedgerTool()
    val out = either { tool.execute(LedgerInput("A", 7), context("c1")) }
    assertEquals(LedgerOutput("A", 0), out.getOrNull())
    val kinds = tool.events.map { it::class.simpleName }
    assertEquals(listOf("Entry", "Commit", "Return"), kinds)
    assertEquals(ActionId("c1"), tool.commits.single().actionId)
    assertEquals(1, tool.ordinalOf("A"))
    assertEquals(0, tool.ordinalOf("B"))
  }

  @Test
  fun failureBeforeCommitRaisesAndDoesNotCommit() = runTest {
    val tool = LedgerTool()
    tool.schedule("A", 0, LedgerFault.FAILURE_BEFORE_COMMIT)
    val out = either { tool.execute(LedgerInput("A", 1), context("c1")) }
    assertIs<ToolFailure.Failure>(out.leftOrNull())
    assertTrue(tool.commits.isEmpty())
    assertTrue(tool.fired("A", 0))
    assertEquals(listOf("Entry", "Fault"), tool.events.map { it::class.simpleName })
  }

  @Test
  fun throwAfterCommitCommitsThenThrows() = runTest {
    val tool = LedgerTool()
    tool.schedule("A", 0, LedgerFault.THROW_AFTER_COMMIT)
    assertFailsWith<LedgerFaultException> {
      either { tool.execute(LedgerInput("A", 1), context("c1")) }
    }
    assertEquals(1, tool.commits.size)
    assertTrue(tool.returns.isEmpty())
    assertTrue(tool.fired("A", 0))
  }

  @Test
  fun unscheduledSlotIsNotFiredAndSecondOrdinalIsIndependent() = runTest {
    val tool = LedgerTool()
    tool.schedule("A", 1, LedgerFault.THROW_BEFORE_COMMIT)
    either { tool.execute(LedgerInput("A", 1), context("c1")) }
    assertEquals(false, tool.fired("A", 0))
    assertEquals(false, tool.fired("A", 1))
    assertFailsWith<LedgerFaultException> {
      either { tool.execute(LedgerInput("A", 2), context("c2")) }
    }
    assertTrue(tool.fired("A", 1))
    assertEquals(1, tool.commits.size)
  }

  @Test
  fun unscheduledSlotDoesNotFire() = runTest {
    val tool = LedgerTool()
    tool.schedule("A", 0, LedgerFault.THROW_BEFORE_COMMIT)
    tool.unschedule("A", 0)
    val out = either { tool.execute(LedgerInput("A", 1), context("c1")) }
    assertEquals(LedgerOutput("A", 0), out.getOrNull())
    assertFalse(tool.fired("A", 0))
    assertEquals(listOf("Entry", "Commit", "Return"), tool.events.map { it::class.simpleName })
  }
}
