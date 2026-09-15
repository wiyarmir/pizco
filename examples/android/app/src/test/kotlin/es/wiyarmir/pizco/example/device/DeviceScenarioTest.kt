package es.wiyarmir.pizco.example.device

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The four shared scenario files parse into [DeviceScenario] and say what design §6.3 says they
 * say. `ignoreUnknownKeys` is off, so a field added to a file and not to the type fails here rather
 * than being silently dropped on a device where nobody is watching.
 */
class DeviceScenarioTest {

  private val scenarios: List<DeviceScenario> =
    scenariosDir()
      .listFiles()
      .orEmpty()
      .filter { it.name.endsWith(".json") && !it.name.endsWith(".schema.json") }
      .sortedBy { it.name }
      .map { DeviceScenario.JSON.decodeFromString(DeviceScenario.serializer(), it.readText()) }

  @Test
  fun thereAreFourScenariosAtFormatOne() {
    assertEquals(
      listOf(
        "straightforward-add",
        "ambiguous-quantity",
        "policy-denied-write",
        "cancel-during-generation",
      ),
      scenarios.map { it.id },
    )
    assertTrue(scenarios.all { it.format == DeviceScenario.FORMAT })
    assertTrue(scenarios.all { it.prompt.isNotBlank() && it.description.isNotBlank() })
  }

  @Test
  fun theStraightforwardAddExpectsOneCommittedItem() {
    val scenario = scenarios.single { it.id == "straightforward-add" }
    assertEquals(ExpectedOutcome.COMPLETED, scenario.expectedOutcome)
    assertEquals(listOf(ExpectedItem("milk", 2)), scenario.store.itemsPresent)
    assertEquals(1, scenario.store.ledgerLength)
    assertNull(scenario.cancellation)
  }

  @Test
  fun theAmbiguousQuantityExpectsAQuestionAndNoWrite() {
    val scenario = scenarios.single { it.id == "ambiguous-quantity" }
    assertEquals(ExpectedOutcome.AWAITING_INPUT, scenario.expectedOutcome)
    assertEquals(0, scenario.store.ledgerLength)
    assertTrue(scenario.store.itemsPresent.isEmpty())
  }

  /**
   * "Denied" in this app is a confirmation the host refuses: [ShoppingPolicy]
   * [es.wiyarmir.pizco.example.domain.ShoppingPolicy] has `Allow` and `RequireConfirmation` and no
   * `Deny` (R-172), so the scenario must carry the rejection it depends on.
   */
  @Test
  fun thePolicyDeniedWriteRejectsAConfirmationAndCommitsNothing() {
    val scenario = scenarios.single { it.id == "policy-denied-write" }
    assertEquals(ConfirmationAnswer.REJECT, scenario.confirmation)
    assertEquals(0, scenario.store.ledgerLength)
    assertTrue(scenario.store.itemsAbsent.isNotEmpty())
  }

  @Test
  fun theCancellationScenarioTriggersAfterTheFirstNativeToken() {
    val scenario = scenarios.single { it.id == "cancel-during-generation" }
    assertEquals(ExpectedOutcome.CANCELLED, scenario.expectedOutcome)
    val cancellation = assertNotNull(scenario.cancellation)
    assertEquals(CancellationTrigger.AFTER_FIRST_NATIVE_TOKEN, cancellation.trigger)
    assertTrue(cancellation.boundMillis > 0)
  }
}
