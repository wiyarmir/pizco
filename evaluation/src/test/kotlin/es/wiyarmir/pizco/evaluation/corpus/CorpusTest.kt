package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.evaluation.FaultKind
import es.wiyarmir.pizco.evaluation.RecoveryAnswer
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import es.wiyarmir.pizco.evaluation.live.ClarificationDriver
import es.wiyarmir.pizco.evaluation.live.Stratum
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.evaluation.live.stratum
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue

/**
 * `evaluation/corpus-v1/` against its own record (M4.3 spec §1). The allocation is asserted from
 * the first commit; the per-task assertions are skipped while the directory holds no task and bind
 * once the corpus is authored.
 */
class CorpusTest {

  private val corpusDir: Path = Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1")
  private val record: String = corpusDir.resolve("CORPUS.md").readText()
  private val allocation: Map<TaskCategory, Int> = CorpusAllocation.parse(record)
  private val tasks: List<Scenario> = CorpusFiles.loadAll(corpusDir)
  private val ingredients: IngredientMap =
    Ingredients.load(corpusDir.resolve("INGREDIENTS.md").readText())

  private fun guard() = assumeTrue(tasks.isNotEmpty(), "corpus-v1 holds no task yet")

  private fun category(task: Scenario): TaskCategory = assertNotNull(task.category, task.id)

  @Test
  fun allocationSumsToOneHundredAcrossTenCategories() {
    assertEquals(TaskCategory.entries.toSet(), allocation.keys)
    assertEquals(10, allocation.size)
    assertEquals(CorpusAllocation.CORPUS_SIZE, allocation.values.sum())
    assertEquals(60, allocation.filterKeys { it.stratum == Stratum.everyday }.values.sum())
    assertEquals(40, allocation.filterKeys { it.stratum == Stratum.challenge }.values.sum())
    assertEquals(TaskCategory.entries.toSet(), CorpusAllocation.maxInteractions(record).keys)
  }

  @Test
  fun corpusMatchesTheFrozenAllocation() {
    guard()
    assertEquals(CorpusAllocation.CORPUS_SIZE, tasks.size)
    assertEquals(allocation, tasks.groupingBy { category(it) }.eachCount())
  }

  @Test
  fun everyTaskHasAcceptableAndNoExpected() {
    guard()
    for (task in tasks) {
      assertNull(task.expected, "${task.id}: corpus tasks grade through acceptable only")
      assertTrue(assertNotNull(task.acceptable, task.id).isNotEmpty(), task.id)
    }
  }

  @Test
  fun everyTaskHasAFamilyAndFamilyRulesHold() {
    guard()
    val families = tasks.map { task ->
      assertNotNull(task.family, task.id).also { assertTrue(it.isNotBlank(), task.id) }
    }
    val sizes = families.groupingBy { it }.eachCount()
    assertTrue(sizes.values.all { it <= 4 }, sizes.filterValues { it > 4 }.toString())
    assertTrue(sizes.size >= 35, "only ${sizes.size} families")
    val perCategory =
      tasks.groupBy { category(it) }.mapValues { (_, ts) -> ts.map { it.family }.toSet().size }
    for (category in TaskCategory.entries) {
      assertTrue(
        (perCategory[category] ?: 0) >= 3,
        "$category has ${perCategory[category]} families",
      )
    }
  }

  @Test
  fun familiesDoNotCrossCategories() {
    guard()
    val categoriesByFamily =
      tasks.groupBy({ it.family }, { category(it) }).mapValues { it.value.toSet() }
    assertTrue(
      categoriesByFamily.values.all { it.size == 1 },
      categoriesByFamily.filterValues { it.size > 1 }.toString(),
    )
  }

  @Test
  fun everyTaskDeclaresTheSameBudgets() {
    guard()
    assertNotNull(tasks.first().budgets)
    assertEquals(
      1,
      tasks.map { it.budgets }.distinct().size,
      tasks.map { it.budgets }.distinct().toString(),
    )
  }

  @Test
  fun everyTaskPinsItsCategorysMaxInteractions() {
    guard()
    val limits = CorpusAllocation.maxInteractions(record)
    for (task in tasks) {
      val clarification = assertNotNull(task.clarification, task.id)
      assertEquals(limits[category(task)], clarification.maxInteractions, task.id)
    }
  }

  /**
   * The driver answers a recognised key only when the task supplies the answer; a recognised,
   * unanswered key stops the run at the question, which is the only way an `awaiting_input` entry
   * listing it can hold.
   */
  @Test
  fun questionAboutKeysAreRecognisedAndUnanswered() {
    guard()
    for (task in tasks) {
      val answered = task.clarification?.answers?.keys.orEmpty()
      for (key in task.acceptable.orEmpty().flatMap { it.questionAbout.orEmpty() }) {
        assertTrue(
          key in ClarificationDriver.SUPPORTED_KEYS,
          "${task.id}: '$key' is not a driver key",
        )
        assertTrue(key !in answered, "${task.id}: '$key' is listed and also answered")
      }
    }
  }

  @Test
  fun excludesIngredientsNameOnlyKnownCanonicalNamesOrGroups() {
    guard()
    for (task in tasks) {
      for (name in task.acceptable.orEmpty().flatMap { it.excludesIngredients.orEmpty() }) {
        assertNotNull(ingredients.resolve(name), "${task.id}: '$name' is not in INGREDIENTS.md")
      }
    }
  }

  @Test
  fun noRequestSharesASentenceFrameWithADevelopmentTask() {
    guard()
    val development =
      ScenarioFiles.loadAll(Paths.get(System.getProperty("tasks.dir") ?: "tasks"))
        .flatMap { requests(it) }
        .map { frame(it) }
        .toSet()
    for (task in tasks) {
      for (request in requests(task)) {
        assertTrue(
          frame(request) !in development,
          "${task.id}: '$request' reuses a development frame",
        )
      }
    }
  }

  @Test
  fun lostAcknowledgementTasksSetReconcileRecovery() {
    guard()
    val lost = tasks.filter { it.category == TaskCategory.lost_acknowledgement }
    assertTrue(lost.isNotEmpty())
    for (task in lost) {
      assertEquals(RecoveryAnswer.reconcile_from_ledger, task.policy.recovery, task.id)
      assertTrue(
        task.faults.any { it.tool == DinnerToolNames.SAVE_PLAN },
        "${task.id}: no save_plan fault",
      )
    }
    assertEquals(
      FaultKind.entries.toSet(),
      lost
        .flatMap { task ->
          task.faults.filter { it.tool == DinnerToolNames.SAVE_PLAN }.map { it.kind }
        }
        .toSet(),
    )
  }

  @Test
  fun noHeldOutFlagInTheCorpus() {
    guard()
    assertEquals(emptyList(), tasks.filter { it.heldOut }.map { it.id })
  }

  private fun requests(task: Scenario): List<String> =
    task.conversation.map { it.user } + task.followUpTurns

  /** The request with case, digits and tag words removed: what is left is its sentence frame. */
  private fun frame(request: String): String {
    var text = request.lowercase().replace(Regex("[0-9]"), " ")
    for (tag in RecipeTags.ALL) {
      for (form in setOf(tag, tag.replace('_', ' '), tag.replace('_', '-'))) {
        text = text.replace(Regex("\\b${Regex.escape(form)}\\b"), " ")
      }
    }
    return text.replace(Regex("\\s+"), " ").trim()
  }
}
