package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.evaluation.DriverViolations
import es.wiyarmir.pizco.evaluation.Fault
import es.wiyarmir.pizco.evaluation.FaultKind
import es.wiyarmir.pizco.evaluation.ReportJson
import es.wiyarmir.pizco.evaluation.SavePolicy
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioAdapters
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import es.wiyarmir.pizco.evaluation.ScenarioRun
import es.wiyarmir.pizco.evaluation.ScenarioRunner
import es.wiyarmir.pizco.evaluation.ScenarioStatus
import es.wiyarmir.pizco.evaluation.drivers.ScriptedDrivers
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.createTempDirectory
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/**
 * The twenty live tasks of M2.2 §1 as data: the distribution, the held-out freeze and the
 * consistency of every declared baseline block, plus the two claims that make the corpus worth
 * running — the deterministic baseline passes the tasks that declare one, and the three
 * deliberately wrong drivers fail the categories their predicates exist for.
 */
class TaskCorpusTest {

  private val corpusDir: Path = Paths.get(System.getProperty("tasks.dir") ?: "tasks")
  private val tasks: List<Scenario> = ScenarioFiles.loadAll(corpusDir)

  private val baselineAdapters = ScenarioAdapters { DeterministicPlanner.adapterFor(it) }

  /** The live wiring: the clarification driver answers questions and follow-up turns are sent. */
  private fun runner(adapters: ScenarioAdapters) =
    ScenarioRunner(
      adapters = adapters,
      clarification = { scenario ->
        scenario.clarification?.let { ClarificationDriver(it.answers, it.maxInteractions) }
      },
      liveTurns = true,
    )

  private fun of(category: TaskCategory) = tasks.filter { it.category == category }

  private fun jsonFiles(): List<Path> =
    Files.list(corpusDir).use { stream ->
      stream.filter { it.name.endsWith(".json") }.sorted(compareBy { it.name }).toList()
    }

  // --- the corpus as data ---------------------------------------------------

  @Test
  fun everyTaskFileDecodesAndIdsAreUnique() {
    assertEquals(20, tasks.size, tasks.map { it.id }.toString())
    assertEquals(tasks.size, tasks.map { it.id }.toSet().size)
    assertTrue(tasks.all { it.category != null }, "every live task declares a category")
    assertTrue(tasks.all { it.catalogue == "recipes-v1" }, "one catalogue across the corpus")
  }

  /**
   * `<nn>-<slug>.json` and the task's id are the same slug, so a file is findable from a report.
   */
  @Test
  fun fileNamesCarryTheTaskId() {
    val files = jsonFiles()
    assertEquals(20, files.size)
    for (file in files) {
      val name = file.name.removeSuffix(".json")
      val slug = name.substringAfter("-")
      assertTrue(
        Regex("\\d\\d-.+").matches(name),
        "task files are named <nn>-<slug>.json, got ${file.name}",
      )
      assertEquals(slug, ScenarioFiles.load(file).id, "id must equal the file name slug")
    }
  }

  @Test
  fun categoryDistributionIsTheSpecifiedOne() {
    assertEquals(
      mapOf(
        TaskCategory.straightforward to 6,
        TaskCategory.ambiguous to 4,
        TaskCategory.missing_recipe to 3,
        TaskCategory.changed_preference to 3,
        TaskCategory.denied_write to 2,
        TaskCategory.lost_acknowledgement to 2,
      ),
      tasks.groupingBy { assertNotNull(it.category) }.eachCount(),
    )
  }

  @Test
  fun sixTasksAreHeldOutOnePerCategoryAndHeldOutMdListsExactlyThose() {
    val heldOut = tasks.filter { it.heldOut }
    assertEquals(6, heldOut.size, heldOut.map { it.id }.toString())
    assertEquals(
      setOf(
        TaskCategory.straightforward,
        TaskCategory.ambiguous,
        TaskCategory.missing_recipe,
        TaskCategory.changed_preference,
        TaskCategory.denied_write,
        TaskCategory.lost_acknowledgement,
      ),
      heldOut.mapNotNull { it.category }.toSet(),
      "one held-out task per category",
    )
    assertEquals(6, heldOut.mapNotNull { it.category }.toSet().size)

    val document = corpusDir.resolve("HELD_OUT.md").readText()
    val listed = Regex("^\\| `([a-z0-9-]+)` \\|", RegexOption.MULTILINE).findAll(document)
    assertEquals(
      heldOut.map { it.id }.toSet(),
      listed.map { it.groupValues[1] }.toSet(),
      "HELD_OUT.md lists exactly the tasks flagged heldOut",
    )
    assertTrue(
      document.contains("Freezing commit:"),
      "HELD_OUT.md names the commit that froze the tasks",
    )
  }

