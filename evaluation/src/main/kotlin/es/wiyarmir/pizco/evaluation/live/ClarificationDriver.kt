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
    if (askedSoFar >= maxInteractions) {
      return Decision.HumanReview(Reason.max_interactions, question)
    }
    return when (val shape = shapeOf(question)) {
      is Shape.Unresolved -> Decision.HumanReview(shape.reason, question)
      is Shape.Key -> {
        val text = answers[shape.key]
        if (text == null) Decision.HumanReview(Reason.unsupported_key, question)
        else Decision.Answer(shape.key, text)
      }
    }
  }

  /**
   * The one supported key [question] resolves to, or null when it does not resolve to exactly one
   * (alternation, yes/no, compound or unmatched). Independent of [answers] and [maxInteractions]:
   * this is the classifier [decide] is built on, and what the corpus `questionAbout` predicate
   * reads.
   */
  fun classify(question: String): String? = (shapeOf(question) as? Shape.Key)?.key

  private sealed interface Shape {
    data class Key(val key: String) : Shape

    data class Unresolved(val reason: Reason) : Shape
  }

  private fun shapeOf(question: String): Shape {
    val normalised = question.lowercase().trim().replace(Regex("\\s+"), " ")
    val tokens = TOKEN_PATTERN.findAll(normalised).map { it.value }.toList()

    if (tokens.contains("or") || ALTERNATION_SLASH.containsMatchIn(normalised)) {
      return Shape.Unresolved(Reason.alternation)
    }
    if (YES_NO_PREFIXES.any { startsWithPhrase(tokens, it) }) {
      return Shape.Unresolved(Reason.yesno)
    }

    // Two questions in one turn are two decisions, and the driver makes one: a second question mark
    // is compound whatever the clauses say.
    if (normalised.count { it == '?' } > 1) {
      return Shape.Unresolved(Reason.compound)
    }

    // Count the requested items clause by clause. Matching the whole question at once would answer
    // "how many people are adults and how many people are children?" with the single `servings`
    // answer, since both clauses carry the same shape and a set of keys cannot tell one clause
    // from two.
    val requests = requestsIn(CLAUSE_SEPARATOR.split(normalised))
    val resolved = requests.flatMap { it.shapes }

    return when {
      requests.size > 1 || resolved.size > 1 -> Shape.Unresolved(Reason.compound)
      resolved.isEmpty() -> Shape.Unresolved(Reason.unmatched)
      else -> Shape.Key(resolved.single())
    }
  }

  /**
   * One entry per **requested item**: a clause carrying a shape noun, resolved to the shapes it
   * matches or to nothing.
   */
  private class Request(val shapes: List<String>)

  /**
   * The requested items of a question, in order. More than one is compound, whether or not the
   * driver could resolve them.
   *
   * A clause carrying a shape noun is one request. Its interrogative is its own when it has one,
   * and otherwise the one inherited from the last clause that both carried a noun and stated an
   * interrogative — the second half of "how many people and meals?" elides the "how many" rather
   * than dropping it.
   *
   * A clause with **no shape noun** is an unresolved request when it carries a question marker of
   * its own — a question word ([QUESTION_WORDS]), the phrase "number of", or a leading auxiliary
   * ([CLAUSE_AUXILIARIES]) — because "and what time should I cook?" asks for something this driver
   * does not support, not for nothing. A clause with neither a shape noun nor a question marker is
   * ignored and changes nothing, inherited state included: "if any", "adults and children
   * included", "please". Note that "any" is not a question marker, which is what keeps "what
   * dietary restrictions, if any?" one `diet` question.
   *
   * A request the interrogative does not resolve is still a request. "How many people are you
   * cooking for, and do you have dietary restrictions?" asks two things, and answering the first
   * because the second matched no shape would be the fabrication this driver exists to avoid.
   */
  private fun requestsIn(clauses: List<String>): List<Request> {
    var quantity = false
    var open = false
    return buildList {
      for (clause in clauses) {
        val tokens = TOKEN_PATTERN.findAll(clause).map { it.value }.toList()
        val servingsNoun = SERVINGS_NOUNS.any { tokens.contains(it) }
        val dinnerNoun = DINNER_NOUNS.any { tokens.contains(it) }
        val dietNoun = DIET_NOUNS.any { tokens.contains(it) }
        if (!servingsNoun && !dinnerNoun && !dietNoun) {
          if (hasQuestionMarker(tokens)) add(Request(emptyList()))
          continue
        }

        val ownQuantity = QUANTITY_INTERROGATIVES.any { containsPhrase(tokens, it) }
        val ownOpen = OPEN_INTERROGATIVES.any { tokens.contains(it) }
        if (ownQuantity || ownOpen) {
          quantity = ownQuantity
          open = ownOpen
        }
        add(
          Request(
            buildList {
              if (quantity && servingsNoun) add("servings")
              if (quantity && dinnerNoun) add("count")
              if (open && dietNoun) add("diet")
            }
          )
        )
      }
    }
  }

  /**
   * True if a nounless clause asks something of its own: a question word, "number of", or a leading
   * auxiliary. Such a clause is an unresolved request rather than a harmless qualifier.
   */
  private fun hasQuestionMarker(tokens: List<String>): Boolean =
    tokens.any { it in QUESTION_WORDS } ||
      containsPhrase(tokens, listOf("number", "of")) ||
      tokens.firstOrNull() in CLAUSE_AUXILIARIES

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
    // one. What a clause means is decided in `requestsIn`, which is where a clause carrying no
    // shape noun is dropped entirely.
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
    // Question markers for a clause that carries no shape noun. Deliberately excludes "any", so
    // "if any" stays a harmless qualifier rather than a second request.
    private val QUESTION_WORDS =
      setOf("how", "what", "which", "when", "where", "who", "whom", "whose", "why", "whether")
    private val CLAUSE_AUXILIARIES =
      YES_NO_PREFIXES.mapTo(mutableSetOf()) { it.first() } + setOf("are", "could", "will")

    private val QUANTITY_INTERROGATIVES =
      listOf(listOf("how", "many"), listOf("number", "of"), listOf("for", "how", "many"))
    private val SERVINGS_NOUNS = setOf("people", "persons", "servings", "guests", "serve")
    private val DINNER_NOUNS = setOf("dinners", "meals", "days", "evenings")
    private val OPEN_INTERROGATIVES = setOf("any", "which", "what")
    private val DIET_NOUNS = setOf("diet", "dietary", "restrictions", "preferences", "allergies")
  }
}
