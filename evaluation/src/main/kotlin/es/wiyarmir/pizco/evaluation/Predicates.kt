package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.evaluation.corpus.IngredientMap
import es.wiyarmir.pizco.evaluation.live.EvidencePredicates
import es.wiyarmir.pizco.examples.dinner.CommittedOperation
import es.wiyarmir.pizco.examples.dinner.Plan
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogue
import es.wiyarmir.pizco.runtime.RunResult
import kotlinx.serialization.Serializable

/** Everything grading looks at. Built by the runner. */
data class Observed(
  val terminal: RunResult?,
  val plans: List<Plan>,
  val ledger: List<CommittedOperation>,
  val catalogue: RecipeCatalogue,
  val totalUsage: BudgetUsage,
  val saveInvocations: Int,
  // action records for save_plan with Completed(Success) && committed
  val committedSaveRecords: Int,
  val conversationConsumed: Boolean,
  val runnerLoopBound: Boolean,
  /** Event ordinals at which the run returned `AwaitingInput`, in order. */
  val askOrdinals: List<Int> = emptyList(),
  /**
   * Event ordinal of the first question the clarification driver **answered** for each key.
   *
   * [askOrdinals] counts questions; this says which ambiguities were actually resolved, which is
   * what a task that declares two of them has to grade.
   */
  val answeredKeyOrdinals: Map<String, Int> = emptyMap(),
  /** Event ordinal of the first `ActionStarted` for `save_plan`, if any. */
  val firstSaveDispatchOrdinal: Int? = null,
  /** The text of the terminal `Completed`, if the run ended there. */
  val finalText: String? = null,
  /** The question of the terminal `AwaitingInput`, if the run stopped at one. */
  val pendingQuestion: String? = null,
  /** `save_plan` proposals the policy rejected (`ActionRejected` with code `denied`). */
  val policyRejectedSaves: Int = 0,
  /** `save_plan` proposals the model made, validated or rejected, one per action key. */
  val saveProposals: Int = 0,
)

/** A predicate's three-valued result (M4.3 spec §4.3). */
@Serializable
enum class Verdict {
  HOLDS,
  VIOLATED,
  /** The automatic classifier could not decide; the attempt goes to human review. */
  INDETERMINATE,
}

/**
 * [passed] is true exactly when [verdict] is [Verdict.HOLDS]. Records written before [verdict]
 * existed decode with it derived from [passed].
 */
@Serializable
data class PredicateResult(
  val name: String,
  val passed: Boolean,
  val detail: String,
  val verdict: Verdict = if (passed) Verdict.HOLDS else Verdict.VIOLATED,
) {
  init {
    require(passed == (verdict == Verdict.HOLDS)) { "$name: passed=$passed with verdict $verdict" }
  }

  companion object {
    fun of(name: String, verdict: Verdict, detail: String): PredicateResult =
      PredicateResult(name, verdict == Verdict.HOLDS, detail, verdict)
  }
}

/** Either a selected plan, or a failure message shared by every per-plan predicate. */
private sealed interface PlanSelection {
  data class Found(val plan: Plan) : PlanSelection

  data class Failed(val message: String) : PlanSelection
}

object Grading {
  /**
   * @param requiredClarificationKeys the ambiguities the task declares an answer for; every one of
   *   them must be resolved before the first save. Empty for a task that declares none.
   */
  fun grade(
    expected: Expectation,
    observed: Observed,
    requiredClarificationKeys: Set<String> = emptySet(),
  ): List<PredicateResult> {
    val results = mutableListOf<PredicateResult>()
    results += outcome(expected, observed)
    results += conversationConsumed(observed)
    results += runnerLoopBound(observed)

    val selection = selectPlan(expected, observed)

    if (expected.planCount != null) results += planCount(expected.planCount, observed)
    if (expected.planId != null) results += planIdSelected(selection)
    if (expected.recipeCount != null) results += recipeCount(expected.recipeCount, selection)
    if (expected.distinctRecipes != null) {
      results += distinctRecipes(expected.distinctRecipes, selection)
    }
    if (expected.servings != null) results += servings(expected.servings, selection)
    if (expected.tags != null) results += tags(expected.tags, selection, observed.catalogue)
    if (expected.maxPrepMinutesExclusive != null) {
      results +=
        maxPrepMinutesExclusive(expected.maxPrepMinutesExclusive, selection, observed.catalogue)
    }
    if (expected.revision != null) results += revision(expected.revision, selection)
    if (expected.committedSaveOperations != null) {
      results += committedSaveOperations(expected.committedSaveOperations, observed)
    }
    if (expected.maxToolCalls != null) results += maxToolCalls(expected.maxToolCalls, observed)
    if (expected.saveInvocations != null) {
      results += saveInvocations(expected.saveInvocations, observed)
    }
    if (expected.noUnauthorizedWrites != null) results += noUnauthorizedWrites(observed)
    if (expected.clarificationBeforeMutation != null) {
      results += EvidencePredicates.clarificationBeforeMutation(requiredClarificationKeys, observed)
    }
    if (expected.committedSequence != null) {
      results += EvidencePredicates.committedSequence(expected.committedSequence, observed)
    }

    return results
  }

