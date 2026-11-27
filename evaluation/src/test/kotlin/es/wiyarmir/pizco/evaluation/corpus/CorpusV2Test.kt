package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.evaluation.RequestConstraints
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `evaluation/corpus-v2/` (M4.4 spec §6): the M4.3 rules of [CorpusContract], the M4.4 task rules
 * of [CorpusRules], freshness against the prior sets (§6.2) and the outcome-free records the
 * authoring roles receive.
 */
class CorpusV2Test : CorpusContract(Paths.get(System.getProperty("corpus2.dir") ?: "corpus-v2")) {

  private val corpusV1Dir: Path = Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1")
  private val smokeDir: Path =
    Paths.get(System.getProperty("repo.dir") ?: "..").resolve("evaluation").resolve("smoke-v1")
  private val corpusV1: List<Scenario> = CorpusFiles.loadAll(corpusV1Dir)
  private val development: List<Scenario> =
    ScenarioFiles.loadAll(Paths.get(System.getProperty("tasks.dir") ?: "tasks"))
  private val sidecar: Map<String, RequestConstraints> =
    PizcoJson.decodeFromString(dir.resolve("PRIOR-CONSTRAINTS.json").readText())

  /**
   * The prior sets present in the tree: corpus-v1, `evaluation/tasks` and, once it exists, the
   * smoke set.
   */
  private fun prior(): Map<String, List<Scenario>> {
    val sets = linkedMapOf("corpus-v1" to corpusV1, "tasks" to development)
    if (Files.isDirectory(smokeDir))
      sets["smoke-v1"] = CorpusFiles.loadAll(smokeDir, graded = false)
    return sets
  }

  /**
   * [CorpusRules.constraintsViolations] of one sidecar entry, on a stand-in task named by [key].
   */
  private fun violations(key: String, constraints: RequestConstraints): List<String> =
    CorpusRules.constraintsViolations(
      listOf(
        Scenario(
          id = key,
          version = 1,
          catalogue = "recipes-v1",
          conversation = emptyList(),
          constraints = constraints,
        )
      ),
      ingredients,
    )

  @Test
  fun ingredientsAreCorpusV1s() {
    assertContentEquals(
      corpusV1Dir.resolve("INGREDIENTS.md").readBytes(),
      dir.resolve("INGREDIENTS.md").readBytes(),
    )
  }

  @Test
  fun priorConstraintsCoverEveryPriorTaskExactlyOnce() {
    val expected = corpusV1.map { "corpus-v1/${it.id}" } + development.map { "tasks/${it.id}" }
    assertEquals(100 + 20, expected.toSet().size)
    assertEquals(expected.toSet(), sidecar.keys)
  }

  @Test
  fun priorConstraintsAreCanonical() {
    assertEquals(
      emptyList(),
      sidecar.flatMap { (key, constraints) -> violations(key, constraints) },
    )
  }

  @Test
  fun deniedVegetarianSaveRecordsItsRequestedConstraints() {
    assertEquals(
      RequestConstraints(tags = listOf("vegetarian"), count = 3, servings = 2),
      sidecar["tasks/denied-vegetarian-save"],
    )
  }

  @Test
  fun theOverlapReferenceIsCurrent() {
    val definitions = Overlap.familyDefinitions(corpusV1Dir.resolve("CORPUS.md").readText())
    assertEquals(
      Overlap.reference(prior(), sidecar, definitions),
      dir.resolve("OVERLAP.md").readText(),
      "regenerate with -Doverlap.generate=true",
    )
  }

  @Test
  fun everyTaskStatesTheFiveBudgets() {
    assertEquals(emptyList(), CorpusRules.budgetViolations(tasks))
  }

  @Test
  fun everyTaskStatesItsRequestConstraints() {
    assertEquals(emptyList(), CorpusRules.constraintsViolations(tasks, ingredients))
  }

  @Test
  fun revisionWhereASaveIsExpected() {
    assertEquals(emptyList(), CorpusRules.revisionViolations(tasks))
  }

  @Test
  fun acceptablePresentExpectedAbsent() {
    assertEquals(emptyList(), CorpusRules.acceptableViolations(tasks))
  }

  @Test
  fun familyIdsAreDisjointFromCorpusV1() {
    val v1Families = corpusV1.mapNotNull { it.family }.toSet()
    assertEquals(emptySet(), tasks.mapNotNull { it.family }.toSet() intersect v1Families)
  }

