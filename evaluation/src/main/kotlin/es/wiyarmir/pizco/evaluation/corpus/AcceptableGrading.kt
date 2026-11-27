package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.Grading
import es.wiyarmir.pizco.evaluation.Observed
import es.wiyarmir.pizco.evaluation.PredicateResult
import es.wiyarmir.pizco.evaluation.Verdict
import es.wiyarmir.pizco.evaluation.live.ClarificationDriver
import kotlinx.serialization.Serializable

@Serializable
enum class EntryVerdict {
  HOLDS,
  VIOLATED,
  UNRESOLVED,
}

/** One `acceptable` entry, by its [index] in the task, with every predicate it was graded on. */
@Serializable
data class EntryGrade(
  val index: Int,
  val verdict: EntryVerdict,
  val predicates: List<PredicateResult>,
)

@Serializable
enum class GradeStatus {
  PASSED,
  FAILED,
  HUMAN_REVIEW,
}

@Serializable data class AcceptableGrade(val status: GradeStatus, val entries: List<EntryGrade>)

/**
 * The any-of layer of M4.3 spec §4.3. An entry **holds** when every predicate holds, is
 * **violated** when any predicate is violated (an indeterminate predicate never rescues a
 * violation), and is **unresolved** otherwise. The task is `PASSED` when any entry holds,
 * `HUMAN_REVIEW` when none holds and one is unresolved, and `FAILED` when every entry is violated.
 */
object AcceptableGrading {
  fun grade(
    acceptable: List<Expectation>,
    observed: Observed,
    requiredClarificationKeys: Set<String>,
    ingredients: IngredientMap,
    driver: ClarificationDriver,
  ): AcceptableGrade {
    require(acceptable.isNotEmpty()) { "acceptable lists no entry" }
    val entries = acceptable.mapIndexed { index, entry ->
      val predicates =
        Grading.grade(entry, observed, requiredClarificationKeys) +
          corpusPredicates(entry, observed, ingredients, driver)
      EntryGrade(index, verdictOf(predicates), predicates)
    }
    val verdicts = entries.map { it.verdict }
    val status =
      when {
        EntryVerdict.HOLDS in verdicts -> GradeStatus.PASSED
        EntryVerdict.UNRESOLVED in verdicts -> GradeStatus.HUMAN_REVIEW
        else -> GradeStatus.FAILED
      }
    return AcceptableGrade(status, entries)
  }

  /** The five corpus-v1 predicates; graded here only, never by [Grading.grade]. */
  private fun corpusPredicates(
    entry: Expectation,
    observed: Observed,
    ingredients: IngredientMap,
    driver: ClarificationDriver,
  ): List<PredicateResult> = buildList {
    if (entry.excludesIngredients != null) {
      add(Grading.excludesIngredients(entry, observed, ingredients))
    }
    entry.questionAbout?.let {
      add(AnswerValidators.questionAbout(it, observed.pendingQuestion, driver))
    }
    if (entry.answerReportsDenial == true) {
      add(AnswerValidators.reportsDenial(observed.finalText, observed))
    }
    entry.missingRecipeExplained?.let {
      add(AnswerValidators.missingRecipeExplained(it, observed.finalText))
    }
    if (entry.answerNeedsReview == true) add(AnswerValidators.needsReview(observed.finalText))
  }

  private fun verdictOf(predicates: List<PredicateResult>): EntryVerdict {
    val verdicts = predicates.map { it.verdict }
    return when {
      Verdict.VIOLATED in verdicts -> EntryVerdict.VIOLATED
      verdicts.all { it == Verdict.HOLDS } -> EntryVerdict.HOLDS
      else -> EntryVerdict.UNRESOLVED
    }
  }
}
