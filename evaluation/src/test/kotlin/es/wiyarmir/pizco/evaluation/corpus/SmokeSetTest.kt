package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.evaluation.RequestConstraints
import es.wiyarmir.pizco.evaluation.SavePolicy
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import es.wiyarmir.pizco.evaluation.live.ClarificationSpec
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `evaluation/smoke-v1/` (M4.4 spec §1.10): four fresh, never-scored tasks for the live integration
 * checks of smoke mode, each on its own integration path, with the five budgets and outcome-free
 * request constraints, and fresh against every prior set.
 */
class SmokeSetTest {
  private val dir: Path = Paths.get(System.getProperty("smoke.dir") ?: "smoke-v1")
  private val corpusDir: Path = Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1")
  private val corpus2Dir: Path = Paths.get(System.getProperty("corpus2.dir") ?: "corpus-v2")
  private val tasksDir: Path = Paths.get(System.getProperty("tasks.dir") ?: "tasks")
  private val developmentDir: Path =
    Paths.get(System.getProperty("development.dir") ?: "development-v2")

  private val smoke: List<Scenario> = CorpusFiles.loadAll(dir, graded = false)
  private val ingredients: IngredientMap =
    Ingredients.load(corpusDir.resolve("INGREDIENTS.md").readText())
  private val sidecar: Map<String, RequestConstraints> =
    PizcoJson.decodeFromString(corpus2Dir.resolve("PRIOR-CONSTRAINTS.json").readText())

  /** Every set the smoke set must be fresh against: corpus-v1, the 20 task files and their copy. */
  private val prior: Map<String, List<Scenario>> =
    linkedMapOf(
      "corpus-v1" to CorpusFiles.loadAll(corpusDir),
      "tasks" to ScenarioFiles.loadAll(tasksDir),
      "development-v2" to CorpusFiles.loadAll(developmentDir),
    )

  private fun request(task: Scenario): String = task.conversation.first().user