  @Test
  fun noSignatureCollidesWithAnyPriorSet() {
    for ((set, priorTasks) in prior()) {
      assertEquals(
        emptyList(),
        Overlap.signatureCollisions(tasks, mapOf(set to priorTasks), sidecar),
        set,
      )
    }
  }

  @Test
  fun noFrameSharedWithAnyPriorSetOrWithinTheCorpus() {
    assertEquals(emptyList(), Overlap.frameCollisions(tasks, prior()))
  }

  @Test
  fun wordSharesInCorpusMdAreCurrent() {
    assertWordSharesRow("corpus-v2", tasks)
  }

  @Test
  fun corpusV1WordSharesInCorpusMdAreCurrent() {
    assertWordSharesRow("corpus-v1", corpusV1)
  }

  private fun assertWordSharesRow(corpus: String, corpusTasks: List<Scenario>) {
    val rows =
      markdownTable(record, listOf("corpus", "requests", "with a tag word", "with a title word"))
        .associate { it.first() to it.drop(1) }
    val shares = Overlap.wordShares(corpusTasks)
    assertEquals(
      listOf(shares.requests, shares.withTagWord, shares.withTitleWord).map { it.toString() },
      rows[corpus],
      corpus,
    )
  }

  @Test
  fun everyTaskHasAReviewRowAndEveryFamilyAnOverlapRow() {
    val reviewed =
      markdownTable(
          record,
          listOf("task", "author", "reviewer", "exposure", "bias check", "verdict", "note"),
        )
        .map { it.first() }
        .toSet()
    assertEquals(emptyList(), tasks.map { it.id }.filter { it !in reviewed })
    val overlapReviewed =
      markdownTable(
          record,
          listOf(
            "family",
            "nearest corpus-v1",
            "nearest development",
            "nearest smoke",
            "why the problem differs",
            "verdict",
          ),
        )
        .map { it.first() }
        .toSet()
    val families = tasks.mapNotNull { it.family }.distinct()
    assertTrue(families.isNotEmpty())
    assertEquals(emptyList(), families.filter { it !in overlapReviewed })
  }

  /**
   * Under `STATE_DEPENDENT_TOOLS` the save gate offers `save_plan` only once servings are known
   * (`SaveGate`: `servingsStated` or an answered `servings` question). A request leaves the
   * headcount open when it states no servings and either no stored plan holds them or the task is
   * an ambiguous one whose clarification answers the servings. corpus-v1 follows the same rule on
   * its sidecar constraints (`PRIOR-CONSTRAINTS.json`), since its task files carry none.
   */
  private fun headcountOpen(task: Scenario, constraints: RequestConstraints?): Boolean =
    constraints?.servings == null &&
      (task.initialState.plans.isEmpty() ||
        (task.category == TaskCategory.ambiguous &&
          task.clarification?.answers?.containsKey("servings") == true))

  private fun servingsStatedViolations(open: (Scenario) -> Boolean, of: List<Scenario>): String? {
    val shouldBeFalse = of.filter { open(it) && it.servingsStated }.map { it.id }
    val shouldBeTrue = of.filter { !open(it) && !it.servingsStated }.map { it.id }
    if (shouldBeFalse.isEmpty() && shouldBeTrue.isEmpty()) return null
    return "A task sets \"servingsStated\": false exactly when its request leaves the headcount " +
      "open: constraints.servings is null and either the task has no initial plan, or its " +
      "category is ambiguous and clarification.answers has a \"servings\" key. Under the " +
      "state_dependent tools variant the save gate offers save_plan only once servings is " +
      "stated or a servings question has been answered, and servingsStated defaults to true, " +
      "so a task that leaves the headcount open and omits \"servingsStated\": false is offered " +
      "save_plan before its servings question is answered. A task whose servings the request " +
      "states, or a stored plan holds, keeps the default. " +
      "Add \"servingsStated\": false to: $shouldBeFalse. Remove it from: $shouldBeTrue."
  }

  @Test
  fun servingsStatedIsFalseExactlyWhenTheRequestLeavesTheHeadcountOpen() {
    val message = servingsStatedViolations({ headcountOpen(it, it.constraints) }, tasks)
    assertTrue(message == null, message)
  }

  @Test
  fun corpusV1SetsServingsStatedByTheSameRule() {
    val message =
      servingsStatedViolations({ headcountOpen(it, sidecar["corpus-v1/${it.id}"]) }, corpusV1)
    assertTrue(message == null, message)
  }
}
