package es.wiyarmir.pizco.examples.dinner

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

/** Arm A, wording only (spec §2.3): new descriptions, everything else as the control. */
class SearchArmATest {
  private val arm = SearchContracts.A

  @Test
  fun versionOneSameStructureNewDescriptions() {
    assertEquals(1, advertisedVersion(arm))
    assertEquals(
      """{"properties":{""" +
        """"query":{"type":"nullable","inner":{"type":"string","maxLength":100}},""" +
        """"tags":{"type":"nullable","inner":{"type":"array","items":{"type":"string",""" +
        """"enum":["vegetarian","vegan","gluten_free","dairy_free","quick","spicy"]},""" +
        """"maxItems":6}},""" +
        """"maxPrepMinutes":{"type":"nullable","inner":{"type":"integer","minimum":1,""" +
        """"maximum":240}},""" +
        """"limit":{"type":"nullable","inner":{"type":"integer","minimum":1,"maximum":10}}""" +
        """},"required":[]}""",
      strippedInputSchema(arm),
    )
    assertEquals(
      listOf(
        "Finds recipes by tags, maximum preparation minutes and a text query. " +
          "Requirements such as vegetarian, vegan, gluten_free, dairy_free, quick or spicy " +
          "go in tags and a time limit goes in maxPrepMinutes; " +
          "query only searches recipe titles and ingredient names.",
        "Optional case-insensitive substring of a recipe title or ingredient name. " +
          "Tags and preparation times are not searched by this text query, " +
          "so a tag word such as vegetarian, vegan, gluten_free, dairy_free, quick or spicy " +
          "goes in tags and a time limit goes in maxPrepMinutes, not here. " +
          "Omit or use null when filtering only by dietary tags or preparation time. " +
          "All supplied filters must match.",
        "Dietary or recipe tags that must all be present. " +
          "Use tags for requirements such as vegetarian, vegan, gluten_free, dairy_free, " +
          "quick or spicy rather than putting those words in query. " +
          "Omit or use null for no tag filter.",
        "Inclusive maximum preparation time in minutes. " +
          "Use it for any time limit the user gives rather than putting time words in query. " +
          "Omit or use null for no time limit.",
        "Maximum recipes returned, from 1 to 10; defaults to 5 when omitted or null. " +
          "Results are ordered by preparation time, then title. " +
          "This is a count of recipes, not a time limit; a time limit goes in maxPrepMinutes.",
      ),
      advertisedDescriptions(arm),
    )
  }

  @Test
  fun sixQueriesReturnTheirLiteralIdLists() = runTest {
    val quick = searchWith(arm, query = "quick", tags = listOf("quick"))
    assertEquals("""{"recipes":[]}""", quick.text)
    assertEquals(listOf("veg-mushroom-risotto"), searchWith(arm, query = "mushroom").ids)
    assertEquals("""{"recipes":[]}""", searchWith(arm, query = "paella").text)
    assertEquals(
      listOf(
        "veg-avocado-toast",
        "veg-hummus-wrap",
        "veg-tofu-stir-fry",
        "veg-veggie-tacos",
        "veg-lentil-soup",
      ),
      searchWith(arm, tags = listOf("vegan")).ids,
    )
    assertEquals(
      listOf("chicken-stir-fry", "chicken-stir-fry-thai"),
      searchWith(arm, query = "chicken", maxPrepMinutes = 30).ids,
    )
    assertEquals(
      listOf("veg-hummus-wrap", "veg-veggie-tacos", "veg-lentil-soup", "veg-mushroom-risotto"),
      searchWith(arm, query = "veg").ids,
    )
  }

  @Test
  fun queryIsOmittedOnlyWhenFilteringByTagsOrTime() {
    // Every sentence in A's five descriptions that mentions omitting a value. The only one about
    // query restricts omission to a search by tags or time alone, so a request word that is
    // neither a tag nor a time (a cuisine such as "Thai", a dish such as "Caprese") stays in query.
    val omitting =
      advertisedDescriptions(arm).map { description ->
        description!!.split(". ").map { it.removeSuffix(".") }.filter { "omit" in it.lowercase() }
      }
    assertEquals(
      listOf(
        emptyList(),
        listOf("Omit or use null when filtering only by dietary tags or preparation time"),
        listOf("Omit or use null for no tag filter"),
        listOf("Omit or use null for no time limit"),
        listOf("Maximum recipes returned, from 1 to 10; defaults to 5 when omitted or null"),
      ),
      omitting,
    )
  }
}
