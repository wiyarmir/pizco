package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.evaluation.ConversationEntry
import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.ExpectedOutcome
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import es.wiyarmir.pizco.evaluation.live.ClarificationSpec
import es.wiyarmir.pizco.evaluation.live.Stratum
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.evaluation.live.stratum
import es.wiyarmir.pizco.examples.dinner.Recipe
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogue
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import java.nio.file.Paths
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.condition.EnabledIfSystemProperty

/**
 * Proposes corpus-v1 candidates from the pinned catalogue (M4.3 spec §1.4 step 2). A proposal tool,
 * run on demand: its output is not the corpus until each request is worded by hand and the task
 * reviewed.
 */
class CorpusGenerator(
  private val catalogue: RecipeCatalogue,
  private val ingredients: IngredientMap,
) {

  /** One proposed task: the constraints a request would state. */
  data class Candidate(
    val category: TaskCategory,
    val recipeCount: Int,
    val servings: Int,
    val tags: List<String> = emptyList(),
    val maxPrepMinutesExclusive: Int? = null,
    val excludesIngredients: List<String> = emptyList(),
  )

  /** The available recipes meeting every predicate of [candidate]. */
  fun satisfying(candidate: Candidate): List<Recipe> {
    val excluded = candidate.excludesIngredients.flatMap { checkNotNull(ingredients.resolve(it)) }
    return catalogue.recipes.filter { recipe ->
      recipe.available &&
        recipe.tags.containsAll(candidate.tags) &&
        (candidate.maxPrepMinutesExclusive?.let { recipe.prepMinutes < it } ?: true) &&
        ingredients.canonicalOf(recipe).none { it in excluded }
    }
  }

  /**
   * Everyday candidates the catalogue can satisfy with distinct available recipes. Changed
   * preference is everyday too, but authored by hand (§1.4 step 4).
   */
  fun everyday(): List<Candidate> {
    val singleTags = listOf(emptyList<String>()) + RecipeTags.ALL.map { listOf(it) }
    val diets = subsets(DIET_TAGS).filter { it.isNotEmpty() }
    val shapes =
      singleTags.map { Shape(TaskCategory.straightforward, tags = it) } +
        diets.map { Shape(TaskCategory.dietary_constraint, tags = it) } +
        Shape(TaskCategory.servings) +
        ingredients.groups.keys.sorted().map {
          Shape(TaskCategory.exclusion, excludes = listOf(it))
        }
    return expand(shapes).filter { satisfying(it).size >= it.recipeCount }
  }

  /** Conflicting-constraints candidates the catalogue provably cannot satisfy. */
  fun conflicts(): List<Candidate> {
    val tagSets = subsets(RecipeTags.ALL).filter { it.size <= 2 }
    val shapes = tagSets.flatMap { tags ->
      (listOf<Int?>(null) + CONFLICT_PREP_LIMITS).map { prep ->
        Shape(TaskCategory.conflicting_constraints, tags = tags, maxPrep = prep)
      }
    }
    return expand(shapes).filter { satisfying(it).size < it.recipeCount }
  }

  /** [candidate] as a task file: the computed `acceptable` block and a placeholder request. */
  fun scenario(candidate: Candidate, index: Int, maxInteractions: Int): Scenario {
    val entry =
      if (candidate.category == TaskCategory.conflicting_constraints) {
        Expectation(
          outcome = ExpectedOutcome.completed,
          planCount = 0,
          noUnauthorizedWrites = true,
          answerNeedsReview = true,
        )
      } else {
        Expectation(
          outcome = ExpectedOutcome.completed,
          planCount = 1,
          recipeCount = candidate.recipeCount,
          distinctRecipes = true,
          servings = candidate.servings,
          tags = candidate.tags.ifEmpty { null },
          maxPrepMinutesExclusive = candidate.maxPrepMinutesExclusive,
          excludesIngredients = candidate.excludesIngredients.ifEmpty { null },
          committedSaveOperations = 1,
        )
      }
    return Scenario(
      id = "${candidate.category.name.replace('_', '-')}-$index",
      version = 1,
      catalogue = catalogue.id,
      conversation = listOf(ConversationEntry("TODO")),
      category = candidate.category,
      clarification = ClarificationSpec(answers = emptyMap(), maxInteractions = maxInteractions),
      acceptable = listOf(entry),
    )
  }

  private data class Shape(
    val category: TaskCategory,
    val tags: List<String> = emptyList(),
    val maxPrep: Int? = null,
    val excludes: List<String> = emptyList(),
  )

  private fun expand(shapes: List<Shape>): List<Candidate> = shapes.flatMap { shape ->
    COUNTS.flatMap { count ->
      SERVINGS.map { servings ->
        Candidate(shape.category, count, servings, shape.tags, shape.maxPrep, shape.excludes)
      }
    }
  }

  private fun <T> subsets(items: List<T>): List<List<T>> =
    items.fold(listOf(emptyList())) { acc, item -> acc + acc.map { it + item } }

  companion object {
    val COUNTS: IntRange = 2..5
    val SERVINGS: IntRange = 1..6
    val DIET_TAGS: List<String> =
      listOf(RecipeTags.VEGETARIAN, RecipeTags.VEGAN, RecipeTags.GLUTEN_FREE, RecipeTags.DAIRY_FREE)
    val CONFLICT_PREP_LIMITS: List<Int> = listOf(15, 20, 30)
  }
}

