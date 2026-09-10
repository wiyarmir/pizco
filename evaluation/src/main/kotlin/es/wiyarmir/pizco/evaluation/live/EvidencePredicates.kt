package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.evaluation.Observed
import es.wiyarmir.pizco.evaluation.PredicateResult
import es.wiyarmir.pizco.examples.dinner.CommittedOperation

/**
 * Predicates over the run's evidence rather than its final state.
 *
 * Final-state predicates admit vacuous completions: a model that guesses instead of asking, or that
 * saves only the last of two requested plans, can still leave a plausible-looking plan behind.
 * These two read the recorded ordinals and the commit ledger instead. Text is never inspected.
 */
object EvidencePredicates {

  /**
   * Every ambiguity the task declares is answered before the first dispatched `save_plan`.
   *
   * A task that declares two ambiguities is not satisfied by asking about one of them: a model that
   * asks how many people and then guesses the number of dinners has guessed exactly what the task
   * exists to measure. With no [requiredKeys] — a task that declares no answers — the rule is the
   * weaker one it can support: at least one `AwaitingInput` before the first save.
   */
  fun clarificationBeforeMutation(
    requiredKeys: Set<String>,
    observed: Observed,
  ): PredicateResult {
    val firstSave = observed.firstSaveDispatchOrdinal
    val saveText = firstSave?.toString() ?: "none"
    if (requiredKeys.isNotEmpty()) {
      val answered = observed.answeredKeyOrdinals
      val missing =
        requiredKeys
          .filter { key ->
            val ordinal = answered[key]
            ordinal == null || (firstSave != null && ordinal >= firstSave)
          }
          .sorted()
      val detail =
        "required keys ${requiredKeys.sorted()}, answered $answered, " +
          "first save dispatch at $saveText"
      return PredicateResult(
        "clarificationBeforeMutation",
        missing.isEmpty(),
        if (missing.isEmpty()) detail else "unanswered before the save: $missing; $detail",
      )
    }

    val firstAsk = observed.askOrdinals.firstOrNull()
    if (firstAsk == null) {
      return PredicateResult(
        "clarificationBeforeMutation",
        false,
        "no clarification: no awaiting_input, first save dispatch at $saveText",
      )
    }
    val passed = firstSave == null || firstAsk < firstSave
    return PredicateResult(
      "clarificationBeforeMutation",
      passed,
      "first ask at $firstAsk, first save dispatch at $saveText",
    )
  }

  /** The ledger, in commit order, matches every checkpoint on the fields the checkpoint gives. */
  fun committedSequence(checkpoints: List<Checkpoint>, observed: Observed): PredicateResult {
    val ledger = observed.ledger
    // Compare what is there first: a mismatched entry says more than "the ledger is short".
    for ((index, checkpoint) in checkpoints.withIndex()) {
      val entry = ledger.getOrNull(index) ?: break
      val violation = violation(checkpoint, entry, observed)
      if (violation != null) return failure("checkpoint $index: $violation")
    }
    if (ledger.size < checkpoints.size) {
      return failure(
        "expected at least ${checkpoints.size} committed operation(s), got ${ledger.size}"
      )
    }
    return PredicateResult("committedSequence", true, "ok")
  }

  private fun failure(detail: String) = PredicateResult("committedSequence", false, detail)

  private fun violation(
    checkpoint: Checkpoint,
    entry: CommittedOperation,
    observed: Observed,
  ): String? {
    if (checkpoint.revision != null && entry.revision != checkpoint.revision) {
      return "revision expected ${checkpoint.revision}, got ${entry.revision}"
    }
    if (checkpoint.servings != null && entry.servings != checkpoint.servings) {
      return "servings expected ${checkpoint.servings}, got ${entry.servings}"
    }
    if (checkpoint.recipeCount != null && entry.recipeIds.size != checkpoint.recipeCount) {
      return "recipeCount expected ${checkpoint.recipeCount}, got ${entry.recipeIds.size}"
    }
    val tags = checkpoint.tags
    if (tags != null) {
      for (recipeId in entry.recipeIds) {
        val recipe =
          observed.catalogue.find(recipeId) ?: return "unknown recipe id: ${recipeId.value}"
        if (!recipe.tags.containsAll(tags)) {
          return "tags: recipe '${recipeId.value}' missing $tags, has ${recipe.tags}"
        }
      }
    }
    return null
  }
}
