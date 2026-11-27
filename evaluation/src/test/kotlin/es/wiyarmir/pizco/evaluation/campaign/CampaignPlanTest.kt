package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.ReportJson
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.random.Random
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

  @Test
  fun aSingleNullContractBuildsTheLegacyPlan() {
    val reports = Paths.get(System.getProperty("reports.dir") ?: "reports")
    val tasks = Paths.get(System.getProperty("tasks.dir") ?: "tasks")
    val stored =
      ReportJson.decodeFromString(
          CampaignManifest.serializer(),
          reports.resolve("2026-11-25-development-benchmark-eval-1/campaign.json").readText(),
        )
        .plan
    val ids = ScenarioFiles.loadAll(tasks).filterNot { it.heldOut }.map { it.id }
    assertEquals(14, ids.size)
    assertEquals(112, stored.size)
    assertEquals(stored, CampaignPlan.build(ids, 1, 1))
    assertTrue(stored.all { it.contract == null }, "a legacy entry has no contract")
    assertEquals(
      "candidate-all-constrained",
      stored.first { it.model == ModelRole.candidate && it.cell == ALL_CELLS[0] }.fileStem(),
    )
  }

  @Test
  fun contractsRotateWithModelAndCellWithinATask() {
    val ids = (1..40).map { "t$it" }
    val contracts = listOf("A0", "A", "B", "C")
    val plan = CampaignPlan.build(ids, repeats = 1, seedBase = 1, contracts = contracts)
    val combinations = contracts.flatMap { c ->
      ModelRole.entries.flatMap { m -> ALL_CELLS.map { Triple(c, m, it) } }
    }
    assertEquals(32, combinations.size)
    assertEquals(40 * 32, plan.size)
    assertEquals(plan.indices.toList(), plan.map { it.ordinal })
    val order = ids.shuffled(Random(1 * 7919 + 1))
    assertEquals(order, plan.map { it.taskId }.distinct())
    for ((i, task) in order.withIndex()) {
      val entries = plan.filter { it.taskId == task }
      assertEquals(32, entries.size)
      val triples = entries.map { Triple(it.contract, it.model, it.cell) }
      assertEquals(combinations.toSet(), triples.toSet(), "each (contract, model, cell) once")
      assertEquals(combinations[i % 32], triples.first(), "task $i starts at combination ${i % 32}")
      assertEquals(
        (0 until 32).map { combinations[(i + it) % 32] },
        triples,
        "then walks the combinations in order",
      )
    }
    val stems = plan.filter { it.taskId == order[0] }.map { it.fileStem() }
    assertEquals("A0-candidate-all-constrained", stems.first())
    assertEquals(32, stems.toSet().size)
  }

  @Test
  fun allArmsOfATaskAndRepeatShareOneSeed() {
    val contracts = listOf("A0", "A", "B", "C", "A+B")
    val plan = CampaignPlan.build(tasks, repeats = 2, seedBase = 3, contracts = contracts)
    val legacy = CampaignPlan.build(tasks, repeats = 2, seedBase = 3)
    for (task in tasks) for (repeat in 1..2) {
      val group = plan.filter { it.taskId == task && it.repeat == repeat }
      assertEquals(40, group.size)
      assertEquals(contracts.toSet(), group.map { it.contract }.toSet())
      assertEquals(
        setOf(legacy.first { it.taskId == task && it.repeat == repeat }.seed),
        group.map { it.seed }.toSet(),
        "every arm of $task r$repeat shares the seed the legacy plan gives it",
      )
    }
  }
}
