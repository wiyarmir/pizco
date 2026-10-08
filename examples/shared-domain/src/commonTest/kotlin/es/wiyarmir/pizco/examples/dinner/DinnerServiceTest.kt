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
  fun searchExcludesUnavailable() {
    val service = v1Service()
    val results = service.search(limit = 10)
    assertTrue(results.none { !it.available })
    assertTrue(results.none { it.id == RecipeId("veg-broccoli-cheddar-soup") })
    assertTrue(results.none { it.id == RecipeId("pork-fried-rice") })
  }

  @Test
  fun searchQueryMatchesIngredients() {
    val service = v1Service()
    val results = service.search(query = "cumin", limit = 10)
    assertTrue(results.any { it.id == RecipeId("veg-lentil-soup") })
  }

  @Test
  fun searchOrderingAndLimit() {
    val service = v1Service()
    assertEquals(1, service.search(limit = 0).size)
    assertEquals(10, service.search(limit = 50).size)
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
}
