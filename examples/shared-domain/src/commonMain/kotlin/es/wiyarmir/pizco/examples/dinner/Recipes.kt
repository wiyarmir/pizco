package es.wiyarmir.pizco.examples.dinner

import kotlin.jvm.JvmInline
import kotlinx.serialization.Serializable

@Serializable @JvmInline public value class RecipeId(public val value: String)

@Serializable public data class Ingredient(val name: String, val quantity: String)

@Serializable
public data class Recipe(
  val id: RecipeId,
  val title: String,
  val tags: Set<String>,
  val prepMinutes: Int,
  val baseServings: Int,
  val ingredients: List<Ingredient>,
  val available: Boolean = true,
)

public object RecipeTags {
  public const val VEGETARIAN: String = "vegetarian"
  public const val VEGAN: String = "vegan"
  public const val GLUTEN_FREE: String = "gluten_free"
  public const val DAIRY_FREE: String = "dairy_free"
  public const val QUICK: String = "quick"
  public const val SPICY: String = "spicy"
  public val ALL: List<String> = listOf(VEGETARIAN, VEGAN, GLUTEN_FREE, DAIRY_FREE, QUICK, SPICY)
}

public data class RecipeCatalogue(val id: String, val recipes: List<Recipe>) {
  public fun find(id: RecipeId): Recipe? = recipes.firstOrNull { it.id == id }
}