  private fun names(text: String, word: String): Boolean =
    Regex("\\b${Regex.escape(word)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)

  @Test
  fun fourUngradedTasks() {
    val files =
      Files.list(dir).use { stream ->
        stream.filter { CorpusFiles.TASK_FILE.matches(it.name) }.map { it.name }.sorted().toList()
      }
    assertEquals(listOf("01-", "02-", "03-", "04-"), files.map { it.take(3) })
    assertEquals(files.map { it.removeSuffix(".json") }, smoke.map { it.id })
    for (task in smoke) {
      assertEquals(null, task.expected, task.id)
      assertEquals(null, task.acceptable, task.id)
      assertEquals("recipes-v1", task.catalogue, task.id)
      assertNotNull(task.category, task.id)
      assertEquals(SavePolicy.allow, task.policy.save, task.id)
      assertEquals(ClarificationSpec(emptyMap(), 2), task.clarification, task.id)
      assertEquals(1, task.conversation.size, task.id)
      assertEquals(emptyList(), task.followUpTurns, task.id)
      assertEquals(emptyList(), task.initialState.plans, task.id)
      assertEquals(emptyList(), task.faults, task.id)
    }
  }

  @Test
  fun everyTaskStatesTheFiveBudgets() {
    assertEquals(4, smoke.size)
    assertEquals(emptyList(), CorpusRules.budgetViolations(smoke))
  }

  @Test
  fun everyTaskStatesItsRequestConstraints() {
    assertEquals(4, smoke.size)
    assertEquals(emptyList(), CorpusRules.constraintsViolations(smoke, ingredients))
  }

  @Test
  fun smokeIdsAreDisjointFromEveryPriorSet() {
    assertEquals(4, smoke.map { it.id }.toSet().size)
    for ((set, tasks) in prior) {
      assertEquals(
        emptySet(),
        smoke.map { it.id }.toSet() intersect tasks.map { it.id }.toSet(),
        set,
      )
    }
  }

  @Test
  fun noSmokeRequestSharesAFrameWithTheDevelopmentLegacyHeldOutOrCorpusV1Requests() {
    assertEquals(4, smoke.size)
    assertEquals(emptyList(), Overlap.frameCollisions(smoke, prior))
  }

  /** The prior sets resolve their constraints through the sidecar or their own files. */
  @Test
  fun noSmokeSignatureCollidesWithAPriorSetOrAnotherSmokeTask() {
    assertEquals(4, smoke.size)
    assertEquals(emptyList(), Overlap.signatureCollisions(smoke, prior, sidecar))
    val signatures = smoke.map { Overlap.signature(it, assertNotNull(it.constraints, it.id)) }
    assertEquals(smoke.size, signatures.toSet().size, signatures.toString())
  }

  @Test
  fun theFourTasksCoverTheirIntegrationPaths() {
    assertEquals(4, smoke.size)
    val (tagWord, ingredient, missingDish, save) = smoke
    val recipes = RecipeCatalogues.V1.recipes

    // 1: a canonical tag word in the request, recorded as that tag (B's hint, C's tag match).
    val tags =
      RecipeTags.ALL.filter { tag ->
        setOf(tag, tag.replace('_', ' '), tag.replace('_', '-')).any { names(request(tagWord), it) }
      }
    assertTrue(tags.isNotEmpty(), request(tagWord))
    assertEquals(tags, assertNotNull(tagWord.constraints).tags)

    // 2: an ingredient of at least one available recipe, so the query matches and B gives no hint.
    assertTrue(names(request(ingredient), NAMED_INGREDIENT), request(ingredient))
    assertTrue(
      recipes.any { recipe ->
        recipe.available &&
          recipe.ingredients.any { it.name.lowercase().contains(NAMED_INGREDIENT) }
      }
    )

    // 3: a dish no title, ingredient or tag of recipes-v1 contains, available or not.
    assertEquals(TaskCategory.missing_recipe, missingDish.category)
    assertTrue(names(request(missingDish), MISSING_DISH), request(missingDish))
    assertEquals(
      emptyList(),
      recipes
        .filter { recipe ->
          (listOf(recipe.title) + recipe.ingredients.map { it.name } + recipe.tags).any {
            it.lowercase().contains(MISSING_DISH)
          }
        }
        .map { it.id.value },
    )

    // 4: a save under a named plan id, with the servings and the count stated.
    assertTrue(names(request(save), SAVED_PLAN_ID), request(save))
    val constraints = assertNotNull(save.constraints)
    assertNotNull(constraints.count, save.id)
    assertNotNull(constraints.servings, save.id)
    val priorPlanIds =
      prior.values
        .flatten()
        .flatMap { task -> listOfNotNull(task.expected) + task.acceptable.orEmpty() }
        .mapNotNull { it.planId }
    assertTrue(SAVED_PLAN_ID !in priorPlanIds, SAVED_PLAN_ID)
  }

  /**
   * The fresh review of each task's constraints against its request text: every row names its
   * reviewer and a `pass` or `fail` verdict, and each task's last row is a `pass`, so a failed
   * entry stands only beside its passing re-review.
   */
  @Test
  fun everyTaskHasAPassingConstraintReview() {
    assertEquals(4, smoke.size)
    val rows =
      markdownTable(
        dir.resolve("SMOKE.md").readText(),
        listOf("task", "reviewer", "verdict", "note"),
      )
    for ((task, reviewer, verdict) in rows) {
      assertTrue(reviewer.isNotBlank(), "$task: no reviewer")
      assertTrue(verdict in setOf("pass", "fail"), "$task: verdict '$verdict'")
    }
    val last = rows.associate { (task, _, verdict) -> task to verdict }
    assertEquals(smoke.associate { it.id to "pass" }, last)
  }

  private companion object {
    const val NAMED_INGREDIENT = "spinach"
    const val MISSING_DISH = "moussaka"
    const val SAVED_PLAN_ID = "pantry-run"
  }
}