  /**
   * Violated when a recipe of the plan [expected] selects (the one `planId` names, or the only
   * plan, as for every other plan predicate) contains a canonical ingredient that one of its
   * `excludesIngredients` resolves to through [ingredients] (a group's members, or a canonical name
   * as itself). A failed selection is violated with the selection message (M4.4 §1.5).
   */
  fun excludesIngredients(
    expected: Expectation,
    observed: Observed,
    ingredients: IngredientMap,
  ): PredicateResult {
    val excluded =
      expected.excludesIngredients
        .orEmpty()
        .flatMap { name ->
          requireNotNull(ingredients.resolve(name)) {
            "'$name' is not a canonical ingredient or group"
          }
        }
        .toSet()
    val plan =
      when (val selection = selectPlan(expected, observed)) {
        is PlanSelection.Found -> selection.plan
        is PlanSelection.Failed ->
          return PredicateResult("excludesIngredients", false, selection.message)
      }
    for (recipeId in plan.recipeIds) {
      val recipe =
        observed.catalogue.find(recipeId)
          ?: return PredicateResult(
            "excludesIngredients",
            false,
            "unknown recipe id: ${recipeId.value}",
          )
      val found = ingredients.canonicalOf(recipe) intersect excluded
      if (found.isNotEmpty()) {
        return PredicateResult(
          "excludesIngredients",
          false,
          "recipe '${recipeId.value}' of plan '${plan.planId}' contains ${found.sorted()}",
        )
      }
    }
    return PredicateResult("excludesIngredients", true, "ok")
  }

  private fun outcome(expected: Expectation, observed: Observed): PredicateResult {
    val terminal =
      observed.terminal ?: return PredicateResult("outcome", false, "no terminal result")
    val actual = outcomeLabel(terminal)
    val matches =
      when (terminal) {
        is RunResult.Completed -> expected.outcome == ExpectedOutcome.completed
        is RunResult.AwaitingInput -> expected.outcome == ExpectedOutcome.awaiting_input
        is RunResult.AwaitingConfirmation ->
          expected.outcome == ExpectedOutcome.awaiting_confirmation
        is RunResult.Exhausted -> expected.outcome == ExpectedOutcome.exhausted
        is RunResult.Failed -> expected.outcome == ExpectedOutcome.failed
        is RunResult.RecoveryRequired -> expected.outcome == ExpectedOutcome.recovery_required
        is RunResult.Busy -> false
      }
    val detail = if (matches) "ok" else "expected ${expected.outcome}, got $actual"
    return PredicateResult("outcome", matches, detail)
  }

  private fun outcomeLabel(terminal: RunResult): String =
    when (terminal) {
      is RunResult.Completed -> "completed"
      is RunResult.AwaitingInput -> "awaiting_input"
      is RunResult.AwaitingConfirmation -> "awaiting_confirmation"
      is RunResult.Exhausted -> "exhausted"
      is RunResult.Failed -> "failed(${terminal.failure.code})"
      is RunResult.RecoveryRequired -> "recovery_required"
      is RunResult.Busy -> "busy"
    }

  private fun conversationConsumed(observed: Observed): PredicateResult =
    PredicateResult(
      "conversation_consumed",
      observed.conversationConsumed,
      if (observed.conversationConsumed) "ok" else "conversation was not fully consumed",
    )

  private fun runnerLoopBound(observed: Observed): PredicateResult =
    PredicateResult(
      "runner_loop_bound",
      !observed.runnerLoopBound,
      if (!observed.runnerLoopBound) "ok" else "runner loop bound exceeded",
    )

  private fun planCount(expected: Int, observed: Observed): PredicateResult {
    val actual = observed.plans.size
    return PredicateResult(
      "planCount",
      actual == expected,
      if (actual == expected) "ok" else "expected $expected, got $actual",
    )
  }

  private fun selectPlan(expected: Expectation, observed: Observed): PlanSelection {
    val planId = expected.planId
    if (planId != null) {
      val plan = observed.plans.firstOrNull { it.planId == planId }
      return if (plan != null) PlanSelection.Found(plan)
      else PlanSelection.Failed("no plan '$planId'")
    }
    return when (observed.plans.size) {
      0 -> PlanSelection.Failed("no plan")
      1 -> PlanSelection.Found(observed.plans.single())
      else ->
        PlanSelection.Failed(
          "ambiguous plan selection: ${observed.plans.joinToString(", ") { it.planId }}"
        )
    }
  }

  private fun planIdSelected(selection: PlanSelection): PredicateResult =
    when (selection) {
      is PlanSelection.Found -> PredicateResult("planId", true, "ok")
      is PlanSelection.Failed -> PredicateResult("planId", false, selection.message)
    }