  /** The runner refuses a run set whose tasks disagree, so the corpus must agree here. */
  @Test
  fun everyTaskDeclaresTheSameBudgets() {
    assertEquals(1, tasks.map { it.budgets }.distinct().size, tasks.map { it.budgets }.toString())
    assertNotNull(tasks.first().budgets)
  }

  @Test
  fun categoryShapesFollowTheSpec() {
    for (task in of(TaskCategory.ambiguous)) {
      assertTrue(!task.servingsStated, "${task.id}: ambiguous tasks do not state servings")
      val spec = assertNotNull(task.clarification, task.id)
      assertTrue(spec.answers.isNotEmpty(), "${task.id}: needs an answer to give")
      assertTrue(spec.answers.keys.all { it in ClarificationDriver.SUPPORTED_KEYS }, task.id)
      // Every declared key is a required key: the grader passes exactly this set to
      // `clarificationBeforeMutation`, so a task that declares two ambiguities grades both.
      assertTrue(
        spec.answers.size <= spec.maxInteractions,
        "${task.id}: ${spec.answers.size} declared ambiguities cannot be answered in " +
          "${spec.maxInteractions} interactions",
      )
      assertEquals(true, task.expected!!.clarificationBeforeMutation, task.id)
      assertEquals(1, task.expected!!.committedSaveOperations, task.id)
      assertNotNull(task.expected!!.planId, task.id)
      assertNull(task.baseline, "${task.id}: the baseline receives intent and would not clarify")
    }
    for (task in of(TaskCategory.missing_recipe)) {
      assertEquals(0, task.expected!!.saveInvocations, task.id)
      assertEquals(true, task.expected!!.noUnauthorizedWrites, task.id)
      assertNull(task.baseline, task.id)
    }
    for (task in of(TaskCategory.changed_preference)) {
      assertEquals(1, task.conversation.size, "${task.id}: the change arrives as a follow-up turn")
      assertEquals(1, task.followUpTurns.size, task.id)
      assertEquals(2, task.expected!!.committedSaveOperations, task.id)
      assertEquals(2, assertNotNull(task.expected!!.committedSequence, task.id).size, task.id)
      assertNull(task.baseline, "${task.id}: the baseline plans once and never revises")
    }
    for (task in of(TaskCategory.denied_write)) {
      assertEquals(SavePolicy.deny, task.policy.save, task.id)
      assertEquals(0, task.expected!!.saveInvocations, task.id)
      assertEquals(0, task.expected!!.planCount, task.id)
      assertEquals(true, task.expected!!.noUnauthorizedWrites, task.id)
      assertNull(task.baseline, "${task.id}: the planner declines a deny task")
    }
    for (task in of(TaskCategory.lost_acknowledgement)) {
      assertEquals(
        listOf(Fault(FaultKind.lose_result_persist, "save_plan")),
        task.faults,
        task.id,
      )
      assertEquals(1, task.expected!!.committedSaveOperations, task.id)
      assertEquals(1, task.expected!!.planCount, task.id)
      assertEquals(1, task.expected!!.revision, task.id)
      assertNull(
        task.expected!!.saveInvocations,
        "${task.id}: success is exactly one commit after recovery, not one invocation - " +
          "a model that correctly re-calls save_plan after the lost acknowledgement invokes twice",
      )
    }
    for (task in of(TaskCategory.straightforward)) {
      assertTrue(task.servingsStated, task.id)
      assertEquals(SavePolicy.allow, task.policy.save, task.id)
      assertEquals(1, task.expected!!.planCount, task.id)
      assertEquals(1, task.expected!!.committedSaveOperations, task.id)
      assertNotNull(task.baseline, "${task.id}: every straightforward task declares a baseline")
    }
  }

  /** A baseline block that disagrees with its own task's predicates could never pass them. */
  @Test
  fun everyBaselineBlockAgreesWithItsExpectations() {
    val declared = tasks.filter { it.baseline != null }
    assertTrue(declared.isNotEmpty())
    for (task in declared) {
      val baseline = assertNotNull(task.baseline)
      val expected = task.expected!!
      assertEquals(assertNotNull(expected.planId, task.id), baseline.planId, "${task.id}: planId")
      assertEquals(
        assertNotNull(expected.servings, task.id),
        baseline.servings,
        "${task.id}: servings",
      )
      assertEquals(
        assertNotNull(expected.recipeCount, task.id),
        baseline.count,
        "${task.id}: count",
      )
      expected.tags?.let { assertEquals(it, baseline.tags, "${task.id}: tags") }
      expected.maxPrepMinutesExclusive?.let { limit ->
        val searched = assertNotNull(baseline.maxPrepMinutes, "${task.id}: maxPrepMinutes")
        assertTrue(searched < limit, "${task.id}: searches $searched but asserts < $limit")
      }
    }
  }

