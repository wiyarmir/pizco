package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.examples.dinner.Recipe

/** Reads `corpus-v1/INGREDIENTS.md` (M4.3 spec §1.3). */
object Ingredients {
  fun load(markdown: String): IngredientMap {
    val canonical = mutableMapOf<String, String>()
    for ((raw, name) in markdownTable(markdown, listOf("catalogue ingredient", "canonical"))) {
      require(canonical.put(raw, name) == null) { "ingredient '$raw' is listed twice" }
    }
    val groups = mutableMapOf<String, Set<String>>()
    for ((group, members) in markdownTable(markdown, listOf("group", "canonical members"))) {
      val names = members.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
      require(groups.put(group, names) == null) { "group '$group' is listed twice" }
    }
    return IngredientMap(canonical, groups)
  }
}

/**
 * The canonical ingredient vocabulary: [canonical] maps each raw catalogue ingredient name to its
 * canonical name, [groups] maps each group a request may name to its canonical members.
 */
class IngredientMap(val canonical: Map<String, String>, val groups: Map<String, Set<String>>) {
  private val canonicalNames: Set<String> = canonical.values.toSet()

  /** A group's members, a canonical name as itself, or null for anything else. */
  fun resolve(nameOrGroup: String): Set<String>? =
    groups[nameOrGroup] ?: nameOrGroup.takeIf { it in canonicalNames }?.let { setOf(it) }

  /** The canonical names of every ingredient in [recipe]. */
  fun canonicalOf(recipe: Recipe): Set<String> =
    recipe.ingredients
      .map { ingredient ->
        requireNotNull(canonical[ingredient.name]) {
          "ingredient '${ingredient.name}' of ${recipe.id.value} has no canonical name"
        }
      }
      .toSet()
}
