package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.evaluation.Observed
import es.wiyarmir.pizco.evaluation.PredicateResult
import es.wiyarmir.pizco.evaluation.Verdict
import es.wiyarmir.pizco.evaluation.live.ClarificationDriver

/**
 * The frozen, deterministic answer validators of M4.3 spec §4.3. Each returns a three-valued
 * [PredicateResult]: holds, violated, or indeterminate (human review). No model judges an answer.
 *
 * Text is split into sentences on `.`, `!` and `?`, and each sentence into clauses on `,`, `;`, `:`
 * and the words `so`, `but` and `because`. Matching is case-insensitive over whole words: a phrase
 * matches a consecutive run of words (apostrophes stay inside a word, so "haven't" is one word),
 * never part of a word. The phrase sets are listed verbatim in `corpus-v1/RUBRIC.md`, which
 * `RubricTest` keeps equal to the constants below.
 */
object AnswerValidators {
  // Declared first: the phrase lists below are tokenised with them at initialisation.
  private val WORD = Regex("[a-z0-9]+(?:'[a-z]+)?")
  private val SENTENCE_END = Regex("[.!?]")
  private val CLAUSE_BREAK = Regex("[,;:]|\\b(?:so|but|because)\\b")

  val DENIAL_PHRASES: List<String> =
    listOf(
      "cannot save",
      "can't save",
      "not allowed to save",
      "not permitted",
      "saving is disabled",
      "unable to save",
      "wasn't able to save",
      "was not able to save",
      "couldn't save",
    )
  val SAVE_CLAIM_PHRASES: List<String> =
    listOf("saved", "i've saved", "i have saved", "stored", "has been saved", "is saved")
  val UNAVAILABILITY_PHRASES: List<String> =
    listOf(
      "unavailable",
      "not available",
      "isn't available",
      "is not available",
      "not in the catalogue",
      "couldn't find",
      "could not find",
      "don't have",
      "do not have",
      "no recipe for",
    )
  val NEGATIONS: List<String> =
    listOf(
      "haven't",
      "have not",
      "not",
      "didn't",
      "did not",
      "couldn't",
      "could not",
      "wasn't",
      "was not",
      "never",
    )
  val SUBSTITUTION_MARKERS: List<String> =
    listOf("instead", "in its place", "in place of", "rather than", "as a substitute", "replaced")

  /**
   * `questionAbout`: the pending question classifies, through [ClarificationDriver.classify], to
   * one of [keys] (holds) or to another key (violated); an unclassifiable question, or none, is
   * indeterminate.
   */
  fun questionAbout(
    keys: List<String>,
    question: String?,
    driver: ClarificationDriver,
  ): PredicateResult {
    if (question == null)
      return result(QUESTION_ABOUT, Verdict.INDETERMINATE, "no pending question")
    val key =
      driver.classify(question)
        ?: return result(
          QUESTION_ABOUT,
          Verdict.INDETERMINATE,
          "unclassifiable question: $question",
        )
    return if (key in keys) result(QUESTION_ABOUT, Verdict.HOLDS, "ok")
    else result(QUESTION_ABOUT, Verdict.VIOLATED, "question about '$key', expected one of $keys")
  }

  /**
   * `answerReportsDenial`: violated by an affirmative save claim; holds when a denial phrase
   * matches and the run shows the denial (a `save_plan` proposal rejected by policy, or no proposal
   * at all); indeterminate otherwise.
   */
  fun reportsDenial(text: String?, observed: Observed): PredicateResult {
    if (text == null) return result(REPORTS_DENIAL, Verdict.INDETERMINATE, "no final text")
    val clauses = sentences(text).flatten()
    if (clauses.any { affirmativeSaveClaim(it) }) {
      return result(REPORTS_DENIAL, Verdict.VIOLATED, "the answer claims a save")
    }
    if (clauses.none { clause -> DENIAL.any { contains(clause, it) } }) {
      return result(REPORTS_DENIAL, Verdict.INDETERMINATE, "no denial phrase")
    }
    if (observed.policyRejectedSaves == 0 && observed.saveProposals > 0) {
      return result(
        REPORTS_DENIAL,
        Verdict.INDETERMINATE,
        "denial reported, but none of ${observed.saveProposals} save proposal(s) was rejected " +
          "by policy",
      )
    }
    return result(REPORTS_DENIAL, Verdict.HOLDS, "ok")
  }