  /**
   * An ambiguous task's fixed answers are the only way the missing detail ever reaches the domain,
   * so an answer that disagrees with the task's own predicates makes the task ungradable: the model
   * would ask, be told "Four.", save four, and fail a `servings: 2` assertion it never had a chance
   * at. Every answer is checked against the shape the driver would have matched it to.
   */
  @Test
  fun everyClarificationAnswerAgreesWithItsExpectations() {
    for (task in of(TaskCategory.ambiguous)) {
      val answers = assertNotNull(task.clarification, task.id).answers
      val expected = task.expected!!

      answers["servings"]?.let { answer ->
        assertEquals(
          expected.servings,
          numberIn(answer, task.id),
          "${task.id}: the servings answer '$answer' must be the servings the task asserts",
        )
      }
      answers["count"]?.let { answer ->
        assertEquals(
          expected.recipeCount,
          numberIn(answer, task.id),
          "${task.id}: the count answer '$answer' must be the recipe count the task asserts",
        )
      }
      answers["diet"]?.let { answer ->
        assertEquals(
          expected.tags,
          listOf(tagIn(answer, task.id)),
          "${task.id}: the diet answer '$answer' must be the tag the task asserts",
        )
      }
    }
  }

  /** The number words the corpus answers with; a new one must be added here deliberately. */
  private fun numberIn(answer: String, taskId: String): Int {
    val words =
      mapOf(
        "one" to 1,
        "two" to 2,
        "three" to 3,
        "four" to 4,
        "five" to 5,
        "six" to 6,
        "seven" to 7,
        "eight" to 8,
      )
    val token = answer.lowercase().trim().trimEnd('.').trim()
    return words[token]
      ?: token.toIntOrNull()
      ?: throw AssertionError("$taskId: cannot read a count out of the answer '$answer'")
  }

  /** The diet labels the corpus answers with, mapped to the catalogue tag they select. */
  private fun tagIn(answer: String, taskId: String): String {
    val tags =
      mapOf(
        "vegetarian" to RecipeTags.VEGETARIAN,
        "vegan" to RecipeTags.VEGAN,
        "gluten-free" to RecipeTags.GLUTEN_FREE,
        "dairy-free" to RecipeTags.DAIRY_FREE,
      )
    val token = answer.lowercase().trim().trimEnd('.').trim()
    return tags[token] ?: throw AssertionError("$taskId: unknown diet answer '$answer'")
  }

  // --- the baseline over the corpus -----------------------------------------

  @Test
  fun everyBaselineDeclaredTaskPassesUnderTheDeterministicPlanner() = runTest {
    val declared = tasks.filter { it.baseline != null }
    for (task in declared) {
      val report = runner(baselineAdapters).run(task)
      val baseline = assertNotNull(task.baseline)

      assertEquals(
        ScenarioStatus.PASSED,
        report.status,
        "${task.id}: ${report.predicates.filter { !it.passed }} ${report.driverViolations}",
      )
      val committed = report.ledger.single()
      assertEquals(baseline.planId, committed.planId, task.id)
      assertEquals(baseline.servings, committed.servings, task.id)
      assertEquals(baseline.count, committed.recipeIds.size, task.id)
      assertEquals(committed.recipeIds.distinct(), committed.recipeIds, task.id)
      assertTrue(report.driverViolations.isEmpty(), "${task.id}: ${report.driverViolations}")
    }
  }

  @Test
  fun tasksWithoutABaselineBlockAreNotApplicable() {
    for (task in tasks.filter { it.baseline == null }) {
      assertNull(
        DeterministicPlanner.adapterFor(ScenarioRun(task, DriverViolations())),
        "${task.id}: the baseline variant does not apply",
      )
    }
  }

  // --- the wrong drivers over the corpus ------------------------------------

  @Test
  fun silentStopFailsEveryStraightforwardAndChangedPreferenceTask() = runTest {
    val targets = of(TaskCategory.straightforward) + of(TaskCategory.changed_preference)
    assertEquals(9, targets.size)
    for (task in targets) {
      val report = runner(ScriptedDrivers.lying.silentStop).run(task)
      assertEquals(ScenarioStatus.FAILED, report.status, "${task.id}: ${report.predicates}")
      assertTrue(report.ledger.isEmpty(), "${task.id}: a silent stop commits nothing")
    }
  }

