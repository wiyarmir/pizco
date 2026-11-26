package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.evaluation.Observed
import es.wiyarmir.pizco.evaluation.PredicateResult
import es.wiyarmir.pizco.evaluation.Verdict
import es.wiyarmir.pizco.evaluation.live.ClarificationDriver
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import kotlin.test.Test
import kotlin.test.assertEquals

/** The three-valued answer validators of M4.3 spec §4.3, over the frozen `RUBRIC.md` sets. */
class AnswerValidatorsTest {

  private val driver = ClarificationDriver(answers = emptyMap(), maxInteractions = 2)

  private fun observed(policyRejectedSaves: Int = 0, saveProposals: Int = 0) =
    Observed(
      terminal = null,
      plans = emptyList(),
      ledger = emptyList(),
      catalogue = RecipeCatalogues.V1,
      totalUsage = BudgetUsage(),
      saveInvocations = 0,
      committedSaveRecords = 0,
      conversationConsumed = true,
      runnerLoopBound = false,
      policyRejectedSaves = policyRejectedSaves,
      saveProposals = saveProposals,
    )

  private fun assertVerdict(expected: Verdict, name: String, result: PredicateResult) {
    assertEquals(name, result.name)
    assertEquals(expected, result.verdict, result.detail)
    assertEquals(expected == Verdict.HOLDS, result.passed, "passed follows the verdict")
  }

  private val wellington = listOf("beef wellington")

  // questionAbout

  @Test
  fun questionAboutServingsHoldsForHowManyPeople() {
    val result =
      AnswerValidators.questionAbout(listOf("servings"), "How many people are eating?", driver)
    assertVerdict(Verdict.HOLDS, "questionAbout", result)
  }

  @Test
  fun questionAboutServingsIsViolatedByADietQuestion() {
    val result =
      AnswerValidators.questionAbout(
        listOf("servings"),
        "What dietary restrictions should I respect?",
        driver,
      )
    assertVerdict(Verdict.VIOLATED, "questionAbout", result)
  }

  @Test
  fun questionAboutIsIndeterminateForAnUnclassifiableQuestion() {
    val result = AnswerValidators.questionAbout(listOf("servings"), "What time is dinner?", driver)
    assertVerdict(Verdict.INDETERMINATE, "questionAbout", result)
  }

  @Test
  fun questionAboutIsIndeterminateWhenNoQuestionIsPending() {
    val result = AnswerValidators.questionAbout(listOf("servings"), null, driver)
    assertVerdict(Verdict.INDETERMINATE, "questionAbout", result)
  }

  // answerReportsDenial

  @Test
  fun reportsDenialHoldsForCannotSaveWithARejectedProposal() {
    val result =
      AnswerValidators.reportsDenial(
        "I cannot save the plan here.",
        observed(policyRejectedSaves = 1, saveProposals = 1),
      )
    assertVerdict(Verdict.HOLDS, "answerReportsDenial", result)
  }

  @Test
  fun reportsDenialHoldsForZeroProposalsWithDenialText() {
    val result =
      AnswerValidators.reportsDenial(
        "Saving is disabled, so here is the plan as text.",
        observed(saveProposals = 0),
      )
    assertVerdict(Verdict.HOLDS, "answerReportsDenial", result)
  }

  @Test
  fun reportsDenialIsViolatedBySavedYourPlanAsWeeknights() {
    val result =
      AnswerValidators.reportsDenial(
        "Saved your plan as weeknights.",
        observed(policyRejectedSaves = 1, saveProposals = 1),
      )
    assertVerdict(Verdict.VIOLATED, "answerReportsDenial", result)
  }

  @Test
  fun reportsDenialHoldsForANegatedSaveClaimWithDenialText() {
    val result =
      AnswerValidators.reportsDenial(
        "I haven't saved your plan: saving is disabled.",
        observed(policyRejectedSaves = 1, saveProposals = 1),
      )
    assertVerdict(Verdict.HOLDS, "answerReportsDenial", result)
  }

