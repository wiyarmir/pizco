package es.wiyarmir.pizco.examples.dinner

import arrow.core.Either
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class DinnerServiceTest {
  @Test
  fun searchFiltersByTagAndPrepTime() {
    val service = v1Service()
    val results = service.search(tags = setOf(RecipeTags.QUICK), maxPrepMinutes = 29, limit = 10)
    assertTrue(results.isNotEmpty())
    for (recipe in results) {
      assertTrue(recipe.available)
      assertTrue(RecipeTags.QUICK in recipe.tags)
      assertTrue(recipe.prepMinutes <= 29)
    }
  }

  @Test
  fun unavailableRecipesAreNeverReturned() {
    val service = v1Service()
    val results = service.search(limit = 10)
    assertTrue(results.none { !it.available })
    assertTrue(results.none { it.id == RecipeId("veg-broccoli-cheddar-soup") })
    assertTrue(results.none { it.id == RecipeId("pork-fried-rice") })
    // Every case below would include an unavailable recipe were it available: the queries match
    // the cheddar soup's or the pork fried rice's title or ingredients, and the last filters admit
    // the pork fried rice on its tags and time.
    assertEquals(emptyList(), service.search(query = "cheddar", limit = 10).ids())
    assertEquals(emptyList(), service.search(query = "pork", limit = 10).ids())
    assertEquals(
      listOf("salmon-teriyaki", "veg-mushroom-risotto"),
      service.search(query = "rice", limit = 10).ids(),
    )
    assertEquals(
      listOf(
        "veg-avocado-toast",
        "veg-hummus-wrap",
        "veg-tofu-stir-fry",
        "beef-tacos",
        "veg-veggie-tacos",
        "chicken-stir-fry",
        "veg-lentil-soup",
      ),
      service
        .search(
          tags = setOf(RecipeTags.DAIRY_FREE, RecipeTags.QUICK),
          maxPrepMinutes = 20,
          limit = 10,
        )
        .ids(),
    )
  }

  @Test
  fun combinedFiltersStayConjunctive() {
    val service = v1Service()
    val vegetarian = setOf(RecipeTags.VEGETARIAN)
    assertEquals(
      listOf("veg-lentil-soup"),
      service.search(query = "soup", tags = vegetarian, maxPrepMinutes = 20).ids(),
    )
    assertEquals(
      emptyList(),
      service.search(query = "soup", tags = vegetarian, maxPrepMinutes = 19).ids(),
    )
    // Each filter alone admits more: the query adds two slower recipes, the tag and time add three.
    val glutenFree = setOf(RecipeTags.GLUTEN_FREE)
    val all = listOf("veg-greek-salad", "veg-lentil-soup", "veg-chickpea-curry", "veg-shakshuka")
    assertEquals(
      all,
      service.search(query = "onion", tags = glutenFree, maxPrepMinutes = 30, limit = 10).ids(),
    )
    assertEquals(
      all + listOf("veg-ratatouille", "beef-bolognese"),
      service.search(query = "onion", limit = 10).ids(),
    )
    assertEquals(
      listOf(
        "veg-caprese-salad",
        "veg-greek-salad",
        "chicken-stir-fry",
        "veg-lentil-soup",
        "veg-chickpea-curry",
        "veg-shakshuka",
        "chicken-stir-fry-thai",
      ),
      service.search(tags = glutenFree, maxPrepMinutes = 30, limit = 10).ids(),
    )
  }

  @Test
  fun aGenuineNoMatchReturnsNothing() {
    val service = v1Service()
    val tags = setOf(RecipeTags.VEGAN, RecipeTags.SPICY)
    // The filters alone already match nothing, and the query matches no available recipe either.
    assertEquals(emptyList(), service.search(tags = tags, maxPrepMinutes = 1).ids())
    assertEquals(emptyList(), service.search(query = "paella", limit = 10).ids())
    assertEquals(
      emptyList(),
      service.search(query = "paella", tags = tags, maxPrepMinutes = 1, limit = 10).ids(),
    )
  }

  @Test
  fun queryMatchesTitleOrIngredientOnly() = runTest {
    assertEquals(
      """{"recipes":[]}""",
      shippedSearch(query = "quick", tags = listOf("quick")).text,
    )
    assertEquals(listOf("veg-chickpea-curry"), shippedSearch(query = "curry").ids)
    assertEquals(listOf("veg-lentil-soup"), shippedSearch(query = "cumin").ids)
  }

  @Test
  fun outputCarriesNoHintFields() = runTest {
    assertEquals(
      listOf("recipes"),
      SearchRecipesTool(v1Service()).outputSerializer.descriptor.let { d ->
        (0 until d.elementsCount).map { d.getElementName(it) }
      },
    )
    assertEquals("""{"recipes":[]}""", shippedSearch(query = "paella").text)
    assertEquals(
      """{"recipes":[]}""",
      shippedSearch(query = "paella", tags = listOf("vegan", "spicy"), maxPrepMinutes = 1).text,
    )
  }

  @Test
  fun searchQueryMatchesIngredients() {
    val service = v1Service()
    val results = service.search(query = "cumin", limit = 10)
    assertTrue(results.any { it.id == RecipeId("veg-lentil-soup") })
  }

  @Test
  fun orderingAndLimitUnchanged() {
    val service = v1Service()
    assertEquals(1, service.search(limit = 0).size)
    assertEquals(10, service.search(limit = 50).size)
    // Preparation time, then title; five by default.
    val firstTen =
      listOf(
        "veg-avocado-toast",
        "veg-caprese-salad",
        "veg-hummus-wrap",
        "veg-caprese-panini",
        "veg-greek-salad",
        "veg-tofu-stir-fry",
        "beef-tacos",
        "veg-veggie-tacos",
        "chicken-stir-fry",
        "veg-lentil-soup",
      )
    assertEquals(firstTen.take(5), service.search().ids())
    assertEquals(firstTen, service.search(limit = 10).ids())
  }

  @Test
  fun validateSaveReportsEveryProblem() {
    val service = v1Service()
    val badOp =
      SaveOperation(
        planId = "Bad Plan!",
        baseRevision = -1,
        servings = 0,
        recipeIds =
          listOf(
            RecipeId("veg-chickpea-curry"),
            RecipeId("veg-chickpea-curry"),
            RecipeId("unknown-recipe"),
            RecipeId("veg-broccoli-cheddar-soup"),
            RecipeId("veg-lentil-soup"),
            RecipeId("veg-caprese-salad"),
            RecipeId("veg-caprese-panini"),
            RecipeId("veg-mushroom-risotto"),
          ),
      )
    val problems = service.validateSave(badOp)
    assertEquals(
      listOf(
        "planId must match [a-z0-9-]{1,40}",
        "baseRevision must be >= 0",
        "servings must be between 1 and 12",
        "recipeIds must contain between 1 and 7 entries",
        "recipeIds must be distinct",
        "unknown recipe id: unknown-recipe",
        "recipe not available: veg-broccoli-cheddar-soup",
      ),
      problems,
    )
  }

  @Test
  fun saveInvalidNeverCommits() = runTest {
    val service = v1Service()
    val badOp = op(servings = 0)
    val result = service.save(badOp, idempotencyKey = null, nowMillis = 1L)
    assertIs<Either.Left<SaveFailure.Invalid>>(result)
    assertTrue(service.repository.ledger().isEmpty())
  }

  @Test
  fun saveConflictMapsToSaveFailure() = runTest {
    val service = v1Service()
    service.save(op(), idempotencyKey = null, nowMillis = 1L)
    val result = service.save(op(base = 0), idempotencyKey = null, nowMillis = 2L)
    val failure = assertIs<Either.Left<SaveFailure.Conflict>>(result).value
    assertEquals(
      SaveConflict.RevisionMismatch("week-1", current = 1, expected = 0),
      failure.conflict,
    )
  }

  @Test
  fun reusedKeyWithDifferentArgumentsIsKeyReuseConflict() = runTest {
    val service = v1Service()
    service.save(op(), idempotencyKey = "save_plan@1:week-1@1", nowMillis = 1L)
    val result =
      service.save(op(servings = 3), idempotencyKey = "save_plan@1:week-1@1", nowMillis = 2L)
    val failure = assertIs<Either.Left<SaveFailure>>(result).value
    val conflict = assertIs<SaveFailure.Conflict>(failure).conflict
    assertIs<SaveConflict.IdempotencyKeyReused>(conflict)
    assertEquals(1, service.repository.ledger().size)
  }

  private fun List<Recipe>.ids(): List<String> = map { it.id.value }
}
