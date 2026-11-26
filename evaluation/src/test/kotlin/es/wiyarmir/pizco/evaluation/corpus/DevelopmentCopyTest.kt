package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.evaluation.RequestConstraints
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import es.wiyarmir.pizco.evaluation.live.ClarificationDriver
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * `evaluation/development-v2/` (M4.4 spec §1.9, decision B3): the corpus-graded copy of the 14
 * development tasks of `evaluation/tasks/`, the selection set. The six legacy held-out tasks are
 * not copied, every request and input field is the original's, and only the grading, the budgets,
 * the family, the version and the request constraints change.
 */
class DevelopmentCopyTest {
  private val dir: Path = Paths.get(System.getProperty("development.dir") ?: "development-v2")
  private val tasksDir: Path = Paths.get(System.getProperty("tasks.dir") ?: "tasks")
  private val corpus2Dir: Path = Paths.get(System.getProperty("corpus2.dir") ?: "corpus-v2")
  private val corpusDir: Path = Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1")

  private val copies: List<Scenario> = CorpusFiles.loadAll(dir)
  private val originals: List<Scenario> = ScenarioFiles.loadAll(tasksDir)
  private val originalsById: Map<String, Scenario> = originals.associateBy { it.id }

  /** The copy's task files and the legacy file of the same name, in name order. */
  private val pairs: List<Pair<Path, Path>> =
    Files.list(dir).use { stream ->
      stream
        .filter { CorpusFiles.TASK_FILE.matches(it.name) }
        .sorted(compareBy { it.name })
        .toList()
        .map { it to tasksDir.resolve(it.name) }
    }

  private fun json(file: Path): JsonObject =
    PizcoJson.parseToJsonElement(file.readText()).jsonObject

  /** The raw subtree, re-encoded by `PizcoJson`; null when the file does not carry the field. */
  private fun encoded(file: JsonObject, field: String): String? =
    file[field]?.let { PizcoJson.encodeToString(JsonElement.serializer(), it) }

  @Test
  fun theCopyHoldsExactlyTheFourteenDevelopmentTasks() {
    val heldOut =
      markdownTable(
          tasksDir.resolve("HELD_OUT.md").readText(),
          listOf("Task id", "Category", "File"),
        )
        .map { it.first() }
        .toSet()
    assertEquals(6, heldOut.size)
    assertEquals(heldOut, originals.filter { it.heldOut }.map { it.id }.toSet())
    val ids = copies.map { it.id }
    assertEquals(originals.filterNot { it.heldOut }.map { it.id }, ids)
    assertEquals(14, ids.size)
    assertEquals(emptySet(), ids.toSet() intersect heldOut)
    assertEquals(
      mapOf(
        TaskCategory.straightforward to 5,
        TaskCategory.ambiguous to 3,
        TaskCategory.missing_recipe to 2,
        TaskCategory.changed_preference to 2,
        TaskCategory.denied_write to 1,
        TaskCategory.lost_acknowledgement to 1,
      ),
      copies.groupingBy { assertNotNull(it.category, it.id) }.eachCount(),
    )
  }

  @Test
  fun preservedFieldsAreEqualToTheOriginals() {
    assertEquals(14, pairs.size)
    for ((copyFile, originalFile) in pairs) {
      val copy = json(copyFile)
      val original = json(originalFile)
      for (field in PRESERVED) {
        assertEquals(encoded(original, field), encoded(copy, field), "${copyFile.name}: $field")
      }
      assertEquals(
        original.keys - "expected" + CORPUS_GRADING,
        copy.keys,
        "${copyFile.name}: a field was added or dropped",
      )
    }
  }

  @Test
  fun everyTaskGradesThroughAcceptableWithFiveStatedBudgets() {
    assertEquals(14, copies.size)
    assertEquals(emptyList(), CorpusRules.acceptableViolations(copies))
    assertEquals(emptyList(), CorpusRules.budgetViolations(copies))
    assertEquals(emptyList(), CorpusRules.revisionViolations(copies))
    for (task in copies) assertEquals(CorpusRules.M44_BUDGETS, task.budgets, task.id)
  }

  /**
   * An `awaiting_input` entry holds only when the run stops at the question, which the driver does
   * only for a recognised key the task leaves unanswered.
   */
  @Test
  fun questionAboutKeysAreRecognisedAndUnanswered() {
    for (task in copies) {
      val answered = task.clarification?.answers?.keys.orEmpty()
      for (key in task.acceptable.orEmpty().flatMap { it.questionAbout.orEmpty() }) {
        assertTrue(key in ClarificationDriver.SUPPORTED_KEYS, "${task.id}: '$key' is not a key")
        assertTrue(key !in answered, "${task.id}: '$key' is listed and also answered")
      }
    }
  }

  @Test
  fun familyIsTheTaskIdAndVersionIsBumped() {
    assertEquals(14, copies.size)
    for (task in copies) {
      val original = originalsById.getValue(task.id)
      assertEquals(task.id, task.family, task.id)
      assertEquals(original.version + 1, task.version, task.id)
    }
  }

  @Test
  fun everyTaskStatesItsRequestConstraints() {
    val ingredients = Ingredients.load(corpusDir.resolve("INGREDIENTS.md").readText())
    assertEquals(emptyList(), CorpusRules.constraintsViolations(copies, ingredients))
    val sidecar: Map<String, RequestConstraints> =
      PizcoJson.decodeFromString(corpus2Dir.resolve("PRIOR-CONSTRAINTS.json").readText())
    assertEquals(14, copies.size)
    for (task in copies) {
      assertEquals(assertNotNull(sidecar["tasks/${task.id}"], task.id), task.constraints, task.id)
    }
  }

  @Test
  fun theCopyLoadsUnderTheCampaignLoader() {
    assertEquals(14, CorpusFiles.loadAll(dir).size)
  }

  @Test
  fun everyGradingChangeHasAReviewRowByAnotherSession() {
    val rows =
      markdownTable(
        dir.resolve("DEVELOPMENT.md").readText(),
        listOf("task", "change", "reason", "author", "reviewer", "verdict"),
      )
    val ids = copies.map { it.id }
    assertEquals(emptyList(), rows.map { it[0] }.filter { it !in ids }, "rows naming no task")
    for (row in rows) {
      val (task, _, _, author, reviewer, verdict) = Row(row)
      assertTrue(author.isNotBlank(), "$task: no author")
      assertTrue(reviewer.isNotBlank() && reviewer != author, "$task: reviewed by its author")
      assertTrue(verdict == "pass" || verdict == "fail", "$task: verdict '$verdict'")
    }
    val passed = rows.map { Row(it) }.filter { it.verdict == "pass" && it.reviewer != it.author }
    assertEquals(emptyList(), ids.filter { id -> passed.none { it.task == id } })
  }

  private data class Row(
    val task: String,
    val change: String,
    val reason: String,
    val author: String,
    val reviewer: String,
    val verdict: String,
  ) {
    constructor(
      cells: List<String>
    ) : this(cells[0], cells[1], cells[2], cells[3], cells[4], cells[5])
  }

  private companion object {
    /** Every request and input field of §1.9, plus the legacy id: unchanged byte for byte. */
    val PRESERVED: List<String> =
      listOf(
        "id",
        "conversation",
        "followUpTurns",
        "initialState",
        "policy",
        "faults",
        "clarification",
        "servingsStated",
        "category",
        "catalogue",
        "baseline",
      )

    /** The fields the copy adds to the original's; `expected` is the one it drops. */
    val CORPUS_GRADING: Set<String> = setOf("acceptable", "family", "constraints")
  }
}
