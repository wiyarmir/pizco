package es.wiyarmir.pizco.examples.dinner

import arrow.core.Either

public sealed interface SaveFailure {
  public data class Invalid(val problems: List<String>) : SaveFailure

  public data class Conflict(val conflict: SaveConflict) : SaveFailure
}

private val planIdRegex = Regex("[a-z0-9-]{1,40}")

public class DinnerService(
  public val catalogue: RecipeCatalogue,
  public val repository: PlanRepository,
) {
  public fun search(
    query: String? = null,
    tags: Set<String> = emptySet(),
    maxPrepMinutes: Int? = null,
    limit: Int = 5,
  ): List<Recipe> {
    val normalizedQuery = query?.lowercase()
    return catalogue.recipes
      .asSequence()
      .filter { it.available }
      .filter { recipe ->
        normalizedQuery == null ||
          recipe.title.lowercase().contains(normalizedQuery) ||
          recipe.ingredients.any { it.name.lowercase().contains(normalizedQuery) }
      }
      .filter { recipe -> tags.all { it in recipe.tags } }
      .filter { recipe -> maxPrepMinutes == null || recipe.prepMinutes <= maxPrepMinutes }
      .sortedWith(compareBy({ it.prepMinutes }, { it.title }))
      .take(limit.coerceIn(1, 10))
      .toList()
  }

  public fun recipe(id: RecipeId): Recipe? = catalogue.find(id)

  public fun validateSave(op: SaveOperation): List<String> {
    val problems = mutableListOf<String>()
    if (!planIdRegex.matches(op.planId)) {
      problems.add("planId must match [a-z0-9-]{1,40}")
    }
    if (op.baseRevision < 0) {
      problems.add("baseRevision must be >= 0")
    }
    if (op.servings !in 1..12) {
      problems.add("servings must be between 1 and 12")
    }
    if (op.recipeIds.size !in 1..7) {
      problems.add("recipeIds must contain between 1 and 7 entries")
    }
    if (op.recipeIds.distinct().size != op.recipeIds.size) {
      problems.add("recipeIds must be distinct")
    }
    val distinctIds = op.recipeIds.distinct()
    for (id in distinctIds) {
      if (catalogue.find(id) == null) {
        problems.add("unknown recipe id: ${id.value}")
      }
    }
    for (id in distinctIds) {
      val recipe = catalogue.find(id)
      if (recipe != null && !recipe.available) {
        problems.add("recipe not available: ${id.value}")
      }
    }
    return problems
  }

  public suspend fun save(
    op: SaveOperation,
    idempotencyKey: String?,
    nowMillis: Long,
  ): Either<SaveFailure, CommittedOperation> {
    val problems = validateSave(op)
    if (problems.isNotEmpty()) {
      return Either.Left(SaveFailure.Invalid(problems))
    }
    return repository.commit(op, idempotencyKey, nowMillis).mapLeft { SaveFailure.Conflict(it) }
  }
}
