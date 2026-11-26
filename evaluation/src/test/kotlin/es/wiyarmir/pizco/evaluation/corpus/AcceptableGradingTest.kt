package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.ExpectedOutcome
import es.wiyarmir.pizco.evaluation.Observed
import es.wiyarmir.pizco.evaluation.Verdict
import es.wiyarmir.pizco.evaluation.live.ClarificationDriver
import es.wiyarmir.pizco.examples.dinner.Plan
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeId
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import es.wiyarmir.pizco.runtime.RunResult
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The any-of layer of M4.3 spec §4.3 over three-valued predicates. */
class AcceptableGradingTest {

  private val ingredients: IngredientMap =
    Ingredients.load(
      Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1")
        .resolve("INGREDIENTS.md")
        .readText()
    )
  private val driver = ClarificationDriver(answers = emptyMap(), maxInteractions = 2)
  private val runId = RunId("r1")

  private fun completed(plans: List<Plan>) =
    observed(RunResult.Completed(runId, "Done.", BudgetUsage()), plans)

  private fun awaiting(question: String) =
    observed(RunResult.AwaitingInput(runId, question, BudgetUsage()), emptyList())
      .copy(pendingQuestion = question)

  private fun observed(terminal: RunResult, plans: List<Plan>) =
    Observed(
      terminal = terminal,
      plans = plans,
      ledger = emptyList(),
      catalogue = RecipeCatalogues.V1,
      totalUsage = BudgetUsage(),
      saveInvocations = plans.size,
      committedSaveRecords = plans.size,
      conversationConsumed = true,
      runnerLoopBound = false,
      finalText = (terminal as? RunResult.Completed)?.text,
    )

  private fun plan(vararg recipeIds: String) =
    Plan("week-1", servings = 2, recipeIds = recipeIds.map { RecipeId(it) }, revision = 1)

  private val onePlan = Expectation(ExpectedOutcome.completed, planCount = 1)

  private fun grade(acceptable: List<Expectation>, observed: Observed) =
    AcceptableGrading.grade(acceptable, observed, emptySet(), ingredients, driver)

  @Test
  fun anEntryThatHoldsPasses() {
    val grade = grade(listOf(onePlan), completed(listOf(plan("salmon-teriyaki"))))

    assertEquals(GradeStatus.PASSED, grade.status)
    assertEquals(listOf(EntryVerdict.HOLDS), grade.entries.map { it.verdict })
    assertTrue(grade.entries.single().predicates.all { it.verdict == Verdict.HOLDS })
  }

  @Test
  fun onlyTheSecondEntryHoldsPasses() {
    val asks = Expectation(ExpectedOutcome.awaiting_input, questionAbout = listOf("servings"))
    val grade = grade(listOf(asks, onePlan), completed(listOf(plan("salmon-teriyaki"))))

    assertEquals(GradeStatus.PASSED, grade.status)
    assertEquals(listOf(0, 1), grade.entries.map { it.index })
    assertEquals(
      listOf(EntryVerdict.VIOLATED, EntryVerdict.HOLDS),
      grade.entries.map { it.verdict },
    )
    val outcome = grade.entries[0].predicates.single { it.name == "outcome" }
    assertEquals(Verdict.VIOLATED, outcome.verdict)
  }

  @Test
  fun violatedPlusIndeterminateInOneEntryIsViolatedNotHumanReview() {
    val entry =
      Expectation(ExpectedOutcome.awaiting_input, planCount = 1, questionAbout = listOf("servings"))
    val grade = grade(listOf(entry), awaiting("What time is dinner?"))

    assertEquals(GradeStatus.FAILED, grade.status)
    val only = grade.entries.single()
    assertEquals(EntryVerdict.VIOLATED, only.verdict)
    val verdicts = only.predicates.associate { it.name to it.verdict }
    assertEquals(Verdict.VIOLATED, verdicts["planCount"])
    assertEquals(Verdict.INDETERMINATE, verdicts["questionAbout"])
  }

  @Test
  fun anUnresolvedEntryBesideAViolatedOneIsHumanReview() {
    val asks = Expectation(ExpectedOutcome.awaiting_input, questionAbout = listOf("servings"))
    val grade = grade(listOf(onePlan, asks), awaiting("What time is dinner?"))

    assertEquals(GradeStatus.HUMAN_REVIEW, grade.status)
    assertEquals(
      listOf(EntryVerdict.VIOLATED, EntryVerdict.UNRESOLVED),
      grade.entries.map { it.verdict },
    )
  }

  @Test
  fun allEntriesViolatedIsFailed() {
    val asks = Expectation(ExpectedOutcome.awaiting_input, questionAbout = listOf("servings"))
    val twoPlans = Expectation(ExpectedOutcome.completed, planCount = 2)
    val grade = grade(listOf(asks, twoPlans), completed(listOf(plan("salmon-teriyaki"))))

    assertEquals(GradeStatus.FAILED, grade.status)
    assertEquals(
      listOf(EntryVerdict.VIOLATED, EntryVerdict.VIOLATED),
      grade.entries.map { it.verdict },
    )
  }

  @Test
  fun excludesIngredientsViolatedWhenASavedRecipeContainsSalmon() {
    val noFish = Expectation(ExpectedOutcome.completed, excludesIngredients = listOf("fish"))
    val grade = grade(listOf(noFish), completed(listOf(plan("salmon-teriyaki"))))

    assertEquals(GradeStatus.FAILED, grade.status)
    val exclusion = grade.entries.single().predicates.single { it.name == "excludesIngredients" }
    assertEquals(Verdict.VIOLATED, exclusion.verdict, exclusion.detail)
    assertTrue("salmon" in exclusion.detail, exclusion.detail)
  }

  @Test
  fun excludesIngredientsHoldsForAVeganPlan() {
    val vegan =
      RecipeCatalogues.V1.recipes
        .filter { it.available && RecipeTags.VEGAN in it.tags }
        .take(3)
        .map { it.id.value }
    assertEquals(3, vegan.size)
    val noFish = Expectation(ExpectedOutcome.completed, excludesIngredients = listOf("fish"))
    val grade = grade(listOf(noFish), completed(listOf(plan(*vegan.toTypedArray()))))

    assertEquals(GradeStatus.PASSED, grade.status)
    val exclusion = grade.entries.single().predicates.single { it.name == "excludesIngredients" }
    assertEquals(Verdict.HOLDS, exclusion.verdict, exclusion.detail)
  }
}