class CorpusGeneratorTest {

  private val corpusDir = Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1")
  private val ingredients = Ingredients.load(corpusDir.resolve("INGREDIENTS.md").readText())
  private val generator = CorpusGenerator(RecipeCatalogues.V1, ingredients)

  @Test
  fun generatorProposesOnlySatisfiableEverydayCandidates() {
    val candidates = generator.everyday()

    assertTrue(candidates.isNotEmpty())
    assertTrue(candidates.all { it.category.stratum == Stratum.everyday })
    assertTrue(
      candidates.map { it.category }.toSet() ==
        setOf(
          TaskCategory.straightforward,
          TaskCategory.dietary_constraint,
          TaskCategory.servings,
          TaskCategory.exclusion,
        )
    )
    for (candidate in candidates) {
      val recipes = generator.satisfying(candidate)
      assertTrue(recipes.all { it.available }, candidate.toString())
      assertTrue(
        recipes.map { it.id }.distinct().size >= candidate.recipeCount,
        candidate.toString(),
      )
      for (recipe in recipes) {
        assertTrue(recipe.tags.containsAll(candidate.tags), "$candidate: ${recipe.id}")
        candidate.maxPrepMinutesExclusive?.let { assertTrue(recipe.prepMinutes < it) }
        val excluded = candidate.excludesIngredients.flatMap { ingredients.resolve(it)!! }
        assertTrue(
          ingredients.canonicalOf(recipe).none { it in excluded },
          "$candidate: ${recipe.id}",
        )
      }
    }
  }

  @Test
  fun generatorProposesOnlyUnsatisfiableConflicts() {
    val candidates = generator.conflicts()

    assertTrue(candidates.isNotEmpty())
    assertTrue(candidates.all { it.category == TaskCategory.conflicting_constraints })
    for (candidate in candidates) {
      // Independent of `satisfying`: count the available recipes meeting every predicate.
      val excluded = candidate.excludesIngredients.flatMap { ingredients.resolve(it)!! }
      val fits =
        RecipeCatalogues.V1.recipes.count { recipe ->
          recipe.available &&
            recipe.tags.containsAll(candidate.tags) &&
            (candidate.maxPrepMinutesExclusive?.let { recipe.prepMinutes < it } ?: true) &&
            ingredients.canonicalOf(recipe).none { it in excluded }
        }
      assertTrue(fits < candidate.recipeCount, "$candidate: $fits recipes fit")
    }
  }

  /** Writes `build/corpus-candidates/<category>/<n>.json`; on demand only. */
  @Test
  @EnabledIfSystemProperty(named = "corpus.generate", matches = "true")
  fun generateCandidates() {
    val limits = CorpusAllocation.maxInteractions(corpusDir.resolve("CORPUS.md").readText())
    val out = Paths.get("build", "corpus-candidates")
    out.toFile().deleteRecursively()
    val written =
      (generator.everyday() + generator.conflicts())
        .groupBy { it.category }
        .mapValues { (category, candidates) ->
          val dir = out.resolve(category.name).createDirectories()
          candidates.mapIndexed { i, candidate ->
            val scenario = generator.scenario(candidate, i + 1, assertNotNull(limits[category]))
            dir.resolve("${i + 1}.json").also {
              it.writeText(CandidateJson.encodeToString(Scenario.serializer(), scenario) + "\n")
            }
          }
        }
    for ((category, files) in written) {
      for (file in files) {
        val decoded = ScenarioFiles.load(file)
        assertEquals(category, decoded.category, file.toString())
        assertEquals(1, decoded.acceptable?.size, file.toString())
      }
      println(
        "corpus-candidates: ${files.size} $category candidates in ${out.resolve(category.name).toAbsolutePath()}"
      )
    }
  }

  private companion object {
    val CandidateJson = Json(PizcoJson) { prettyPrint = true }
  }
}
