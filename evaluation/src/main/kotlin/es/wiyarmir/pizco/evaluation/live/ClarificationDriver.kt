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

  val version: String = "shapes-v1"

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

    if (askedSoFar >= maxInteractions) {
      return Decision.HumanReview(Reason.max_interactions, question)
    }
    if (normalised.contains(" or ") || ALTERNATION_SLASH.containsMatchIn(normalised)) {
      return Decision.HumanReview(Reason.alternation, question)
    }
    if (YES_NO_PREFIXES.any { normalised.startsWith(it) }) {
      return Decision.HumanReview(Reason.yesno, question)
    }

    val matched = mutableSetOf<String>()
    if (matchesServings(normalised)) matched += "servings"
    if (matchesCount(normalised)) matched += "count"
    if (matchesDiet(normalised)) matched += "diet"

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

  private fun matchesServings(text: String) =
    QUANTITY_INTERROGATIVES.any { text.contains(it) } && SERVINGS_NOUNS.any { text.contains(it) }

  private fun matchesCount(text: String) =
    QUANTITY_INTERROGATIVES.any { text.contains(it) } && DINNER_NOUNS.any { text.contains(it) }

  private fun matchesDiet(text: String) =
    OPEN_INTERROGATIVES.any { text.contains(it) } && DIET_NOUNS.any { text.contains(it) }

  companion object {
    val SUPPORTED_KEYS: Set<String> = setOf("servings", "count", "diet")

    private val ALTERNATION_SLASH = Regex("[a-z]/[a-z]")
    private val YES_NO_PREFIXES = listOf("should", "do you", "would you", "is it", "can i", "shall")
    private val QUANTITY_INTERROGATIVES = listOf("how many", "number of", "for how many")
    private val SERVINGS_NOUNS = listOf("people", "persons", "servings", "guests", "serve")
    private val DINNER_NOUNS = listOf("dinners", "meals", "days", "evenings")
    private val OPEN_INTERROGATIVES = listOf("any", "which", "what")
    private val DIET_NOUNS = listOf("diet", "dietary", "restrictions", "preferences", "allergies")
  }
}
