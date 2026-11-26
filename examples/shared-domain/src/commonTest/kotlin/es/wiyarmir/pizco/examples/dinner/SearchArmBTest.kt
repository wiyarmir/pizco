package es.wiyarmir.pizco.examples.dinner

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

/** Arm B, recovery feedback (spec §2.4): A0's matching plus two factual hint fields. */
class SearchArmBTest {
  private val arm = SearchContracts.B

  @Test
  fun quickInQueryWithQuickTagHintsTheTenAvailableQuickRecipes() = runTest {
    val call = searchWith(arm, query = "quick", tags = listOf("quick"))
    assertEquals(emptyList(), call.ids)
    assertEquals(10, call.matchesWithoutQuery)
    assertEquals(true, call.queryMatchedNothing)
    assertEquals(
      """{"recipes":[],"matchesWithoutQuery":10,"queryMatchedNothing":true}""",
      call.text,
    )
  }

  @Test
  fun paellaAloneHintsTwentyTwo() = runTest {
    assertEquals(
      """{"recipes":[],"matchesWithoutQuery":22,"queryMatchedNothing":true}""",
      searchWith(arm, query = "paella").text,
    )
  }

  @Test
  fun aGenuineNoMatchSaysFalse() = runTest {
    assertEquals(
      """{"recipes":[],"matchesWithoutQuery":0,"queryMatchedNothing":false}""",
      searchWith(arm, query = "paella", tags = listOf("vegan", "spicy"), maxPrepMinutes = 1).text,
    )
  }

  @Test
  fun noHintWhenRecipesAreReturned() = runTest {
    assertEquals(
      """{"recipes":[{"id":"veg-mushroom-risotto","title":"Mushroom risotto",""" +
        """"prepMinutes":35,"tags":["vegetarian","gluten_free"]}]}""",
      searchWith(arm, query = "mushroom").text,
    )
  }

  @Test
  fun noHintWithoutAQuery() = runTest {
    val call = searchWith(arm, tags = listOf("vegan", "spicy"), maxPrepMinutes = 1)
    assertEquals("""{"recipes":[]}""", call.text)
    assertNull(call.matchesWithoutQuery)
    assertNull(call.queryMatchedNothing)
  }

  @Test
  fun countIsBeforeTheLimit() = runTest {
    assertEquals(
      """{"recipes":[],"matchesWithoutQuery":22,"queryMatchedNothing":true}""",
      searchWith(arm, query = "zzz", limit = 1).text,
    )
  }

  @Test
  fun unavailableRecipesAreNeverCounted() = runTest {
    // recipes-v1 holds 24 recipes; veg-broccoli-cheddar-soup and pork-fried-rice are unavailable.
    assertEquals(22, searchWith(arm, query = "zzz").matchesWithoutQuery)
    // pork-fried-rice is quick and unavailable: ten available quick recipes, not eleven.
    assertEquals(10, searchWith(arm, query = "zzz", tags = listOf("quick")).matchesWithoutQuery)
    assertEquals(22, v1Service().countWithoutQuery(emptySet(), null))
  }

  @Test
  fun versionTwo() {
    assertEquals(2, advertisedVersion(arm))
  }

  @Test
  fun descriptionsAreTodaysWithTheHintSentence() {
    assertEquals(
      listOf(
        "Finds recipes by tags, maximum preparation minutes and a text query. " +
          "When query is supplied and no recipes are returned, the output also has " +
          "matchesWithoutQuery, the number of available recipes that meet the other supplied " +
          "filters, counted before the limit, and queryMatchedNothing, true when that number " +
          "is above zero, meaning the text query is what emptied the result.",
        "Optional case-insensitive substring of a recipe title or ingredient name. " +
          "Omit or use null when filtering only by dietary tags or preparation time. " +
          "All supplied filters must match; tags are not searched by this text query.",
        "Dietary or recipe tags that must all be present. Omit or use null for no tag filter.",
        "Inclusive maximum preparation time in minutes. Omit or use null for no time limit.",
        "Maximum recipes returned, from 1 to 10; defaults to 5 when omitted or null. " +
          "Results are ordered by preparation time, then title.",
      ),
      advertisedDescriptions(arm),
    )
  }

  @Test
  fun anEmptyStringQueryMatchesEverythingAndCarriesNoHint() = runTest {
    val call = searchWith(arm, query = "")
    assertEquals(
      listOf(
        "veg-avocado-toast",
        "veg-caprese-salad",
        "veg-hummus-wrap",
        "veg-caprese-panini",
        "veg-greek-salad",
      ),
      call.ids,
    )
    assertNull(call.json["matchesWithoutQuery"])
    assertNull(call.json["queryMatchedNothing"])
  }
}
