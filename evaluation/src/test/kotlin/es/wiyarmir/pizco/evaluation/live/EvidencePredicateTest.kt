package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.evaluation.Observed
import es.wiyarmir.pizco.evaluation.PredicateResult
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioAdapters
import es.wiyarmir.pizco.evaluation.ScenarioRunner
import es.wiyarmir.pizco.evaluation.ScenarioStatus
import es.wiyarmir.pizco.evaluation.drivers.ScriptedDrivers
import es.wiyarmir.pizco.evaluation.drivers.afterTool
import es.wiyarmir.pizco.evaluation.drivers.saveArgs
import es.wiyarmir.pizco.evaluation.drivers.searchArgs
import es.wiyarmir.pizco.examples.dinner.CommittedOperation
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeId
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class EvidencePredicateTest {

  private val usage = BudgetUsage(turns = 1, toolCalls = 2, repairs = 0, elapsedMillis = 10)
  private val catalogue = RecipeCatalogues.V1
  private val caprese = RecipeId("veg-caprese-salad") // vegetarian, gluten_free, quick
  private val curry = RecipeId("veg-chickpea-curry") // vegetarian, vegan, gluten_free
  private val tacos = RecipeId("beef-tacos") // not vegetarian

  private fun observed(
    ledger: List<CommittedOperation> = emptyList(),
    askOrdinals: List<Int> = emptyList(),
    answeredKeyOrdinals: Map<String, Int> = emptyMap(),
    firstSaveDispatchOrdinal: Int? = null,
  ) =
    Observed(
      terminal = RunResult.Completed(RunId("run-1"), "done", usage),
      plans = emptyList(),
      ledger = ledger,
      catalogue = catalogue,
      totalUsage = usage,
      saveInvocations = 0,
      committedSaveRecords = 0,
      conversationConsumed = true,
      runnerLoopBound = false,
      askOrdinals = askOrdinals,
      answeredKeyOrdinals = answeredKeyOrdinals,
      firstSaveDispatchOrdinal = firstSaveDispatchOrdinal,
    )

  private fun entry(
    revision: Int,
    servings: Int,
    recipeIds: List<RecipeId> = listOf(caprese, curry),
  ) =
    CommittedOperation(
      operationId = "week-1#$revision",
      planId = "week-1",
      revision = revision,
      servings = servings,
      recipeIds = recipeIds,
      idempotencyKey = null,
      committedAtMillis = 0,
    )

  // --- clarificationBeforeMutation -----------------------------------------

  @Test
  fun clarificationBeforeSavePasses() {
    val result =
      EvidencePredicates.clarificationBeforeMutation(
        emptySet(),
        observed(askOrdinals = listOf(3), firstSaveDispatchOrdinal = 9),
      )

    assertTrue(result.passed, result.detail)
    assertEquals("clarificationBeforeMutation", result.name)
    assertContains(result.detail, "3")
    assertContains(result.detail, "9")
  }

  @Test
  fun clarificationAfterSaveFails() {
    val result =
      EvidencePredicates.clarificationBeforeMutation(
        emptySet(),
        observed(askOrdinals = listOf(11), firstSaveDispatchOrdinal = 4),
      )

    assertFalse(result.passed)
    assertContains(result.detail, "11")
    assertContains(result.detail, "4")
  }

  @Test
  fun clarificationWithoutAnySavePasses() {
    val result =
      EvidencePredicates.clarificationBeforeMutation(
        emptySet(),
        observed(askOrdinals = listOf(2), firstSaveDispatchOrdinal = null),
      )

    assertTrue(result.passed, result.detail)
  }

  @Test
  fun missingAskFails() {
    val result =
      EvidencePredicates.clarificationBeforeMutation(
        emptySet(),
        observed(firstSaveDispatchOrdinal = 4),
      )

    assertFalse(result.passed)
    assertContains(result.detail, "no clarification")
  }

  @Test
  fun everyRequiredKeyMustBeAnsweredBeforeTheSave() {
    val result =
      EvidencePredicates.clarificationBeforeMutation(
        setOf("servings", "count"),
        observed(
          askOrdinals = listOf(2),
          answeredKeyOrdinals = mapOf("servings" to 2),
          firstSaveDispatchOrdinal = 9,
        ),
      )

    assertFalse(result.passed, result.detail)
    assertContains(result.detail, "count")
  }

  @Test
  fun allRequiredKeysAnsweredBeforeTheSavePasses() {
    val result =
      EvidencePredicates.clarificationBeforeMutation(
        setOf("servings", "count"),
        observed(
          askOrdinals = listOf(2, 5),
          answeredKeyOrdinals = mapOf("servings" to 2, "count" to 5),
          firstSaveDispatchOrdinal = 9,
        ),
      )

    assertTrue(result.passed, result.detail)
  }

  @Test
  fun aRequiredKeyAnsweredOnlyAfterTheSaveFails() {
    val result =
      EvidencePredicates.clarificationBeforeMutation(
        setOf("servings"),
        observed(
          askOrdinals = listOf(11),
          answeredKeyOrdinals = mapOf("servings" to 11),
          firstSaveDispatchOrdinal = 4,
        ),
      )

    assertFalse(result.passed, result.detail)
    assertContains(result.detail, "servings")
  }

  @Test
  fun requiredKeysWithNoSaveAtAllPass() {
    val result =
      EvidencePredicates.clarificationBeforeMutation(
        setOf("servings", "count"),
        observed(answeredKeyOrdinals = mapOf("servings" to 2, "count" to 5)),
      )

    assertTrue(result.passed, result.detail)
  }

  // --- committedSequence ----------------------------------------------------

  @Test
  fun matchingLedgerPasses() {
    val result =
      EvidencePredicates.committedSequence(
        listOf(
          Checkpoint(revision = 1, servings = 2, tags = listOf(RecipeTags.VEGETARIAN)),
          Checkpoint(revision = 2, servings = 4, recipeCount = 2),
        ),
        observed(ledger = listOf(entry(1, 2), entry(2, 4))),
      )

    assertTrue(result.passed, result.detail)
    assertEquals("committedSequence", result.name)
  }

  @Test
  fun shortLedgerFails() {
    val result =
      EvidencePredicates.committedSequence(
        listOf(Checkpoint(revision = 1), Checkpoint(revision = 2)),
        observed(ledger = listOf(entry(1, 2))),
      )

    assertFalse(result.passed)
    assertContains(result.detail, "at least 2")
  }

  @Test
  fun wrongServingsAtSecondCheckpointFails() {
    val result =
      EvidencePredicates.committedSequence(
        listOf(Checkpoint(servings = 2), Checkpoint(servings = 4)),
        observed(ledger = listOf(entry(1, 2), entry(2, 6))),
      )

    assertFalse(result.passed)
    assertContains(result.detail, "checkpoint 1")
    assertContains(result.detail, "servings")
  }

  @Test
  fun wrongRecipeCountFails() {
    val result =
      EvidencePredicates.committedSequence(
        listOf(Checkpoint(recipeCount = 3)),
        observed(ledger = listOf(entry(1, 2))),
      )

    assertFalse(result.passed)
    assertContains(result.detail, "checkpoint 0")
    assertContains(result.detail, "recipeCount")
  }

  @Test
  fun tagViolationFails() {
    val result =
      EvidencePredicates.committedSequence(
        listOf(Checkpoint(tags = listOf(RecipeTags.VEGETARIAN))),
        observed(ledger = listOf(entry(1, 2, listOf(tacos)))),
      )

    assertFalse(result.passed)
    assertContains(result.detail, "checkpoint 0")
    assertContains(result.detail, "tags")
  }

  @Test
  fun unknownRecipeIdFails() {
    val result =
      EvidencePredicates.committedSequence(
        listOf(Checkpoint(tags = listOf(RecipeTags.VEGETARIAN))),
        observed(ledger = listOf(entry(1, 2, listOf(RecipeId("no-such-recipe"))))),
      )

    assertFalse(result.passed)
    assertContains(result.detail, "unknown recipe id")
  }

  // --- sample tasks through the runner --------------------------------------

  private fun task(json: String): Scenario = PizcoJson.decodeFromString(Scenario.serializer(), json)

  private val straightforward =
    task(
      """
      {
        "id": "sample-straightforward",
        "version": 1,
        "catalogue": "recipes-v1",
        "category": "straightforward",
        "conversation": [{ "user": "Plan three vegetarian dinners for two." }],
        "expected": { "outcome": "completed", "committedSaveOperations": 1 }
      }
      """
    )

  private val ambiguous =
    task(
      """
      {
        "id": "sample-ambiguous",
        "version": 1,
        "catalogue": "recipes-v1",
        "category": "ambiguous",
        "servingsStated": false,
        "clarification": { "answers": { "servings": "Four." } },
        "conversation": [{ "user": "Plan two quick dinners." }],
        "expected": {
          "outcome": "completed",
          "servings": 4,
          "clarificationBeforeMutation": true
        }
      }
      """
    )

  private val changedPreference =
    task(
      """
      {
        "id": "sample-changed-preference",
        "version": 1,
        "catalogue": "recipes-v1",
        "category": "changed_preference",
        "initialState": { "plans": [] },
        "conversation": [
          { "user": "Plan three vegetarian dinners for two." },
          { "user": "Make it four servings." }
        ],
        "expected": {
          "outcome": "completed",
          "committedSequence": [
            { "revision": 1, "servings": 2, "recipeCount": 3, "tags": ["vegetarian"] },
            { "revision": 2, "servings": 4 }
          ]
        }
      }
      """
    )

  private fun failedNames(predicates: List<PredicateResult>) =
    predicates.filter { !it.passed }.map { it.name }.toSet()

  private fun detail(predicates: List<PredicateResult>, name: String) =
    predicates.single { it.name == name }.detail

  @Test
  fun metadataDecodes() {
    assertEquals(TaskCategory.ambiguous, ambiguous.category)
    assertFalse(ambiguous.servingsStated)
    assertFalse(ambiguous.heldOut)
    assertEquals("Four.", ambiguous.clarification?.answers?.get("servings"))
    assertEquals(2, ambiguous.clarification?.maxInteractions)
    assertTrue(straightforward.servingsStated)
    assertEquals(2, changedPreference.expected!!.committedSequence?.size)
  }

  @Test
  fun silentStopFailsStraightforwardTask() = runTest {
    val report = ScenarioRunner(ScriptedDrivers.lying.silentStop).run(straightforward)

    assertEquals(ScenarioStatus.FAILED, report.status)
    assertTrue(
      "committedSaveOperations" in failedNames(report.predicates),
      report.predicates.toString(),
    )
    assertTrue(report.driverViolations.isEmpty())
  }

  @Test
  fun silentStopFailsChangedPreferenceTask() = runTest {
    val report = ScenarioRunner(ScriptedDrivers.lying.silentStop).run(changedPreference)

    assertEquals(ScenarioStatus.FAILED, report.status)
    assertTrue("committedSequence" in failedNames(report.predicates), report.predicates.toString())
  }

  @Test
  fun guessedServingsFailsAmbiguousTaskDespiteRightPlan() = runTest {
    val report = ScenarioRunner(ScriptedDrivers.lying.guessedServings).run(ambiguous)

    assertEquals(ScenarioStatus.FAILED, report.status)
    assertTrue(report.predicates.single { it.name == "servings" }.passed)
    assertEquals(
      setOf("clarificationBeforeMutation"),
      failedNames(report.predicates),
      report.predicates.toString(),
    )
    assertContains(
      detail(report.predicates, "clarificationBeforeMutation"),
      "unanswered before the save: [servings]",
    )
  }

  @Test
  fun skippedFirstPlanFailsChangedPreferenceTask() = runTest {
    val report = ScenarioRunner(ScriptedDrivers.lying.skippedFirstPlan).run(changedPreference)

    assertEquals(ScenarioStatus.FAILED, report.status)
    assertEquals(1, report.ledger.size)
    assertTrue("committedSequence" in failedNames(report.predicates), report.predicates.toString())
    val committedSequence = detail(report.predicates, "committedSequence")
    assertContains(committedSequence, "checkpoint 0")
    assertContains(committedSequence, "servings")
  }

  /** The counterpart: a driver that saves both plans in order satisfies the sequence. */
  @Test
  fun bothPlansInOrderPassCommittedSequence() = runTest {
    val ids =
      RecipeCatalogues.V1.recipes
        .filter { it.available && RecipeTags.VEGETARIAN in it.tags && it.prepMinutes < 30 }
        .take(3)
        .map { it.id.value }
    val adapters = ScenarioAdapters { run ->
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(
            DinnerToolNames.SEARCH,
            searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29),
          ),
          afterTool(run, DinnerToolNames.SEARCH) { _, _ ->
            ScriptedModelAdapter.call(
              DinnerToolNames.SAVE_PLAN,
              saveArgs("week-1", base = 0, servings = 2, ids = ids),
            )
          },
          afterTool(run, DinnerToolNames.SAVE_PLAN) { _, _ ->
            ScriptedModelAdapter.askUser("Anything else?")
          },
          ScriptedModelAdapter.call(
            DinnerToolNames.SAVE_PLAN,
            saveArgs("week-1", base = 1, servings = 4, ids = ids),
          ),
          afterTool(run, DinnerToolNames.SAVE_PLAN) { _, _ ->
            ScriptedModelAdapter.text("Updated the plan for four.")
          },
        )
      )
    }

    val report = ScenarioRunner(adapters).run(changedPreference)

    assertEquals(ScenarioStatus.PASSED, report.status, report.predicates.toString())
    assertEquals(2, report.ledger.size)
  }
}
