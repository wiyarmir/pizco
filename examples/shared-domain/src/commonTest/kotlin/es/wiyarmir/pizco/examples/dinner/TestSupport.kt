package es.wiyarmir.pizco.examples.dinner

public fun v1Service(seed: List<Plan> = emptyList()): DinnerService =
  DinnerService(RecipeCatalogues.V1, InMemoryPlanRepository(seed))

public val vegQuick: List<RecipeId> =
  RecipeCatalogues.V1.recipes
    .filter { it.available && RecipeTags.VEGETARIAN in it.tags && it.prepMinutes < 30 }
    .take(3)
    .map { it.id }

public fun op(
  planId: String = "week-1",
  base: Int = 0,
  servings: Int = 2,
  ids: List<RecipeId> = vegQuick,
): SaveOperation = SaveOperation(planId, base, servings, ids)
