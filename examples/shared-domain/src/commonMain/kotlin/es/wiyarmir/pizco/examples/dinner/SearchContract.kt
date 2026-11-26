package es.wiyarmir.pizco.examples.dinner

/** How `search_recipes` matches its `query` (spec §2.5). */
public enum class SearchMatching {
  TITLE_OR_INGREDIENT,
  TITLE_INGREDIENT_OR_TAG,
}

public data class SearchDescriptions(
  val tool: String,
  val query: String,
  val tags: String,
  val maxPrepMinutes: String,
  val limit: String,
)

/**
 * One `search_recipes` contract arm of the M4.4 experiment (spec §2): its tool version, its
 * advertised descriptions, its matching rule and whether the output carries the recovery hint.
 */
public data class SearchContract(
  val id: String,
  val version: Int,
  val descriptions: SearchDescriptions,
  val matching: SearchMatching,
  val feedback: Boolean,
)

/**
 * The five arms. Their wording is written once and frozen by the pre-registration; it is never
 * tuned in response to a smoke or a result (spec §2.3, §3.5).
 */
public object SearchContracts {
  private val a0Descriptions =
    SearchDescriptions(
      tool = "Finds recipes by tags, maximum preparation minutes and a text query.",
      query =
        "Optional case-insensitive substring of a recipe title or ingredient name. " +
          "Omit or use null when filtering only by dietary tags or preparation time. " +
          "All supplied filters must match; tags are not searched by this text query.",
      tags = "Dietary or recipe tags that must all be present. Omit or use null for no tag filter.",
      maxPrepMinutes =
        "Inclusive maximum preparation time in minutes. Omit or use null for no time limit.",
      limit =
        "Maximum recipes returned, from 1 to 10; defaults to 5 when omitted or null. " +
          "Results are ordered by preparation time, then title.",
    )

  private val aDescriptions =
    SearchDescriptions(
      tool =
        "Finds recipes by tags, maximum preparation minutes and a text query. " +
          "Requirements such as vegetarian, vegan, gluten-free, dairy-free, quick or spicy " +
          "go in tags and a time limit goes in maxPrepMinutes; " +
          "query only searches recipe titles and ingredient names.",
      query =
        "Optional case-insensitive substring of a recipe title or ingredient name, " +
          "for a dish or ingredient the user names. " +
          "Tags and preparation times are not searched by this text query, " +
          "so a word such as vegan, gluten-free, quick or spicy goes in tags " +
          "and a time limit goes in maxPrepMinutes, not here. " +
          "Omit or use null when no dish or ingredient is named. " +
          "All supplied filters must match.",
      tags =
        "Dietary or recipe tags that must all be present. " +
          "Use tags for requirements such as vegetarian, vegan, gluten-free, dairy-free, " +
          "quick or spicy rather than putting those words in query. " +
          "Omit or use null for no tag filter.",
      maxPrepMinutes =
        "Inclusive maximum preparation time in minutes. " +
          "Use it for any time limit the user gives rather than putting time words in query. " +
          "Omit or use null for no time limit.",
      limit =
        "Maximum recipes returned, from 1 to 10; defaults to 5 when omitted or null. " +
          "Results are ordered by preparation time, then title. " +
          "This is a count of recipes, not a time limit; a time limit goes in maxPrepMinutes.",
    )

  /** B's one sentence stating what the two hint fields mean (spec §2.4). */
  private const val HINT_SENTENCE: String =
    "When query is supplied and no recipes are returned, the output also has " +
      "matchesWithoutQuery, the number of available recipes that meet the other supplied " +
      "filters, counted before the limit, and queryMatchedNothing, true when that number " +
      "is above zero, meaning the text query is what emptied the result."

  private fun SearchDescriptions.withHintSentence(): SearchDescriptions =
    copy(tool = "$tool $HINT_SENTENCE")

  /** Control (§2.2): today's contract. */
  public val A0: SearchContract =
    SearchContract("A0", 1, a0Descriptions, SearchMatching.TITLE_OR_INGREDIENT, feedback = false)

  /** Wording only (§2.3). */
  public val A: SearchContract =
    SearchContract("A", 1, aDescriptions, SearchMatching.TITLE_OR_INGREDIENT, feedback = false)

  /** Recovery feedback (§2.4). */
  public val B: SearchContract =
    SearchContract(
      "B",
      2,
      a0Descriptions.withHintSentence(),
      SearchMatching.TITLE_OR_INGREDIENT,
      feedback = true,
    )

  /** Matching extended to canonical tags (§2.5). */
  public val C: SearchContract =
    SearchContract(
      "C",
      2,
      a0Descriptions.copy(
        query =
          "Optional case-insensitive substring of a recipe title, ingredient name or canonical " +
            "tag (vegetarian, vegan, gluten_free, dairy_free, quick, spicy). " +
            "Omit or use null when filtering only by dietary tags or preparation time. " +
            "All supplied filters must match."
      ),
      SearchMatching.TITLE_INGREDIENT_OR_TAG,
      feedback = false,
    )

  /** A's wording plus B's output fields and sentence (§2.6). */
  public val AB: SearchContract =
    SearchContract(
      "A+B",
      2,
      aDescriptions.withHintSentence(),
      SearchMatching.TITLE_OR_INGREDIENT,
      feedback = true,
    )

  public val ALL: List<SearchContract> = listOf(A0, A, B, C, AB)

  public fun byId(id: String): SearchContract? = ALL.firstOrNull { it.id == id }
}