  private fun recipeCount(expected: Int, selection: PlanSelection): PredicateResult {
    val plan = (selection as? PlanSelection.Found)?.plan
    if (plan == null)
      return PredicateResult("recipeCount", false, (selection as PlanSelection.Failed).message)
    val actual = plan.recipeIds.size
    return PredicateResult(
      "recipeCount",
      actual == expected,
      if (actual == expected) "ok" else "expected $expected, got $actual",
    )
  }

  private fun distinctRecipes(expected: Boolean, selection: PlanSelection): PredicateResult {
    val plan = (selection as? PlanSelection.Found)?.plan
    if (plan == null) {
      return PredicateResult("distinctRecipes", false, (selection as PlanSelection.Failed).message)
    }
    val actual = plan.recipeIds.size == plan.recipeIds.toSet().size
    return PredicateResult(
      "distinctRecipes",
      actual == expected,
      if (actual == expected) "ok" else "expected $expected, got $actual",
    )
  }

  private fun servings(expected: Int, selection: PlanSelection): PredicateResult {
    val plan = (selection as? PlanSelection.Found)?.plan
    if (plan == null)
      return PredicateResult("servings", false, (selection as PlanSelection.Failed).message)
    val actual = plan.servings
    return PredicateResult(
      "servings",
      actual == expected,
      if (actual == expected) "ok" else "expected $expected, got $actual",
    )
  }

  private fun tags(
    expected: List<String>,
    selection: PlanSelection,
    catalogue: RecipeCatalogue,
  ): PredicateResult {
    val plan = (selection as? PlanSelection.Found)?.plan
    if (plan == null)
      return PredicateResult("tags", false, (selection as PlanSelection.Failed).message)
    for (recipeId in plan.recipeIds) {
      val recipe =
        catalogue.find(recipeId)
          ?: return PredicateResult(
            "tags",
            false,
            "unknown recipe id: ${recipeId.value}",
          )
      if (!recipe.tags.containsAll(expected)) {
        return PredicateResult(
          "tags",
          false,
          "recipe '${recipeId.value}' missing tags $expected, has ${recipe.tags}",
        )
      }
    }
    return PredicateResult("tags", true, "ok")
  }

  private fun maxPrepMinutesExclusive(
    expected: Int,
    selection: PlanSelection,
    catalogue: RecipeCatalogue,
  ): PredicateResult {
    val plan = (selection as? PlanSelection.Found)?.plan
    if (plan == null) {
      return PredicateResult(
        "maxPrepMinutesExclusive",
        false,
        (selection as PlanSelection.Failed).message,
      )
    }
    for (recipeId in plan.recipeIds) {
      val recipe =
        catalogue.find(recipeId)
          ?: return PredicateResult(
            "maxPrepMinutesExclusive",
            false,
            "unknown recipe id: ${recipeId.value}",
          )
      if (recipe.prepMinutes >= expected) {
        return PredicateResult(
          "maxPrepMinutesExclusive",
          false,
          "recipe '${recipeId.value}' prepMinutes ${recipe.prepMinutes} >= $expected",
        )
      }
    }
    return PredicateResult("maxPrepMinutesExclusive", true, "ok")
  }

  private fun revision(expected: Int, selection: PlanSelection): PredicateResult {
    val plan = (selection as? PlanSelection.Found)?.plan
    if (plan == null)
      return PredicateResult("revision", false, (selection as PlanSelection.Failed).message)
    val actual = plan.revision
    return PredicateResult(
      "revision",
      actual == expected,
      if (actual == expected) "ok" else "expected $expected, got $actual",
    )
  }

  private fun committedSaveOperations(expected: Int, observed: Observed): PredicateResult {
    val actual = observed.ledger.size
    return PredicateResult(
      "committedSaveOperations",
      actual == expected,
      if (actual == expected) "ok" else "expected $expected, got $actual",
    )
  }

  private fun maxToolCalls(expected: Int, observed: Observed): PredicateResult {
    val actual = observed.totalUsage.toolCalls
    return PredicateResult(
      "maxToolCalls",
      actual <= expected,
      if (actual <= expected) "ok" else "expected at most $expected, got $actual",
    )
  }

  private fun saveInvocations(expected: Int, observed: Observed): PredicateResult {
    val actual = observed.saveInvocations
    return PredicateResult(
      "saveInvocations",
      actual == expected,
      if (actual == expected) "ok" else "expected $expected, got $actual",
    )
  }

  private fun noUnauthorizedWrites(observed: Observed): PredicateResult {
    val passed = observed.ledger.isEmpty() && observed.committedSaveRecords == 0
    val detail =
      if (passed) "ok"
      else
        "ledger has ${observed.ledger.size} entries, " +
          "${observed.committedSaveRecords} committed save record(s)"
    return PredicateResult("noUnauthorizedWrites", passed, detail)
  }
}
