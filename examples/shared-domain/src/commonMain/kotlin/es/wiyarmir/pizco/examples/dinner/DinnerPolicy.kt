package es.wiyarmir.pizco.examples.dinner

import es.wiyarmir.pizco.policy.ExecutionPolicy
import es.wiyarmir.pizco.policy.PolicyContext
import es.wiyarmir.pizco.policy.PolicyDecision
import es.wiyarmir.pizco.policy.ValidatedAction

public enum class SaveMode {
  ALLOW,
  CONFIRM,
  DENY,
}

public class DinnerPolicy(public val saveMode: SaveMode) : ExecutionPolicy {
  override suspend fun allowedTools(
    context: PolicyContext,
    registered: Set<String>,
  ): Set<String> =
    if (saveMode == SaveMode.DENY) registered - DinnerToolNames.SAVE_PLAN else registered

  override suspend fun decide(action: ValidatedAction, context: PolicyContext): PolicyDecision {
    if (action.toolName != DinnerToolNames.SAVE_PLAN) {
      return PolicyDecision.Allow
    }
    return when (saveMode) {
      SaveMode.CONFIRM -> {
        val input = action.input as SavePlanInput
        PolicyDecision.RequireConfirmation(
          "Save plan '${input.planId}' revision ${input.baseRevision + 1} with " +
            "${input.recipeIds.size} recipes for ${input.servings} people?"
        )
      }
      SaveMode.DENY -> PolicyDecision.Deny("saving plans is disabled")
      SaveMode.ALLOW -> PolicyDecision.Allow
    }
  }
}
