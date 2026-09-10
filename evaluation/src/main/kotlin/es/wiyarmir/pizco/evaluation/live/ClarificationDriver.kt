package es.wiyarmir.pizco.evaluation.live

/**
 * Classifies `AwaitingInput` questions into a closed set of supported shapes and answers them from
 * a task's fixed [answers], or ends the attempt as `HUMAN_REVIEW`. The driver never fabricates an
 * answer. [version] is frozen across all report sets of milestone 2.2 — see the golden table in
 * `ClarificationDriverTest`.
 */
class ClarificationDriver(
  private val answers: Map<String, String>,
  private val maxInteractions: Int,
) {
  init {
    require(ClarificationDriver.SUPPORTED_KEYS.containsAll(answers.keys)) {
      "answers may only name supported keys: ${answers.keys - ClarificationDriver.SUPPORTED_KEYS}"
    }
  }

  val version: String = "shapes-v2"

  sealed interface Decision {
    data class Answer(val key: String, val text: String) : Decision

    data class HumanReview(val reason: Reason, val question: String) : Decision
  }

  enum class Reason {
    compound,
    alternation,
    yesno,
    unmatched,
    unsupported_key,
    max_interactions,
  }

  /** [askedSoFar] is the number of questions already answered in this attempt. */
  fun decide(question: String, askedSoFar: Int): Decision {
    val normalised = question.lowercase().trim().replace(Regex("\\s+"), " ")
    val tokens = TOKEN_PATTERN.findAll(normalised).map { it.value }.toList()

    if (askedSoFar >= maxInteractions) {
      return Decision.HumanReview(Reason.max_interactions, question)
    }
    if (tokens.contains("or") || ALTERNATION_SLASH.containsMatchIn(normalised)) {
      return Decision.HumanReview(Reason.alternation, question)
    }
    if (YES_NO_PREFIXES.any { startsWithPhrase(tokens, it) }) {
      return Decision.HumanReview(Reason.yesno, question)
    }

    // Two questions in one turn are two decisions, and the driver makes one: a second question mark
    // is compound whatever the clauses say.
    if (normalised.count { it == '?' } > 1) {
      return Decision.HumanReview(Reason.compound, question)
    }

    // Classify each clause on its own. Matching the whole question at once would answer "how many
    // people are adults and how many people are children?" with the single `servings` answer, since
    // both clauses carry the same shape and a set of keys cannot tell one clause from two.
    val matched = shapesOfClauses(CLAUSE_SEPARATOR.split(normalised))

    return when {
      matched.size > 1 -> Decision.HumanReview(Reason.compound, question)
      matched.isEmpty() -> Decision.HumanReview(Reason.unmatched, question)
      else -> {
        val key = matched.single()
        val text = answers[key]
        if (text == null) Decision.HumanReview(Reason.unsupported_key, question)
        else Decision.Answer(key, text)
      }
    }
  }

  /**
   * Every (clause, shape) match across the question, in order; more than one is compound.
   *
   * A clause that carries no interrogative of its own inherits the preceding clause's — "how many
   * people and meals?" asks two things, and the second half elides the "how many" rather than
   * dropping it. A clause with neither an interrogative nor a shape noun ("if any") matches nothing
   * and leaves the inherited interrogative alone, so "what dietary restrictions, if any?" is still
   * one `diet` question.
   */
  private fun shapesOfClauses(clauses: List<String>): List<String> {
    var quantity = false
    var open = false
    return buildList {
      for (clause in clauses) {
        val tokens = TOKEN_PATTERN.findAll(clause).map { it.value }.toList()
        val ownQuantity = QUANTITY_INTERROGATIVES.any { containsPhrase(tokens, it) }
        val ownOpen = OPEN_INTERROGATIVES.any { tokens.contains(it) }
        if (ownQuantity || ownOpen) {
          quantity = ownQuantity
          open = ownOpen
        }
        if (quantity && SERVINGS_NOUNS.any { tokens.contains(it) }) add("servings")
        if (quantity && DINNER_NOUNS.any { tokens.contains(it) }) add("count")
        if (open && DIET_NOUNS.any { tokens.contains(it) }) add("diet")
      }
    }
  }

  /** True if [phrase] (a sequence of words) occurs as consecutive tokens anywhere in [tokens]. */
  private fun containsPhrase(tokens: List<String>, phrase: List<String>): Boolean {
    if (phrase.size > tokens.size) return false
    return (0..tokens.size - phrase.size).any { start ->
      tokens.subList(start, start + phrase.size) == phrase
    }
  }

  /**
   * True if [phrase] occurs as the first tokens of [tokens] (leading punctuation/quotes ignored).
   */
  private fun startsWithPhrase(tokens: List<String>, phrase: List<String>): Boolean {
    if (phrase.size > tokens.size) return false
    return tokens.subList(0, phrase.size) == phrase
  }

  companion object {
    val SUPPORTED_KEYS: Set<String> = setOf("servings", "count", "diet")

    // Words only; punctuation, quotes and slashes are token separators. This deliberately drops
    // apostrophes ("what's" tokenises to "what", "s"), which is fine for the whole-word terms
    // below.
    private val TOKEN_PATTERN = Regex("[a-z]+")

    // Anchored to whole words on both sides so it only fires on a genuine "word/word" alternative
    // (e.g. "hot/cold"), not on stray punctuation; it doesn't try to distinguish that shape from
    // an unrelated slash use (a fraction, a path fragment) — none of the supported question shapes
    // use a slash, so this shape of false positive is accepted deliberately.
    private val ALTERNATION_SLASH = Regex("\\b[a-z]+/[a-z]+\\b")

    // Clause boundaries: the conjunctions that join two questions, and the punctuation that ends
    // one. A clause that carries no shape ("if any") contributes nothing, so "what dietary
    // restrictions, if any?" is still one `diet` question.
    private val CLAUSE_SEPARATOR = Regex("\\band\\b|\\balso\\b|\\bplus\\b|[,;?]")

    private val YES_NO_PREFIXES =
      listOf(
        listOf("should"),
        listOf("do", "you"),
        listOf("would", "you"),
        listOf("is", "it"),
        listOf("can", "i"),
        listOf("shall"),
      )
    private val QUANTITY_INTERROGATIVES =
      listOf(listOf("how", "many"), listOf("number", "of"), listOf("for", "how", "many"))
    private val SERVINGS_NOUNS = setOf("people", "persons", "servings", "guests", "serve")
    private val DINNER_NOUNS = setOf("dinners", "meals", "days", "evenings")
    private val OPEN_INTERROGATIVES = setOf("any", "which", "what")
    private val DIET_NOUNS = setOf("diet", "dietary", "restrictions", "preferences", "allergies")
  }
}
