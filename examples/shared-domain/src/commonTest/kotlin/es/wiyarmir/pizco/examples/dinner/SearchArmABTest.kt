package es.wiyarmir.pizco.examples.dinner

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

/** Arm A+B, conditional (spec §2.6): A's wording plus B's hint fields and sentence, version 2. */
class SearchArmABTest {
  private val arm = SearchContracts.AB

  @Test
  fun aWordingPlusTheHintSentence() {
    assertEquals(2, advertisedVersion(arm))
    assertEquals(
      listOf(
        "Finds recipes by tags, maximum preparation minutes and a text query. " +
          "Requirements such as vegetarian, vegan, gluten-free, dairy-free, quick or spicy " +
          "go in tags and a time limit goes in maxPrepMinutes; " +
          "query only searches recipe titles and ingredient names. " +
          "When query is supplied and no recipes are returned, the output also has " +
          "matchesWithoutQuery, the number of available recipes that meet the other supplied " +
          "filters, counted before the limit, and queryMatchedNothing, true when that number " +
          "is above zero, meaning the text query is what emptied the result.",
        "Optional case-insensitive substring of a recipe title or ingredient name, " +
          "for a dish or ingredient the user names. " +
          "Tags and preparation times are not searched by this text query, " +
          "so a word such as vegan, gluten-free, quick or spicy goes in tags " +
          "and a time limit goes in maxPrepMinutes, not here. " +
          "Omit or use null when no dish or ingredient is named. " +
          "All supplied filters must match.",
        "Dietary or recipe tags that must all be present. " +
          "Use tags for requirements such as vegetarian, vegan, gluten-free, dairy-free, " +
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

  private data class Row(
    val query: String?,
    val tags: List<String>?,
    val maxPrepMinutes: Int?,
    val limit: Int?,
    val ids: List<String>,
    val matchesWithoutQuery: Int?,
    val queryMatchedNothing: Boolean?,
  )

  @Test
  fun hintTableReturnsLiteralResults() = runTest {
    val rows =
      listOf(
        Row("quick", listOf("quick"), null, null, emptyList(), 10, true),
        Row("paella", null, null, null, emptyList(), 22, true),
        Row("paella", listOf("vegan", "spicy"), 1, null, emptyList(), 0, false),
        Row("mushroom", null, null, null, listOf("veg-mushroom-risotto"), null, null),
        Row(null, listOf("vegan", "spicy"), 1, null, emptyList(), null, null),
        Row("zzz", null, null, 1, emptyList(), 22, true),
        Row("zzz", listOf("quick"), null, null, emptyList(), 10, true),
        Row(
          "",
          null,
          null,
          null,
          listOf(
            "veg-avocado-toast",
            "veg-caprese-salad",
            "veg-hummus-wrap",
            "veg-caprese-panini",
            "veg-greek-salad",
          ),
          null,
          null,
        ),
      )
    for (row in rows) {
      val call = searchWith(arm, row.query, row.tags, row.maxPrepMinutes, row.limit)
      assertEquals(row.ids, call.ids, "ids for $row")
      assertEquals(
        row.matchesWithoutQuery,
        call.matchesWithoutQuery,
        "matchesWithoutQuery for $row",
      )
      assertEquals(
        row.queryMatchedNothing,
        call.queryMatchedNothing,
        "queryMatchedNothing for $row",
      )
    }
  }
}
