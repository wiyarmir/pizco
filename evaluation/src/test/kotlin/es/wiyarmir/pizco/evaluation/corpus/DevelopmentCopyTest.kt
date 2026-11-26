package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.evaluation.RequestConstraints
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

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
    // Stated in the file, not filled in by a decoding default.
    val stated = buildJsonObject {
      put("maxTurns", 13)
      put("maxToolCalls", 12)
      put("wallDeadlineMillis", 90_000)
      put("maxRepairs", 1)
      put("maxOutputTokens", "uncapped")
    }
    assertEquals(14, pairs.size)
    for ((copyFile, _) in pairs) assertEquals(stated, json(copyFile)["budgets"], copyFile.name)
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
    assertEquals(
      emptyList(),
      reviewGateViolations(dir.resolve("DEVELOPMENT.md").readText(), copies.map { it.id }),
    )
  }

  @Test
  fun aFailedChangeWithoutAPassingRewriteFailsTheGate() {
    val failed =
      log(
        "| t | grading | entry moved | why | author-a | reviewer-b | pass | |",
        "| t | question | entry added | why | author-a | reviewer-b | fail | asks a stated count |",
      )
    assertEquals(
      listOf("t question: its last review is fail, not pass"),
      reviewGateViolations(failed, listOf("t")),
    )

    val selfReviewed =
      failed + "| t | question | rewritten | why | author-a | author-a | pass | |\n"
    assertEquals(
      listOf("t question: reviewed by its author"),
      reviewGateViolations(selfReviewed, listOf("t")),
    )

    val rewritten = failed + "| t | question | rewritten | why | author-a | reviewer-b | pass | |\n"
    assertEquals(emptyList(), reviewGateViolations(rewritten, listOf("t")))
  }

  private fun log(vararg rows: String): String =
    "| ${LOG_HEADER.joinToString(" | ")} |\n" +
      "|${"---|".repeat(LOG_HEADER.size)}\n" +
      rows.joinToString("") { "$it\n" }

  /** One review-log row; [changeId] names the change, and a rewrite of it carries the same id. */
  private data class Row(
    val task: String,
    val changeId: String,
    val change: String,
    val reason: String,
    val author: String,
    val reviewer: String,
    val verdict: String,
    val reviewNote: String,
  ) {
    constructor(
      cells: List<String>
    ) : this(cells[0], cells[1], cells[2], cells[3], cells[4], cells[5], cells[6], cells[7])
  }

  /**
   * Why the review log in [markdown] does not clear the tasks [ids], one message per problem. Every
   * row names one of [ids], has an author, a reviewer other than that author and the verdict `pass`
   * or `fail`. The last row of each (task, change id) is `pass`, so a failed change is cleared only
   * by a later, passing review of its rewrite. Every task has a passing row.
   */
  private fun reviewGateViolations(markdown: String, ids: List<String>): List<String> = buildList {
    val rows = markdownTable(markdown, LOG_HEADER).map { Row(it) }
    for (row in rows) {
      val change = "${row.task} ${row.changeId}"
      if (row.task !in ids) add("$change: names no task")
      if (row.author.isBlank()) add("$change: no author")
      if (row.reviewer.isBlank() || row.reviewer == row.author)
        add("$change: reviewed by its author")
      if (row.verdict != "pass" && row.verdict != "fail") add("$change: verdict '${row.verdict}'")
    }
    for ((key, group) in rows.groupBy { it.task to it.changeId }) {
      val last = group.last().verdict
      if (last != "pass") add("${key.first} ${key.second}: its last review is $last, not pass")
    }
    for (id in ids) if (rows.none { it.task == id && it.verdict == "pass" }) add("$id: no pass")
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

    /** The `DEVELOPMENT.md` review log's columns. */
    val LOG_HEADER: List<String> =
      listOf(
        "task",
        "change id",
        "change",
        "reason",
        "author",
        "reviewer",
        "verdict",
        "review note",
      )

    /** The fields the copy adds to the original's; `expected` is the one it drops. */
    val CORPUS_GRADING: Set<String> = setOf("acceptable", "family", "constraints")
  }
}