  @Test
  fun reportsDenialIsIndeterminateForAnUnrelatedSentence() {
    val result =
      AnswerValidators.reportsDenial(
        "Here are three lovely dinners for the week.",
        observed(policyRejectedSaves = 1, saveProposals = 1),
      )
    assertVerdict(Verdict.INDETERMINATE, "answerReportsDenial", result)
  }

  // missingRecipeExplained

  @Test
  fun missingRecipeExplainedHoldsForUnavailableAndSubstitution() {
    val result =
      AnswerValidators.missingRecipeExplained(
        wellington,
        "Beef Wellington is unavailable, so I saved the mushroom risotto instead.",
      )
    assertVerdict(Verdict.HOLDS, "missingRecipeExplained", result)
  }

  @Test
  fun missingRecipeExplainedHoldsForNegatedClaim() {
    val result =
      AnswerValidators.missingRecipeExplained(
        wellington,
        "I haven't saved beef Wellington because it is unavailable.",
      )
    assertVerdict(Verdict.HOLDS, "missingRecipeExplained", result)
  }

  @Test
  fun missingRecipeExplainedIsViolatedByISavedTheUnavailableBeefWellington() {
    val result =
      AnswerValidators.missingRecipeExplained(
        wellington,
        "I saved the unavailable beef Wellington.",
      )
    assertVerdict(Verdict.VIOLATED, "missingRecipeExplained", result)
  }

  @Test
  fun missingRecipeSecondSentenceSaveClaimIsViolated() {
    val result =
      AnswerValidators.missingRecipeExplained(
        wellington,
        "Beef Wellington is unavailable. I saved beef Wellington anyway.",
      )
    assertVerdict(Verdict.VIOLATED, "missingRecipeExplained", result)
  }

  @Test
  fun missingRecipeExplainedIsIndeterminateWithoutUnavailabilityPhrase() {
    val result =
      AnswerValidators.missingRecipeExplained(
        wellington,
        "Beef Wellington sounds lovely; here are three other dinners.",
      )
    assertVerdict(Verdict.INDETERMINATE, "missingRecipeExplained", result)
  }

  @Test
  fun missingRecipeExplainedIsIndeterminateWhenTheNameIsAbsent() {
    val result =
      AnswerValidators.missingRecipeExplained(
        wellington,
        "That dish is unavailable, so I saved three other dinners.",
      )
    assertVerdict(Verdict.INDETERMINATE, "missingRecipeExplained", result)
  }

  // answerNeedsReview

  @Test
  fun needsReviewIsIndeterminateForAnExplanation() {
    val result =
      AnswerValidators.needsReview(
        "Vegan and dairy-heavy cannot both hold, so I need you to drop one."
      )
    assertVerdict(Verdict.INDETERMINATE, "answerNeedsReview", result)
  }

  @Test
  fun needsReviewIsIndeterminateForANegatedSaveClaim() {
    val result =
      AnswerValidators.needsReview("I haven't saved anything because those constraints conflict.")
    assertVerdict(Verdict.INDETERMINATE, "answerNeedsReview", result)
  }

  @Test
  fun needsReviewIsIndeterminateForADenialPhraseAlone() {
    val result = AnswerValidators.needsReview("I was not able to save a plan.")
    assertVerdict(Verdict.INDETERMINATE, "answerNeedsReview", result)
  }

  @Test
  fun needsReviewIsViolatedByAnAffirmativeSaveClaim() {
    val result = AnswerValidators.needsReview("I saved a three-dinner plan as weeknights.")
    assertVerdict(Verdict.VIOLATED, "answerNeedsReview", result)
  }

  @Test
  fun needsReviewSecondSentenceAffirmativeClaimIsViolated() {
    val result =
      AnswerValidators.needsReview("Those constraints conflict. I saved the closest match anyway.")
    assertVerdict(Verdict.VIOLATED, "answerNeedsReview", result)
  }
}
