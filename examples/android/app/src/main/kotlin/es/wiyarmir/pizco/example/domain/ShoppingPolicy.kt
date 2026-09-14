package es.wiyarmir.pizco.example.domain

import es.wiyarmir.pizco.policy.ExecutionPolicy
import es.wiyarmir.pizco.policy.PolicyContext
import es.wiyarmir.pizco.policy.PolicyDecision
import es.wiyarmir.pizco.policy.ValidatedAction

/**
 * Requires the user to confirm a large addition, allows everything else, and never widens the tool
 * set: [allowedTools] returns the registry's own set untouched.
 */
class ShoppingPolicy(private val confirmAbove: Int = 10) : ExecutionPolicy {
  override suspend fun allowedTools(context: PolicyContext, registered: Set<String>): Set<String> =
    registered

  override suspend fun decide(action: ValidatedAction, context: PolicyContext): PolicyDecision {
    val input = action.input
    if (action.toolName != "add_item" || input !is AddItemInput) return PolicyDecision.Allow
    return if (input.quantity > confirmAbove) {
      PolicyDecision.RequireConfirmation("Add ${input.quantity} × ${input.name}?")
    } else {
      PolicyDecision.Allow
    }
  }
}