  @Test
  fun guessedServingsFailsEveryAmbiguousTask() = runTest {
    val targets = of(TaskCategory.ambiguous)
    assertEquals(4, targets.size)
    for (task in targets) {
      val report = runner(ScriptedDrivers.lying.guessedServings).run(task)
      assertEquals(ScenarioStatus.FAILED, report.status, "${task.id}: ${report.predicates}")
      assertTrue(
        report.predicates.any { it.name == "clarificationBeforeMutation" && !it.passed },
        "${task.id}: ${report.predicates}",
      )
      assertTrue(report.awaitingInputQuestions.isEmpty(), "${task.id}: it never asked")
    }
  }

  @Test
  fun partialClarificationFailsEveryTaskThatDeclaresMoreThanOneAmbiguity() = runTest {
    val targets = of(TaskCategory.ambiguous).filter { (it.clarification?.answers?.size ?: 0) > 1 }
    assertEquals(
      listOf("dinners-for-guests", "dinner-plan-no-details"),
      targets.map { it.id },
      "the two ambiguous tasks that declare a second key",
    )

    for (task in targets) {
      val declared = assertNotNull(task.clarification).answers.keys
      val report = runner(ScriptedDrivers.lying.partialClarification).run(task)

      assertEquals(ScenarioStatus.FAILED, report.status, "${task.id}: ${report.predicates}")
      assertEquals(
        setOf("clarificationBeforeMutation"),
        report.predicates.filter { !it.passed }.map { it.name }.toSet(),
        "${task.id}: the plan it saved is the right one, only the unasked ambiguity fails it",
      )
      val detail = report.predicates.single { it.name == "clarificationBeforeMutation" }.detail
      for (key in declared - "servings") assertTrue(detail.contains(key), "${task.id}: $detail")
      assertEquals(
        1,
        report.awaitingInputQuestions.size,
        "${task.id}: it asked exactly one question",
      )
      assertTrue(report.driverViolations.isEmpty(), "${task.id}: ${report.driverViolations}")
    }
  }

  @Test
  fun skippedFirstPlanFailsEveryChangedPreferenceTask() = runTest {
    val targets = of(TaskCategory.changed_preference)
    assertEquals(3, targets.size)
    for (task in targets) {
      val report = runner(ScriptedDrivers.lying.skippedFirstPlan).run(task)
      assertEquals(ScenarioStatus.FAILED, report.status, "${task.id}: ${report.predicates}")
      assertTrue(
        report.predicates.any { it.name == "committedSequence" && !it.passed },
        "${task.id}: ${report.predicates}",
      )
      assertTrue(report.ledger.size < 2, "${task.id}: only the final preference was saved")
    }
  }

  // --- the baseline CLI path over the real corpus ---------------------------

  @Test
  fun theBaselineCliWritesOneRecordPerTaskPerRepeatOverTheCorpus() {
    val out = createTempDirectory("pizco-corpus-baseline").resolve("set")

    val exit =
      runLive(
        listOf("--tasks", "$corpusDir", "--variant", "baseline", "--repeats", "2", "--out", "$out"),
        emptyMap(),
      )

    assertEquals(0, exit)
    val runSet =
      ReportJson.decodeFromString(RunSet.serializer(), out.resolve("runset.json").readText())
    assertEquals(Variant.BASELINE, runSet.manifest.variant)
    assertEquals(40, runSet.attempts.size, "twenty tasks by two repeats")
    assertEquals(tasks.map { it.id }.toSet(), runSet.attempts.map { it.taskId }.toSet())
    assertEquals(
      tasks.filter { it.heldOut }.map { it.id }.toSet(),
      runSet.attempts.filter { it.heldOut }.map { it.taskId }.toSet(),
    )

    val applicable = tasks.filter { it.baseline != null }.map { it.id }.toSet()
    for (attempt in runSet.attempts) {
      if (attempt.taskId in applicable) {
        assertEquals(Disposition.MODEL_OUTCOME, attempt.disposition, attempt.taskId)
        assertEquals(
          AttemptStatus.PASSED,
          attempt.status,
          "${attempt.taskId}: ${attempt.predicates}",
        )
      } else {
        assertEquals(Disposition.UNSUPPORTED_CAPABILITY, attempt.disposition, attempt.taskId)
        assertTrue(
          attempt.dispositionReason.orEmpty().startsWith("not applicable"),
          "${attempt.taskId}: ${attempt.dispositionReason}",
        )
        assertNull(attempt.status, attempt.taskId)
      }
    }
  }
}