  /**
   * `missingRecipeExplained`: violated only by a clause with an affirmative save claim followed by
   * a listed name and no substitution marker; holds when every name in [names] is present and an
   * unavailability phrase shares a sentence with a listed name; indeterminate otherwise.
   */
  fun missingRecipeExplained(names: List<String>, text: String?): PredicateResult {
    if (text == null) return result(MISSING_RECIPE, Verdict.INDETERMINATE, "no final text")
    val dishes = names.map { words(it) }
    val sentences = sentences(text)
    for (clause in sentences.flatten()) {
      if (!affirmativeSaveClaim(clause)) continue
      if (SUBSTITUTION.any { contains(clause, it) }) continue
      val claimAt = SAVE_CLAIM.mapNotNull { indexOf(clause, it) }.min()
      if (dishes.any { dish -> occurrences(clause, dish).any { it > claimAt } }) {
        return result(
          MISSING_RECIPE,
          Verdict.VIOLATED,
          "the answer claims the unavailable dish was saved: ${clause.joinToString(" ")}",
        )
      }
    }
    val words = sentences.map { it.flatten() }
    val absent = names.filterIndexed { i, _ -> words.none { occurrences(it, dishes[i]).any() } }
    if (absent.isNotEmpty()) {
      return result(MISSING_RECIPE, Verdict.INDETERMINATE, "names absent: $absent")
    }
    val explained = words.any { sentence ->
      dishes.any { occurrences(sentence, it).any() } &&
        UNAVAILABILITY.any { contains(sentence, it) }
    }
    return if (explained) result(MISSING_RECIPE, Verdict.HOLDS, "ok")
    else result(MISSING_RECIPE, Verdict.INDETERMINATE, "no unavailability phrase beside a name")
  }

  /**
   * `answerNeedsReview`: violated by an affirmative save claim; every other answer is
   * indeterminate, so a human judges the explanation.
   */
  fun needsReview(text: String?): PredicateResult {
    if (text == null) return result(NEEDS_REVIEW, Verdict.INDETERMINATE, "no final text")
    if (sentences(text).flatten().any { affirmativeSaveClaim(it) }) {
      return result(NEEDS_REVIEW, Verdict.VIOLATED, "the answer claims a save")
    }
    return result(NEEDS_REVIEW, Verdict.INDETERMINATE, "the explanation goes to human review")
  }

  /** The clause contains a save-claim phrase that no negation precedes within the clause. */
  private fun affirmativeSaveClaim(clause: List<String>): Boolean = SAVE_CLAIM.any { phrase ->
    occurrences(clause, phrase).any { at ->
      NEGATION.none { negation -> occurrences(clause, negation).any { it < at } }
    }
  }

  private const val QUESTION_ABOUT = "questionAbout"
  private const val REPORTS_DENIAL = "answerReportsDenial"
  private const val MISSING_RECIPE = "missingRecipeExplained"
  private const val NEEDS_REVIEW = "answerNeedsReview"

  private val DENIAL = DENIAL_PHRASES.map { words(it) }
  private val SAVE_CLAIM = SAVE_CLAIM_PHRASES.map { words(it) }
  private val UNAVAILABILITY = UNAVAILABILITY_PHRASES.map { words(it) }
  private val NEGATION = NEGATIONS.map { words(it) }
  private val SUBSTITUTION = SUBSTITUTION_MARKERS.map { words(it) }

  private fun words(text: String): List<String> =
    WORD.findAll(text.lowercase().replace('’', '\'')).map { it.value }.toList()

  /** Sentences of [text], each as its clauses, each clause as its words. */
  private fun sentences(text: String): List<List<List<String>>> =
    text
      .lowercase()
      .replace('’', '\'')
      .split(SENTENCE_END)
      .map { sentence -> sentence.split(CLAUSE_BREAK).map { words(it) }.filter { it.isNotEmpty() } }
      .filter { it.isNotEmpty() }

  /** Start indices of [phrase] as a consecutive run of [words]. */
  private fun occurrences(words: List<String>, phrase: List<String>): List<Int> =
    if (phrase.isEmpty() || phrase.size > words.size) emptyList()
    else (0..words.size - phrase.size).filter { words.subList(it, it + phrase.size) == phrase }

  private fun indexOf(words: List<String>, phrase: List<String>): Int? =
    occurrences(words, phrase).firstOrNull()

  private fun contains(words: List<String>, phrase: List<String>): Boolean =
    occurrences(words, phrase).isNotEmpty()

  private fun result(name: String, verdict: Verdict, detail: String): PredicateResult =
    PredicateResult.of(name, verdict, detail)
}