private val v1Recipes: List<Recipe> =
  listOf(
    Recipe(
      id = RecipeId("veg-chickpea-curry"),
      title = "Chickpea coconut curry",
      tags =
        setOf(
          RecipeTags.VEGETARIAN,
          RecipeTags.VEGAN,
          RecipeTags.GLUTEN_FREE,
          RecipeTags.DAIRY_FREE,
        ),
      prepMinutes = 25,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("chickpeas", "2 cans"),
          Ingredient("coconut milk", "400 ml"),
          Ingredient("onion", "1"),
          Ingredient("curry powder", "2 tbsp"),
          Ingredient("spinach", "100 g"),
        ),
    ),
    Recipe(
      id = RecipeId("veg-caprese-salad"),
      title = "Caprese salad",
      tags = setOf(RecipeTags.VEGETARIAN, RecipeTags.GLUTEN_FREE, RecipeTags.QUICK),
      prepMinutes = 10,
      baseServings = 2,
      ingredients =
        listOf(
          Ingredient("tomatoes", "3"),
          Ingredient("mozzarella", "150 g"),
          Ingredient("basil", "1 handful"),
          Ingredient("olive oil", "2 tbsp"),
        ),
    ),
    Recipe(
      id = RecipeId("veg-lentil-soup"),
      title = "Red lentil soup",
      tags =
        setOf(
          RecipeTags.VEGETARIAN,
          RecipeTags.VEGAN,
          RecipeTags.GLUTEN_FREE,
          RecipeTags.DAIRY_FREE,
          RecipeTags.QUICK,
        ),
      prepMinutes = 20,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("red lentils", "200 g"),
          Ingredient("carrot", "2"),
          Ingredient("onion", "1"),
          Ingredient("vegetable stock", "1 l"),
          Ingredient("cumin", "1 tsp"),
        ),
    ),
    Recipe(
      id = RecipeId("veg-caprese-panini"),
      title = "Caprese panini",
      tags = setOf(RecipeTags.VEGETARIAN, RecipeTags.QUICK),
      prepMinutes = 15,
      baseServings = 2,
      ingredients =
        listOf(
          Ingredient("ciabatta", "2"),
          Ingredient("mozzarella", "100 g"),
          Ingredient("tomato", "1"),
          Ingredient("basil pesto", "2 tbsp"),
        ),
    ),
    Recipe(
      id = RecipeId("veg-mushroom-risotto"),
      title = "Mushroom risotto",
      tags = setOf(RecipeTags.VEGETARIAN, RecipeTags.GLUTEN_FREE),
      prepMinutes = 35,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("arborio rice", "300 g"),
          Ingredient("mushrooms", "250 g"),
          Ingredient("vegetable stock", "1 l"),
          Ingredient("parmesan", "50 g"),
          Ingredient("white wine", "100 ml"),
          Ingredient("butter", "30 g"),
        ),
    ),
    Recipe(
      id = RecipeId("veg-greek-salad"),
      title = "Greek salad",
      tags = setOf(RecipeTags.VEGETARIAN, RecipeTags.GLUTEN_FREE, RecipeTags.QUICK),
      prepMinutes = 15,
      baseServings = 2,
      ingredients =
        listOf(
          Ingredient("cucumber", "1"),
          Ingredient("tomatoes", "3"),
          Ingredient("feta", "150 g"),
          Ingredient("olives", "80 g"),
          Ingredient("red onion", "1/2"),
          Ingredient("olive oil", "2 tbsp"),
        ),
    ),
    Recipe(
      id = RecipeId("veg-stuffed-peppers"),
      title = "Quinoa stuffed peppers",
      tags =
        setOf(
          RecipeTags.VEGETARIAN,
          RecipeTags.VEGAN,
          RecipeTags.GLUTEN_FREE,
          RecipeTags.DAIRY_FREE,
        ),
      prepMinutes = 40,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("bell peppers", "4"),
          Ingredient("quinoa", "200 g"),
          Ingredient("black beans", "1 can"),
          Ingredient("corn", "100 g"),
          Ingredient("tomato sauce", "200 ml"),
        ),
    ),
    Recipe(
      id = RecipeId("veg-tofu-stir-fry"),
      title = "Spicy tofu stir-fry",
      tags =
        setOf(
          RecipeTags.VEGETARIAN,
          RecipeTags.VEGAN,
          RecipeTags.DAIRY_FREE,
          RecipeTags.QUICK,
          RecipeTags.SPICY,
        ),
      prepMinutes = 18,
      baseServings = 2,
      ingredients =
        listOf(
          Ingredient("firm tofu", "300 g"),
          Ingredient("broccoli", "1 head"),
          Ingredient("bell pepper", "1"),
          Ingredient("soy sauce", "3 tbsp"),
          Ingredient("chili flakes", "1 tsp"),
          Ingredient("garlic", "2 cloves"),
        ),
    ),
    Recipe(
      id = RecipeId("veg-eggplant-parmesan"),
      title = "Eggplant parmesan",
      tags = setOf(RecipeTags.VEGETARIAN),
      prepMinutes = 50,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("eggplant", "2"),
          Ingredient("mozzarella", "200 g"),
          Ingredient("parmesan", "50 g"),
          Ingredient("tomato sauce", "400 ml"),
          Ingredient("breadcrumbs", "100 g"),
          Ingredient("eggs", "2"),
        ),
    ),
    Recipe(
      id = RecipeId("veg-shakshuka"),
      title = "Shakshuka",
      tags = setOf(RecipeTags.VEGETARIAN, RecipeTags.GLUTEN_FREE, RecipeTags.SPICY),
      prepMinutes = 25,
      baseServings = 2,
      ingredients =
        listOf(
          Ingredient("eggs", "4"),
          Ingredient("tomatoes", "6"),
          Ingredient("bell pepper", "1"),
          Ingredient("onion", "1"),
          Ingredient("paprika", "1 tsp"),
          Ingredient("chili powder", "1/2 tsp"),
        ),
    ),
    Recipe(
      id = RecipeId("veg-margherita-pizza"),
      title = "Margherita pizza",
      tags = setOf(RecipeTags.VEGETARIAN),
      prepMinutes = 45,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("pizza dough", "1"),
          Ingredient("tomato sauce", "150 ml"),
          Ingredient("mozzarella", "200 g"),
          Ingredient("basil", "1 handful"),
        ),
    ),
    Recipe(
      id = RecipeId("veg-avocado-toast"),
      title = "Avocado toast",
      tags =
        setOf(RecipeTags.VEGETARIAN, RecipeTags.VEGAN, RecipeTags.DAIRY_FREE, RecipeTags.QUICK),
      prepMinutes = 10,
      baseServings = 2,
      ingredients =
        listOf(
          Ingredient("sourdough bread", "4 slices"),
          Ingredient("avocado", "2"),
          Ingredient("lemon", "1/2"),
          Ingredient("chili flakes", "1 pinch"),
        ),
    ),
    Recipe(
      id = RecipeId("veg-veggie-tacos"),
      title = "Black bean veggie tacos",
      tags =
        setOf(
          RecipeTags.VEGETARIAN,
          RecipeTags.VEGAN,
          RecipeTags.DAIRY_FREE,
          RecipeTags.QUICK,
          RecipeTags.SPICY,
        ),
      prepMinutes = 20,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("corn tortillas", "8"),
          Ingredient("black beans", "1 can"),
          Ingredient("avocado", "1"),
          Ingredient("lime", "1"),
          Ingredient("salsa", "100 ml"),
          Ingredient("cilantro", "1 handful"),
        ),
    ),
    Recipe(
      id = RecipeId("veg-broccoli-cheddar-soup"),
      title = "Broccoli cheddar soup",
      tags = setOf(RecipeTags.VEGETARIAN, RecipeTags.GLUTEN_FREE),
      prepMinutes = 30,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("broccoli", "2 heads"),
          Ingredient("cheddar", "200 g"),
          Ingredient("vegetable stock", "800 ml"),
          Ingredient("onion", "1"),
          Ingredient("cream", "100 ml"),
        ),
      available = false,
    ),
    Recipe(
      id = RecipeId("veg-ratatouille"),
      title = "Ratatouille",
      tags =
        setOf(
          RecipeTags.VEGETARIAN,
          RecipeTags.VEGAN,
          RecipeTags.GLUTEN_FREE,
          RecipeTags.DAIRY_FREE,
        ),
      prepMinutes = 45,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("eggplant", "1"),
          Ingredient("zucchini", "2"),
          Ingredient("bell pepper", "1"),
          Ingredient("tomatoes", "4"),
          Ingredient("onion", "1"),
          Ingredient("herbes de Provence", "1 tsp"),
        ),
    ),
    Recipe(
      id = RecipeId("chicken-stir-fry"),
      title = "Chicken stir-fry",
      tags = setOf(RecipeTags.GLUTEN_FREE, RecipeTags.DAIRY_FREE, RecipeTags.QUICK),
      prepMinutes = 20,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("chicken breast", "500 g"),
          Ingredient("broccoli", "1 head"),
          Ingredient("carrot", "2"),
          Ingredient("soy sauce", "3 tbsp"),
          Ingredient("garlic", "2 cloves"),
          Ingredient("ginger", "1 tbsp"),
        ),
    ),
    Recipe(
      id = RecipeId("beef-tacos"),
      title = "Beef tacos",
      tags = setOf(RecipeTags.DAIRY_FREE, RecipeTags.SPICY, RecipeTags.QUICK),
      prepMinutes = 20,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("ground beef", "500 g"),
          Ingredient("corn tortillas", "8"),
          Ingredient("taco seasoning", "1 packet"),
          Ingredient("lettuce", "1/2 head"),
          Ingredient("salsa", "100 ml"),
        ),
    ),
    Recipe(
      id = RecipeId("chicken-stir-fry-thai"),
      title = "Thai basil chicken",
      tags = setOf(RecipeTags.GLUTEN_FREE, RecipeTags.DAIRY_FREE, RecipeTags.SPICY),
      prepMinutes = 25,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("chicken thighs", "500 g"),
          Ingredient("thai basil", "1 bunch"),
          Ingredient("chili", "3"),
          Ingredient("garlic", "4 cloves"),
          Ingredient("fish sauce", "2 tbsp"),
          Ingredient("soy sauce", "1 tbsp"),
        ),
    ),
    Recipe(
      id = RecipeId("salmon-teriyaki"),
      title = "Salmon teriyaki",
      tags = setOf(RecipeTags.DAIRY_FREE),
      prepMinutes = 30,
      baseServings = 2,
      ingredients =
        listOf(
          Ingredient("salmon fillets", "2"),
          Ingredient("soy sauce", "3 tbsp"),
          Ingredient("mirin", "2 tbsp"),
          Ingredient("brown sugar", "1 tbsp"),
          Ingredient("rice", "150 g"),
        ),
    ),
    Recipe(
      id = RecipeId("beef-bolognese"),
      title = "Beef bolognese",
      tags = setOf(RecipeTags.DAIRY_FREE),
      prepMinutes = 60,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("ground beef", "500 g"),
          Ingredient("tomato passata", "700 ml"),
          Ingredient("onion", "1"),
          Ingredient("carrot", "1"),
          Ingredient("celery", "1 stalk"),
          Ingredient("pasta", "400 g"),
        ),
    ),
    Recipe(
      id = RecipeId("pork-fried-rice"),
      title = "Pork fried rice",
      tags = setOf(RecipeTags.DAIRY_FREE, RecipeTags.QUICK),
      prepMinutes = 20,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("pork loin", "300 g"),
          Ingredient("rice", "400 g"),
          Ingredient("eggs", "2"),
          Ingredient("peas", "100 g"),
          Ingredient("soy sauce", "2 tbsp"),
        ),
      available = false,
    ),
    Recipe(
      id = RecipeId("shrimp-scampi"),
      title = "Shrimp scampi",
      tags = setOf(RecipeTags.DAIRY_FREE),
      prepMinutes = 25,
      baseServings = 2,
      ingredients =
        listOf(
          Ingredient("shrimp", "400 g"),
          Ingredient("linguine", "250 g"),
          Ingredient("garlic", "4 cloves"),
          Ingredient("white wine", "100 ml"),
          Ingredient("lemon", "1"),
          Ingredient("parsley", "1 handful"),
        ),
    ),
    Recipe(
      id = RecipeId("turkey-meatballs"),
      title = "Turkey meatballs with pasta",
      tags = setOf(RecipeTags.DAIRY_FREE),
      prepMinutes = 35,
      baseServings = 4,
      ingredients =
        listOf(
          Ingredient("ground turkey", "500 g"),
          Ingredient("breadcrumbs", "50 g"),
          Ingredient("egg", "1"),
          Ingredient("tomato sauce", "400 ml"),
          Ingredient("spaghetti", "400 g"),
          Ingredient("parmesan", "30 g"),
        ),
    ),
    Recipe(
      id = RecipeId("veg-hummus-wrap"),
      title = "Hummus veggie wrap",
      tags =
        setOf(RecipeTags.VEGETARIAN, RecipeTags.VEGAN, RecipeTags.DAIRY_FREE, RecipeTags.QUICK),
      prepMinutes = 12,
      baseServings = 2,
      ingredients =
        listOf(
          Ingredient("tortilla wraps", "2"),
          Ingredient("hummus", "150 g"),
          Ingredient("cucumber", "1/2"),
          Ingredient("carrot", "1"),
          Ingredient("spinach", "1 handful"),
        ),
    ),
  )

public object RecipeCatalogues {
  public const val V1_ID: String = "recipes-v1"
  public val V1: RecipeCatalogue = RecipeCatalogue(V1_ID, v1Recipes)

  public fun byId(id: String): RecipeCatalogue? = if (id == V1_ID) V1 else null
}
