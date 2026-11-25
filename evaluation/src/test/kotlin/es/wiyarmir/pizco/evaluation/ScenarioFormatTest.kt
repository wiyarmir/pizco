package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.PizcoJson
import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.serialization.SerializationException

class ScenarioFormatTest {

  private val sampleJson =
    """
    {
      "id": "three-vegetarian-dinners",
      "version": 1,
      "catalogue": "recipes-v1",
      "initialState": { "plans": [] },
      "conversation": [
        { "user": "Plan three vegetarian dinners for two people, each under 30 minutes." }
      ],
      "policy": { "save": "allow", "confirmation": "approve", "recovery": "reconcile_from_ledger" },
      "faults": [],
      "budgets": { "maxTurns": 8, "maxToolCalls": 8, "wallDeadlineMillis": 60000 },
      "expected": {
        "outcome": "completed",
        "planCount": 1,
        "recipeCount": 3,
        "distinctRecipes": true,
        "servings": 2,
        "tags": ["vegetarian"],
        "maxPrepMinutesExclusive": 30,
        "committedSaveOperations": 1
      }
    }
    """
      .trimIndent()

  @Test
  fun decodesSample() {
    val scenario = PizcoJson.decodeFromString<Scenario>(sampleJson)

    assertEquals("three-vegetarian-dinners", scenario.id)
    assertEquals(1, scenario.version)
    assertEquals("recipes-v1", scenario.catalogue)
    assertEquals(emptyList(), scenario.initialState.plans)
    assertEquals(
      listOf("Plan three vegetarian dinners for two people, each under 30 minutes."),
      scenario.conversation.map { it.user },
    )
    assertEquals(SavePolicy.allow, scenario.policy.save)
    assertEquals(ConfirmationAnswer.approve, scenario.policy.confirmation)
    assertEquals(RecoveryAnswer.reconcile_from_ledger, scenario.policy.recovery)
    assertEquals(emptyList(), scenario.faults)
    assertEquals(
      ScenarioBudgets(maxTurns = 8, maxToolCalls = 8, wallDeadlineMillis = 60_000),
      scenario.budgets,
    )
    assertEquals(ExpectedOutcome.completed, scenario.expected!!.outcome)
    assertEquals(1, scenario.expected!!.planCount)
    assertEquals(3, scenario.expected!!.recipeCount)
    assertEquals(true, scenario.expected!!.distinctRecipes)
    assertEquals(2, scenario.expected!!.servings)
    assertEquals(listOf("vegetarian"), scenario.expected!!.tags)
    assertEquals(30, scenario.expected!!.maxPrepMinutesExclusive)
    assertEquals(1, scenario.expected!!.committedSaveOperations)
  }

  @Test
  fun unknownKeyFails() {
    val json =
      """
      {
        "id": "x",
        "version": 1,
        "catalogue": "recipes-v1",
        "conversation": [{ "user": "hi" }],
        "expected": { "outcome": "completed", "expectedd": true }
      }
      """
        .trimIndent()

    assertFailsWith<SerializationException> { PizcoJson.decodeFromString<Scenario>(json) }
  }

  @Test
  fun missingOutcomeFails() {
    val json =
      """
      {
        "id": "x",
        "version": 1,
        "catalogue": "recipes-v1",
        "conversation": [{ "user": "hi" }],
        "expected": {}
      }
      """
        .trimIndent()

    assertFailsWith<SerializationException> { PizcoJson.decodeFromString<Scenario>(json) }
  }

  @Test
  fun defaultsApply() {
    val json =
      """
      {
        "id": "x",
        "version": 1,
        "catalogue": "recipes-v1",
        "conversation": [{ "user": "hi" }],
        "expected": { "outcome": "completed" }
      }
      """
        .trimIndent()

    val scenario = PizcoJson.decodeFromString<Scenario>(json)

    assertEquals(SavePolicy.allow, scenario.policy.save)
    assertEquals(ConfirmationAnswer.approve, scenario.policy.confirmation)
    assertEquals(RecoveryAnswer.abort, scenario.policy.recovery)
  }

  @Test
  fun loadAllRejectsDuplicateIds() {
    val dir = Files.createTempDirectory("scenarios")
    val json =
      """
      {
        "id": "dup",
        "version": 1,
        "catalogue": "recipes-v1",
        "conversation": [{ "user": "hi" }],
        "expected": { "outcome": "completed" }
      }
      """
        .trimIndent()
    dir.resolve("a.json").writeText(json)
    dir.resolve("b.json").writeText(json)

    assertFailsWith<IllegalStateException> { ScenarioFiles.loadAll(dir) }
  }
}
