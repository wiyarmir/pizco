package es.wiyarmir.pizco.examples.dinner

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecipeCatalogueTest {
  @Test
  fun idsAreUnique() {
    val ids = RecipeCatalogues.V1.recipes.map { it.id }
    assertEquals(ids.size, ids.toSet().size)
  }

  @Test
  fun tagsAreKnown() {
    for (recipe in RecipeCatalogues.V1.recipes) {
      for (tag in recipe.tags) {
        assertTrue(tag in RecipeTags.ALL, "unknown tag $tag on ${recipe.id.value}")
      }
    }
  }

  @Test
  fun prepMinutesPositive() {
    for (recipe in RecipeCatalogues.V1.recipes) {
      assertTrue(recipe.prepMinutes > 0, "non-positive prepMinutes on ${recipe.id.value}")
    }
  }

  @Test
  fun quickTagMatchesPrepTime() {
    for (recipe in RecipeCatalogues.V1.recipes) {
      val hasQuickTag = RecipeTags.QUICK in recipe.tags
      assertEquals(
        recipe.prepMinutes <= 20,
        hasQuickTag,
        "quick tag mismatch on ${recipe.id.value} (prepMinutes=${recipe.prepMinutes})",
      )
    }
  }

  @Test
  fun happyPathSupplyExists() {
    val supply =
      RecipeCatalogues.V1.recipes.filter {
        it.available && RecipeTags.VEGETARIAN in it.tags && it.prepMinutes < 30
      }
    assertTrue(supply.size >= 3, "expected at least 3 available vegetarian recipes under 30 min")
  }

  @Test
  fun unavailableRecipesExist() {
    val unavailable = RecipeCatalogues.V1.recipes.filter { !it.available }
    assertEquals(2, unavailable.size)
    assertTrue(unavailable.any { RecipeTags.VEGETARIAN in it.tags })
  }

  @Test
  fun byIdResolvesV1AndRejectsUnknown() {
    assertEquals(RecipeCatalogues.V1, RecipeCatalogues.byId(RecipeCatalogues.V1_ID))
    assertNull(RecipeCatalogues.byId("unknown"))
  }

  @Test
  fun operationIdFormat() {
    val op = SaveOperation("week-1", 0, 2, listOf())
    assertEquals("week-1@1", op.operationId)
  }
}
