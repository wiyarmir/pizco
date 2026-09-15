package es.wiyarmir.pizco.example.domain

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.policy.PolicyContext
import es.wiyarmir.pizco.policy.PolicyDecision
import es.wiyarmir.pizco.policy.ValidatedAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject

class ShoppingPolicyTest {
  private val policy = ShoppingPolicy()
  private val context = PolicyContext(SessionId("s"), RunId("r"), turn = 1)

  private fun addItem(quantity: Int) =
    ValidatedAction(
      actionId = ActionId("a"),
      toolName = "add_item",
      toolVersion = 1,
      arguments = buildJsonObject {},
      input = AddItemInput("milk", quantity, "r-1"),
    )

  @Test
  fun aboveTheThresholdRequiresConfirmation() = runTest {
    val decision = policy.decide(addItem(11), context)

    val confirmation = assertIs<PolicyDecision.RequireConfirmation>(decision)
    assertTrue(confirmation.prompt.contains("11"), confirmation.prompt)
    assertTrue(confirmation.prompt.contains("milk"), confirmation.prompt)
  }

  @Test
  fun atTheThresholdIsAllowed() = runTest {
    assertEquals(PolicyDecision.Allow, policy.decide(addItem(10), context))
  }

  @Test
  fun readToolIsAllowed() = runTest {
    val action =
      ValidatedAction(ActionId("a"), "list_items", 1, buildJsonObject {}, input = NoInput)

    assertEquals(PolicyDecision.Allow, policy.decide(action, context))
  }

  @Test
  fun allowedToolsNeverWidensTheRegisteredSet() = runTest {
    val registered = setOf("add_item", "list_items")

    assertEquals(registered, policy.allowedTools(context, registered))
    assertEquals(emptySet(), policy.allowedTools(context, emptySet()))
  }
}
