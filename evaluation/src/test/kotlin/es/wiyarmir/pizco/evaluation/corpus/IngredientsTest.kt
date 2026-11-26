package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeId
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `corpus-v1/INGREDIENTS.md` against the pinned catalogue (M4.3 spec §1.3). */
class IngredientsTest {

  private val document: String =
    Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1").resolve("INGREDIENTS.md").readText()
  private val map: IngredientMap = Ingredients.load(document)

  @Test
  fun everyCatalogueIngredientMapsToExactlyOneCanonicalName() {
    val names = RecipeCatalogues.V1.recipes.flatMap { it.ingredients }.map { it.name }
    for (name in names) assertNotNull(map.canonical[name], "no canonical name for '$name'")
    assertEquals(names.toSet(), map.canonical.keys, "the table lists exactly the catalogue's names")

    val duplicated =
      document.replace("| shrimp | shrimp |", "| shrimp | shrimp |\n| shrimp | prawn |")
    val error = assertFailsWith<IllegalArgumentException> { Ingredients.load(duplicated) }
    assertContains(error.message.orEmpty(), "shrimp")
  }

  @Test
  fun everyGroupMemberIsACanonicalName() {
    val canonicalNames = map.canonical.values.toSet()
    assertTrue(map.groups.isNotEmpty())
    for ((group, members) in map.groups) {
      assertTrue(members.isNotEmpty(), group)
      assertTrue(canonicalNames.containsAll(members), "$group: ${members - canonicalNames}")
      assertTrue(group !in canonicalNames, "group '$group' shadows a canonical name")
    }
  }

  @Test
  fun resolveReturnsGroupMembersOrTheCanonicalNameItself() {
    assertEquals(setOf("salmon", "shrimp", "fish sauce"), map.resolve("fish"))
    assertEquals(setOf("salmon", "shrimp"), map.resolve("seafood"))
    assertEquals(setOf("mushroom"), map.resolve("mushrooms"))
    assertEquals(setOf("chicken", "ground beef", "ground turkey", "pork"), map.resolve("meat"))
    assertEquals(setOf("tomato"), map.resolve("tomato"))
    assertNull(map.resolve("tomatoes"), "a raw catalogue variant is not a canonical name")
  }

  @Test
  fun canonicalOfSalmonTeriyakiContainsSalmon() {
    val recipe = assertNotNull(RecipeCatalogues.V1.find(RecipeId("salmon-teriyaki")))

    val canonical = map.canonicalOf(recipe)

    assertContains(canonical, "salmon")
    assertTrue("salmon fillets" !in canonical)
    assertTrue(canonical.intersect(assertNotNull(map.resolve("fish"))).isNotEmpty())
  }

  @Test
  fun nutsIsNotAGroup() {
    assertNull(map.resolve("nuts"))
  }
}
