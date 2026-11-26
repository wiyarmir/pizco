package es.wiyarmir.pizco.evaluation.campaign

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class CampaignPlanTest {
  private val tasks = listOf("a", "b", "c")

  @Test
  fun aPlanHasRepeatsTimesTasksTimesEightEntries() {
    val plan = CampaignPlan.build(tasks, repeats = 3, seedBase = 1)
    assertEquals(72, plan.size)
    assertEquals((0 until 72).toList(), plan.map { it.ordinal })
    assertEquals(
      8,
      plan.filter { it.taskId == "a" && it.repeat == 2 }.map { it.model to it.cell }.toSet().size,
    )
  }

  @Test
  fun theSameTaskAndRepeatShareOneSeedAcrossAllEightEntries() {
    val plan = CampaignPlan.build(tasks, repeats = 2, seedBase = 5)
    for (task in tasks) for (repeat in 1..2) {
      assertEquals(
        1,
        plan.filter { it.taskId == task && it.repeat == repeat }.map { it.seed }.toSet().size,
      )
    }
    assertNotEquals(
      plan.first { it.taskId == "a" && it.repeat == 1 }.seed,
      plan.first { it.taskId == "a" && it.repeat == 2 }.seed,
    )
  }

  @Test
  fun withinARepeatEveryTaskRotatesTheStartingCombination() {
    val first = CampaignPlan.build(tasks, repeats = 1, seedBase = 1).chunked(8).map { it.first() }
    assertEquals(3, first.map { it.model to it.cell }.toSet().size)
  }

  @Test
  fun entriesAreRepeatMajor() {
    val plan = CampaignPlan.build(tasks, repeats = 3, seedBase = 1)
    assertEquals(plan.map { it.repeat }.sorted(), plan.map { it.repeat })
  }

  @Test
  fun aSeedBaseChangeChangesTheTaskOrder() {
    val ids = (1..20).map { "t$it" }
    fun order(seedBase: Int) =
      CampaignPlan.build(ids, repeats = 1, seedBase = seedBase).map { it.taskId }.distinct()
    assertNotEquals(order(1), order(2))
    assertTrue(order(1).sorted() == order(2).sorted())
  }

  @Test
  fun thePlanIsDeterministic() {
    assertEquals(
      CampaignPlan.build(tasks, repeats = 3, seedBase = 9),
      CampaignPlan.build(tasks, repeats = 3, seedBase = 9),
    )
  }
}
