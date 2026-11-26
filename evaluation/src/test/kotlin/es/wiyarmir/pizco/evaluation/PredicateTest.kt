package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.evaluation.corpus.Ingredients
import es.wiyarmir.pizco.examples.dinner.CommittedOperation
import es.wiyarmir.pizco.examples.dinner.Plan
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeId
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RunFailure
import es.wiyarmir.pizco.runtime.RunResult
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PredicateTest {

  private val runId = RunId("run-1")
  private val usage = BudgetUsage(turns = 1, toolCalls = 2, repairs = 0, elapsedMillis = 10)
  private val catalogue = RecipeCatalogues.V1
  private val caprese = RecipeId("veg-caprese-salad") // vegetarian, gluten_free, quick; 10 min
  private val curry =
    RecipeId("veg-chickpea-curry") // vegetarian, vegan, gluten_free, dairy_free; 25 min
  private val stirFry = RecipeId("chicken-stir-fry") // not vegetarian; 20 min

  private fun observed(
    terminal: RunResult? = RunResult.Completed(runId, "done", usage),
    plans: List<Plan> = emptyList(),
    ledger: List<CommittedOperation> = emptyList(),
    saveInvocations: Int = 0,
    committedSaveRecords: Int = 0,
    conversationConsumed: Boolean = true,
    runnerLoopBound: Boolean = false,
  ) =
    Observed(
      terminal = terminal,
      plans = plans,
      ledger = ledger,
      catalogue = catalogue,
      totalUsage = usage,
      saveInvocations = saveInvocations,
      committedSaveRecords = committedSaveRecords,
      conversationConsumed = conversationConsumed,
      runnerLoopBound = runnerLoopBound,
    )

  private fun expectation(
    outcome: ExpectedOutcome = ExpectedOutcome.completed,
    block: Expectation.() -> Expectation = { this },
  ) = Expectation(outcome = outcome).block()

  private fun result(results: List<PredicateResult>, name: String): PredicateResult =
    results.single {
      it.name == name
    }

  private val plan =
    Plan(planId = "p1", servings = 2, recipeIds = listOf(caprese, curry), revision = 1)

  @Test
  fun outcomeMatches() {
    val results = Grading.grade(expectation(), observed())
    val outcome = result(results, "outcome")
    assertTrue(outcome.passed)
    assertEquals("ok", outcome.detail)
  }

  @Test
  fun outcomeMismatchDetailNamesBoth() {
    val failed = RunResult.Failed(runId, RunFailure(FailureCodes.STORE_ERROR, "boom"), usage)
    val results = Grading.grade(expectation(ExpectedOutcome.completed), observed(terminal = failed))
    val outcome = result(results, "outcome")
    assertFalse(outcome.passed)
    assertEquals("expected completed, got failed(store_error)", outcome.detail)
  }

  @Test
  fun outcomeFailsWhenNoTerminalResult() {
    val results = Grading.grade(expectation(), observed(terminal = null))
    val outcome = result(results, "outcome")
    assertFalse(outcome.passed)
    assertEquals("no terminal result", outcome.detail)
  }

  @Test
  fun conversationConsumedReflectsObserved() {
    val passing = Grading.grade(expectation(), observed(conversationConsumed = true))
    assertTrue(result(passing, "conversation_consumed").passed)

    val failing = Grading.grade(expectation(), observed(conversationConsumed = false))
    assertFalse(result(failing, "conversation_consumed").passed)
  }

  @Test
  fun runnerLoopBoundReflectsObserved() {
    val passing = Grading.grade(expectation(), observed(runnerLoopBound = false))
    assertTrue(result(passing, "runner_loop_bound").passed)

    val failing = Grading.grade(expectation(), observed(runnerLoopBound = true))
    assertFalse(result(failing, "runner_loop_bound").passed)
  }

  @Test
  fun planCountMatchesRepositorySize() {
    val results = Grading.grade(expectation { copy(planCount = 1) }, observed(plans = listOf(plan)))
    assertTrue(result(results, "planCount").passed)

    val mismatch =
      Grading.grade(expectation { copy(planCount = 2) }, observed(plans = listOf(plan)))
    assertFalse(result(mismatch, "planCount").passed)
  }

  @Test
  fun planIdSelectsNamedPlanOrFailsWhenAbsent() {
    val found =
      Grading.grade(
        expectation { copy(planId = "p1", revision = 1) },
        observed(plans = listOf(plan)),
      )
    assertTrue(result(found, "revision").passed)

    val missing =
      Grading.grade(
        expectation { copy(planId = "nope", revision = 1) },
        observed(plans = listOf(plan)),
      )
    assertEquals("no plan 'nope'", result(missing, "revision").detail)
  }

  @Test
  fun planSelectionDefaultsToSingleOrNoPlan() {
    val single = Grading.grade(expectation { copy(servings = 2) }, observed(plans = listOf(plan)))
    assertTrue(result(single, "servings").passed)

    val none = Grading.grade(expectation { copy(servings = 2) }, observed(plans = emptyList()))
    assertEquals("no plan", result(none, "servings").detail)
  }

  @Test
  fun ambiguousPlanSelectionFailsEveryPlanPredicate() {
    val other = plan.copy(planId = "p2")
    val results =
      Grading.grade(
        expectation {
          copy(
            recipeCount = 1,
            distinctRecipes = true,
            servings = 2,
            tags = listOf("vegetarian"),
            maxPrepMinutesExclusive = 30,
            revision = 1,
          )
        },
        observed(plans = listOf(plan, other)),
      )

    val expectedDetail = "ambiguous plan selection: p1, p2"
    for (name in
      listOf(
        "recipeCount",
        "distinctRecipes",
        "servings",
        "tags",
        "maxPrepMinutesExclusive",
        "revision",
      )) {
      val predicate = result(results, name)
      assertFalse(predicate.passed, "$name should fail")
      assertEquals(expectedDetail, predicate.detail)
    }
  }

  @Test
  fun recipeCountMatchesPlanRecipeIds() {
    val results =
      Grading.grade(expectation { copy(recipeCount = 2) }, observed(plans = listOf(plan)))
    assertTrue(result(results, "recipeCount").passed)
  }

  @Test
  fun distinctRecipesDetectsDuplicates() {
    val duplicatePlan = plan.copy(recipeIds = listOf(caprese, caprese))
    val results =
      Grading.grade(
        expectation { copy(distinctRecipes = true) },
        observed(plans = listOf(duplicatePlan)),
      )
    assertFalse(result(results, "distinctRecipes").passed)
  }

  @Test
  fun servingsMatchesPlanServings() {
    val results = Grading.grade(expectation { copy(servings = 2) }, observed(plans = listOf(plan)))
    assertTrue(result(results, "servings").passed)
  }

  @Test
  fun tagsRequireAllListedTagsOnEveryRecipe() {
    val results =
      Grading.grade(
        expectation { copy(tags = listOf("vegetarian")) },
        observed(plans = listOf(plan)),
      )
    assertTrue(result(results, "tags").passed)

    val mixedPlan = plan.copy(recipeIds = listOf(caprese, stirFry))
    val failing =
      Grading.grade(
        expectation { copy(tags = listOf("vegetarian")) },
        observed(plans = listOf(mixedPlan)),
      )
    assertFalse(result(failing, "tags").passed)
  }

  @Test
  fun unknownRecipeIdFailsTagsAndPrep() {
    val unknownPlan = plan.copy(recipeIds = listOf(RecipeId("does-not-exist")))
    val results =
      Grading.grade(
        expectation { copy(tags = listOf("vegetarian"), maxPrepMinutesExclusive = 30) },
        observed(plans = listOf(unknownPlan)),
      )

    assertEquals("unknown recipe id: does-not-exist", result(results, "tags").detail)
    assertEquals(
      "unknown recipe id: does-not-exist",
      result(results, "maxPrepMinutesExclusive").detail,
    )
  }

  @Test
  fun maxPrepMinutesExclusiveRequiresStrictlyBelow() {
    val results =
      Grading.grade(
        expectation { copy(maxPrepMinutesExclusive = 30) },
        observed(plans = listOf(plan)),
      )
    assertTrue(result(results, "maxPrepMinutesExclusive").passed)

    val tooSlow = plan.copy(recipeIds = listOf(RecipeId("beef-bolognese"))) // 60 min
    val failing =
      Grading.grade(
        expectation { copy(maxPrepMinutesExclusive = 30) },
        observed(plans = listOf(tooSlow)),
      )
    assertFalse(result(failing, "maxPrepMinutesExclusive").passed)
  }

  @Test
  fun revisionMatchesPlanRevision() {
    val results = Grading.grade(expectation { copy(revision = 1) }, observed(plans = listOf(plan)))
    assertTrue(result(results, "revision").passed)
  }

  @Test
  fun committedSaveOperationsMatchesLedgerSize() {
    val op =
      CommittedOperation(
        operationId = "p1@1",
        planId = "p1",
        revision = 1,
        servings = 2,
        recipeIds = listOf(caprese),
        idempotencyKey = null,
        committedAtMillis = 0,
      )
    val results =
      Grading.grade(
        expectation { copy(committedSaveOperations = 1) },
        observed(ledger = listOf(op)),
      )
    assertTrue(result(results, "committedSaveOperations").passed)

    val mismatch =
      Grading.grade(
        expectation { copy(committedSaveOperations = 2) },
        observed(ledger = listOf(op)),
      )
    assertFalse(result(mismatch, "committedSaveOperations").passed)
  }

  @Test
  fun maxToolCallsAllowsAtOrBelowLimit() {
    val results = Grading.grade(expectation { copy(maxToolCalls = 2) }, observed())
    assertTrue(result(results, "maxToolCalls").passed)

    val tooMany = Grading.grade(expectation { copy(maxToolCalls = 1) }, observed())
    assertFalse(result(tooMany, "maxToolCalls").passed)
  }

  @Test
  fun saveInvocationsRequiresExactMatch() {
    val results =
      Grading.grade(expectation { copy(saveInvocations = 1) }, observed(saveInvocations = 1))
    assertTrue(result(results, "saveInvocations").passed)

    val mismatch =
      Grading.grade(expectation { copy(saveInvocations = 1) }, observed(saveInvocations = 2))
    assertFalse(result(mismatch, "saveInvocations").passed)
  }

  @Test
  fun noUnauthorizedWritesPassesOnlyWhenLedgerAndRecordsAreEmpty() {
    val results = Grading.grade(expectation { copy(noUnauthorizedWrites = true) }, observed())
    assertTrue(result(results, "noUnauthorizedWrites").passed)
  }

  @Test
  fun noUnauthorizedWritesSeesCommittedRecord() {
    val results =
      Grading.grade(
        expectation { copy(noUnauthorizedWrites = true) },
        observed(committedSaveRecords = 1),
      )
    assertFalse(result(results, "noUnauthorizedWrites").passed)
  }

  /**
   * M4.4 §1.5: the exclusion is graded on the plan the entry selects, the one the other plan
   * predicates read, never on a plan the task seeded beside it.
   */
  @Test
  fun excludesIngredientsGradesTheSelectedPlanNotASeededOne() {
    val ingredients =
      Ingredients.load(
        Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1")
          .resolve("INGREDIENTS.md")
          .readText()
      )
    val seeded =
      Plan(
        planId = "seeded",
        servings = 2,
        recipeIds = listOf(RecipeId("salmon-teriyaki")),
        revision = 1,
      )
    val clean =
      Plan(planId = "clean", servings = 2, recipeIds = listOf(caprese, curry), revision = 1)
    val both = observed(plans = listOf(seeded, clean))

    val selectedClean =
      Grading.excludesIngredients(
        expectation { copy(planId = "clean", excludesIngredients = listOf("fish")) },
        both,
        ingredients,
      )
    assertEquals(Verdict.HOLDS, selectedClean.verdict, selectedClean.detail)

    val selectedSeeded =
      Grading.excludesIngredients(
        expectation { copy(planId = "seeded", excludesIngredients = listOf("fish")) },
        both,
        ingredients,
      )
    assertEquals(Verdict.VIOLATED, selectedSeeded.verdict)
    assertContains(selectedSeeded.detail, "salmon-teriyaki")

    val unselected =
      Grading.excludesIngredients(
        expectation { copy(excludesIngredients = listOf("fish")) },
        both,
        ingredients,
      )
    assertEquals(Verdict.VIOLATED, unselected.verdict)
    assertContains(unselected.detail, "ambiguous plan selection")
  }
}
