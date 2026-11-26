package es.wiyarmir.pizco.examples.dinner

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

/** Arm A0, the control (spec §2.2): today's contract, unchanged. */
class SearchArmA0Test {
  private val arm = SearchContracts.A0

  @Test
  fun versionOneAndTodaysDescriptions() {
    assertEquals(1, advertisedVersion(arm))
    assertEquals(
      listOf(
        "Finds recipes by tags, maximum preparation minutes and a text query.",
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
  fun queryMatchesTitleOrIngredientOnly() = runTest {
    assertEquals(
      """{"recipes":[]}""",
      searchWith(arm, query = "quick", tags = listOf("quick")).text,
    )
    assertEquals(listOf("veg-chickpea-curry"), searchWith(arm, query = "curry").ids)
    assertEquals(listOf("veg-lentil-soup"), searchWith(arm, query = "cumin").ids)
  }

  @Test
  fun outputCarriesNoHintFields() = runTest {
    assertEquals(
      listOf("recipes"),
      SearchRecipesTool(v1Service(), arm).outputSerializer.descriptor.let { d ->
        (0 until d.elementsCount).map { d.getElementName(it) }
      },
    )
    assertEquals("""{"recipes":[]}""", searchWith(arm, query = "paella").text)
    assertEquals(
      """{"recipes":[]}""",
      searchWith(arm, query = "paella", tags = listOf("vegan", "spicy"), maxPrepMinutes = 1).text,
    )
  }
}
