package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.ExpectedOutcome
import es.wiyarmir.pizco.evaluation.OutputTokenLimit
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioBudgets
import es.wiyarmir.pizco.examples.dinner.RecipeTags

/**
 * The M4.4 task rules (spec §1.2, §1.6, §6.1), each returning one message per violation, so a test
 * asserting an empty list names every offending task.
 */
object CorpusRules {
  /** The five budgets of spec §1.2, every one stated. */
  val M44_BUDGETS: ScenarioBudgets = ScenarioBudgets(13, 12, 90_000, 1, OutputTokenLimit.Uncapped)

  /** A `completed` entry that requires a saved plan: a plan, a committed save or a sequence. */
  fun requiresSave(entry: Expectation): Boolean =
    entry.outcome == ExpectedOutcome.completed &&
      ((entry.planCount ?: 0) > 0 ||
        (entry.committedSaveOperations ?: 0) > 0 ||
        entry.committedSequence != null)

  /** Tasks whose budgets leave a field not stated or differ from [M44_BUDGETS]. */
  fun budgetViolations(tasks: List<Scenario>): List<String> = buildList {
    for (task in tasks) {
      val budgets = task.budgets
      if (budgets == null) {
        add("task ${task.id}: budgets not stated")
        continue
      }
      if (budgets.maxRepairs == null) add("task ${task.id}: maxRepairs not stated")
      if (budgets.maxOutputTokens == null) add("task ${task.id}: maxOutputTokens not stated")
      if (budgets.maxRepairs != null && budgets.maxOutputTokens != null && budgets != M44_BUDGETS) {
        add("task ${task.id}: budgets $budgets, not $M44_BUDGETS")
      }
    }
  }

  /** `completed` entries that require a save and carry no `revision` (spec §1.6). */
  fun revisionViolations(tasks: List<Scenario>): List<String> = buildList {
    for (task in tasks) {
      for ((index, entry) in task.acceptable.orEmpty().withIndex()) {
        if (requiresSave(entry) && entry.revision == null) {
          add("task ${task.id}: entry $index requires a save and has no revision")
        }
      }
      val expected = task.expected
      if (expected != null && requiresSave(expected) && expected.revision == null) {
        add("task ${task.id}: expected requires a save and has no revision")
      }
    }
  }

  /** Tasks that carry `expected`, or no non-empty `acceptable` (spec §6.1). */
  fun acceptableViolations(tasks: List<Scenario>): List<String> = buildList {
    for (task in tasks) {
      if (task.expected != null) add("task ${task.id}: carries expected")
      if (task.acceptable.isNullOrEmpty()) add("task ${task.id}: no acceptable entry")
    }
  }

  /**
   * Tasks without constraint metadata, or whose metadata names a tag outside [RecipeTags.ALL] or an
   * exclusion [ingredients] does not resolve.
   */
  fun constraintsViolations(tasks: List<Scenario>, ingredients: IngredientMap): List<String> =
    buildList {
      for (task in tasks) {
        val constraints = task.constraints
        if (constraints == null) {
          add("task ${task.id}: no constraints")
          continue
        }
        val tags = constraints.tags.filter { it !in RecipeTags.ALL }
        if (tags.isNotEmpty()) add("task ${task.id}: tags $tags are not canonical")
        val exclusions = constraints.exclusions.filter { ingredients.resolve(it) == null }
        if (exclusions.isNotEmpty()) {
          add("task ${task.id}: exclusions $exclusions are not canonical names or groups")
        }
      }
    }
}
