package es.wiyarmir.pizco.examples.dinner

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** Arm C, matching extended to canonical tags (spec §2.5). */
class SearchArmCTest {
  private val arm = SearchContracts.C

  private val availableGlutenFree =
    listOf(
      "veg-caprese-salad",
      "veg-greek-salad",
      "chicken-stir-fry",
      "veg-lentil-soup",
      "veg-chickpea-curry",
      "veg-shakshuka",
      "chicken-stir-fry-thai",
      "veg-mushroom-risotto",
      "veg-stuffed-peppers",
      "veg-ratatouille",
    )

  private val availableQuick =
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

  private fun tagsOf(id: String): Set<String> = RecipeCatalogues.V1.find(RecipeId(id))!!.tags

  @Test
  fun quickQueryWithQuickTagReturnsTheQuickRecipes() = runTest {
    val ids = searchWith(arm, query = "quick", tags = listOf("quick")).ids
    assertEquals(
      listOf(
        "veg-avocado-toast",
        "veg-caprese-salad",
        "veg-hummus-wrap",
        "veg-caprese-panini",
        "veg-greek-salad",
      ),
      ids,
    )
    assertTrue(ids.all { RecipeTags.QUICK in tagsOf(it) })
  }

  @Test
  fun veganQueryMatchesTheVeganTag() = runTest {
    // No recipes-v1 title or ingredient contains "vegan": every match is by tag.
    assertEquals(
      listOf(
        "veg-avocado-toast",
        "veg-hummus-wrap",
        "veg-tofu-stir-fry",
        "veg-veggie-tacos",
        "veg-lentil-soup",
        "veg-chickpea-curry",
        "veg-stuffed-peppers",
        "veg-ratatouille",
      ),
      searchWith(arm, query = "vegan", limit = 10).ids,
    )
  }

  @Test
  fun glutenFreeWithASpaceMatchesNoTag() = runTest {
    assertEquals(emptyList(), searchWith(arm, query = "gluten free", limit = 10).ids)
    assertEquals(availableGlutenFree, searchWith(arm, query = "gluten_free", limit = 10).ids)
  }

  @Test
  fun vegMatchesVegetarianAndVeganTagsAndTitleWords() = runTest {
    // veg-caprese-salad matches only through its vegetarian tag; veg-hummus-wrap also by title.
    assertEquals(
      listOf(
        "veg-avocado-toast",
        "veg-caprese-salad",
        "veg-hummus-wrap",
        "veg-caprese-panini",
        "veg-greek-salad",
        "veg-tofu-stir-fry",
        "veg-veggie-tacos",
        "veg-lentil-soup",
        "veg-chickpea-curry",
        "veg-shakshuka",
      ),
      searchWith(arm, query = "veg", limit = 10).ids,
    )
    // With tags [vegan], every vegan recipe matches "veg" through its tags, not only the three
    // whose title or ingredients contain "veg".
    assertEquals(
      listOf(
        "veg-avocado-toast",
        "veg-hummus-wrap",
        "veg-tofu-stir-fry",
        "veg-veggie-tacos",
        "veg-lentil-soup",
        "veg-chickpea-curry",
        "veg-stuffed-peppers",
        "veg-ratatouille",
      ),
      searchWith(arm, query = "veg", tags = listOf("vegan"), limit = 10).ids,
    )
  }

  @Test
  fun filtersStayConjunctive() = runTest {
    val ids = searchWith(arm, query = "quick", tags = listOf("spicy"), maxPrepMinutes = 20).ids
    assertEquals(listOf("veg-tofu-stir-fry", "beef-tacos", "veg-veggie-tacos"), ids)
    for (id in ids) {
      val recipe = RecipeCatalogues.V1.find(RecipeId(id))!!
      assertTrue(RecipeTags.QUICK in recipe.tags)
      assertTrue(RecipeTags.SPICY in recipe.tags)
      assertTrue(recipe.prepMinutes <= 20)
    }
  }

  @Test
  fun unavailableRecipesAreNeverReturned() = runTest {
    // pork-fried-rice is quick but unavailable; cheddar is only in the unavailable soup.
    assertEquals(availableQuick, searchWith(arm, query = "quick", limit = 10).ids)
    assertEquals(emptyList(), searchWith(arm, query = "cheddar", limit = 10).ids)
  }

  @Test
  fun versionTwoAndTheQueryDescriptionNamesTags() {
    assertEquals(2, advertisedVersion(arm))
    val descriptions = advertisedDescriptions(arm)
    assertEquals(
      listOf(
        "Finds recipes by tags, maximum preparation minutes and a text query.",
        "Optional case-insensitive substring of a recipe title, ingredient name or canonical " +
          "tag (vegetarian, vegan, gluten_free, dairy_free, quick, spicy). " +
          "Omit or use null when filtering only by dietary tags or preparation time. " +
          "All supplied filters must match.",
        "Dietary or recipe tags that must all be present. Omit or use null for no tag filter.",
        "Inclusive maximum preparation time in minutes. Omit or use null for no time limit.",
        "Maximum recipes returned, from 1 to 10; defaults to 5 when omitted or null. " +
          "Results are ordered by preparation time, then title.",
      ),
      descriptions,
    )
    assertTrue(descriptions[1]!!.contains("tag"))
  }

  @Test
  fun upperCaseTagQueryMatchesCaseInsensitively() = runTest {
    assertEquals(
      listOf(
        "veg-avocado-toast",
        "veg-caprese-salad",
        "veg-hummus-wrap",
        "veg-caprese-panini",
        "veg-greek-salad",
      ),
      searchWith(arm, query = "QUICK").ids,
    )
    assertEquals(availableGlutenFree, searchWith(arm, query = "Gluten_Free", limit = 10).ids)
  }
}
