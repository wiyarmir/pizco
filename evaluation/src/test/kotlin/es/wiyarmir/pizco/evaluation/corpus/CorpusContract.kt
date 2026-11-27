package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.evaluation.FaultKind
import es.wiyarmir.pizco.evaluation.RecoveryAnswer
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.live.ClarificationDriver
import es.wiyarmir.pizco.evaluation.live.Stratum
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.evaluation.live.stratum
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The M4.3 corpus rules (M4.3 spec §1) over the corpus in [dir], against its own record: the
 * allocation and every per-task rule.
 */
abstract class CorpusContract(protected val dir: Path) {

  protected val record: String = dir.resolve("CORPUS.md").readText()
  protected val allocation: Map<TaskCategory, Int> = CorpusAllocation.parse(record)
  protected val tasks: List<Scenario> = CorpusFiles.loadAll(dir)
  protected val ingredients: IngredientMap =
    Ingredients.load(dir.resolve("INGREDIENTS.md").readText())

  protected fun category(task: Scenario): TaskCategory = assertNotNull(task.category, task.id)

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
    assertEquals(CorpusAllocation.CORPUS_SIZE, tasks.size)
    assertEquals(allocation, tasks.groupingBy { category(it) }.eachCount())
  }

  @Test
  fun everyTaskHasAcceptableAndNoExpected() {
    for (task in tasks) {
      assertNull(task.expected, "${task.id}: corpus tasks grade through acceptable only")
      assertTrue(assertNotNull(task.acceptable, task.id).isNotEmpty(), task.id)
    }
  }

  @Test
  fun everyTaskHasAFamilyAndFamilyRulesHold() {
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
    val categoriesByFamily =
      tasks.groupBy({ it.family }, { category(it) }).mapValues { it.value.toSet() }
    assertTrue(
      categoriesByFamily.values.all { it.size == 1 },
      categoriesByFamily.filterValues { it.size > 1 }.toString(),
    )
  }

  @Test
  fun everyTaskDeclaresTheSameBudgets() {
    assertNotNull(tasks.first().budgets)
    assertEquals(
      1,
      tasks.map { it.budgets }.distinct().size,
      tasks.map { it.budgets }.distinct().toString(),
    )
  }

  @Test
  fun everyTaskPinsItsCategorysMaxInteractions() {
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
    for (task in tasks) {
      for (name in task.acceptable.orEmpty().flatMap { it.excludesIngredients.orEmpty() }) {
        assertNotNull(ingredients.resolve(name), "${task.id}: '$name' is not in INGREDIENTS.md")
      }
    }
  }

  @Test
  fun lostAcknowledgementTasksSetReconcileRecovery() {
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

  /**
   * After a `lose_persistence_ack` fault the reopened session raises no recovery barrier, so
   * `ScenarioRunner` continues with the next `conversation` entry or ends the run; it sends
   * `followUpTurns` only after a `completed` run. corpus-v1 95, 97 and 100 carry the check-in as
   * their second and last `conversation` entry.
   */
  @Test
  fun theCheckInAfterALostPersistenceAckIsTheSecondConversationEntry() {
    val offending =
      tasks
        .filter { task -> task.faults.any { it.kind == FaultKind.lose_persistence_ack } }
        .filter { it.conversation.size != 2 || it.followUpTurns.isNotEmpty() }
        .map {
          "${it.id} (${it.conversation.size} conversation entries, " +
            "${it.followUpTurns.size} followUpTurns)"
        }
    assertEquals(
      emptyList(),
      offending,
      "A task with a lose_persistence_ack fault must carry its check-in as its second and last " +
        "conversation entry and have no followUpTurns. After this fault the save is committed " +
        "but the session fails with store_error; the runner reopens it and then sends the next " +
        "conversation entry, or ends the attempt if there is none. It sends followUpTurns only " +
        "after a run ends completed, so a check-in there is never sent, the model gets no turn " +
        "after the reopen, and the attempt ends failed(store_error). Every acceptable entry " +
        "requires outcome completed, so such a task can never pass. Move the check-in into " +
        "conversation as the second entry, as corpus-v1 95, 97 and 100 do. Offending tasks:",
    )
  }

  @Test
  fun noHeldOutFlagInTheCorpus() {
    assertEquals(emptyList(), tasks.filter { it.heldOut }.map { it.id })
  }

  protected fun requests(task: Scenario): List<String> =
    task.conversation.map { it.user } + task.followUpTurns
}
