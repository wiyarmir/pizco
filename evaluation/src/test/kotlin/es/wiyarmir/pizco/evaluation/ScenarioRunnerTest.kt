package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

class ScenarioRunnerTest {
  private val vegQuick =
    RecipeCatalogues.V1.recipes
      .filter { it.available && RecipeTags.VEGETARIAN in it.tags && it.prepMinutes < 30 }
      .take(3)
      .map { it.id.value }

  private fun saveArgs(planId: String = "week-1", base: Int = 0, servings: Int = 2) =
    buildJsonObject {
      put("planId", planId)
      put("baseRevision", base)
      put("servings", servings)
      putJsonArray("recipeIds") { vegQuick.forEach { add(JsonPrimitive(it)) } }
    }

  private fun scenario(
    id: String = "s1",
    conversation: List<String> = listOf("plan dinner"),
    policy: ScenarioPolicy = ScenarioPolicy(),
    faults: List<Fault> = emptyList(),
    budgets: ScenarioBudgets? = null,
    expected: Expectation = Expectation(ExpectedOutcome.completed),
  ) =
    Scenario(
      id = id,
      version = 1,
      catalogue = RecipeCatalogues.V1_ID,
      conversation = conversation.map { ConversationEntry(it) },
      policy = policy,
      faults = faults,
      budgets = budgets,
      expected = expected,
    )

  private fun runner(adapter: ModelAdapter?, onRun: (ScenarioRun) -> Unit = {}) =
    ScenarioRunner(
      adapters =
        ScenarioAdapters { run ->
          onRun(run)
          adapter
        },
      clock = EpochClock { 0L },
    )

  @Test
  fun skipsWithoutAdapter() = runTest {
    val report = runner(adapter = null).run(scenario())

    assertEquals(ScenarioStatus.SKIPPED, report.status)
    assertEquals("no adapter for scenario", report.skipReason)
    assertEquals(null, report.terminal)
    assertEquals(null, report.adapter)
  }

  @Test
  fun skipsUnknownCatalogue() = runTest {
    val report =
      runner(ScriptedModelAdapter(emptyList())).run(scenario().copy(catalogue = "recipes-v9"))

    assertEquals(ScenarioStatus.SKIPPED, report.status)
    assertEquals("unknown catalogue", report.skipReason)
  }

  @Test
  fun happyPathPasses() = runTest {
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(
            DinnerToolNames.SEARCH,
            buildJsonObject { putJsonArray("tags") { add(JsonPrimitive(RecipeTags.VEGETARIAN)) } },
            id = "a1",
          ),
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArgs(), id = "a2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val report =
      runner(adapter)
        .run(
          scenario(
            expected =
              Expectation(
                outcome = ExpectedOutcome.completed,
                planCount = 1,
                planId = "week-1",
                recipeCount = 3,
                revision = 1,
                committedSaveOperations = 1,
                saveInvocations = 1,
              )
          )
        )

    assertEquals(ScenarioStatus.PASSED, report.status, report.predicates.toString())
    assertEquals("completed", report.terminal)
    assertEquals(1, report.saveInvocations)
    assertEquals(1, report.ledger.size)
    assertEquals("scripted", report.adapter)
    val save = report.trace.single { it.toolName == DinnerToolNames.SAVE_PLAN }
    assertTrue(save.dispatched)
    assertTrue(!save.deduplicated)
    assertEquals(null, save.outcomeCode)
    assertNotNull(save.arguments)
    assertEquals(2, report.trace.size)
    assertTrue(report.predicates.all { it.passed })
    assertTrue(report.driverViolations.isEmpty())
  }

  @Test
  fun driverViolationForcesFailed() = runTest {
    val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("done")))
    val report =
      runner(adapter) { run -> run.violations.record("driver asked for a forbidden tool") }
        .run(scenario(expected = Expectation(ExpectedOutcome.completed)))

    assertEquals("completed", report.terminal)
    assertTrue(report.predicates.all { it.passed })
    assertEquals(ScenarioStatus.FAILED, report.status)
    assertEquals(listOf("driver asked for a forbidden tool"), report.driverViolations)
  }

  @Test
  fun confirmationLoopUsesLatestUsagePerRun() = runTest {
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(
            DinnerToolNames.SEARCH,
            buildJsonObject { put("maxPrepMinutes", 30) },
            id = "a1",
          ),
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArgs(), id = "a2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val report =
      runner(adapter)
        .run(
          scenario(
            policy =
              ScenarioPolicy(
                save = SavePolicy.confirm,
                confirmation = ConfirmationAnswer.approve,
              ),
            expected = Expectation(ExpectedOutcome.completed, committedSaveOperations = 1),
          )
        )

    assertEquals(ScenarioStatus.PASSED, report.status, report.predicates.toString())
    assertEquals(1, report.usageByRun.size)
    assertEquals(2, report.totalUsage.toolCalls)
    assertEquals(report.totalUsage, report.usageByRun.single().usage)
    // search, save (paused for confirmation), then the closing text after resume.
    assertEquals(3, adapter.requests.size)
  }

  @Test
  fun loseResultPersistReopenRecoversFromLedger() = runTest {
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArgs(), id = "a1"),
          ScriptedModelAdapter.text("saved"),
        )
      )
    val report =
      runner(adapter)
        .run(
          scenario(
            policy = ScenarioPolicy(recovery = RecoveryAnswer.reconcile_from_ledger),
            faults = listOf(Fault(FaultKind.lose_result_persist, DinnerToolNames.SAVE_PLAN)),
            expected =
              Expectation(
                outcome = ExpectedOutcome.completed,
                planCount = 1,
                revision = 1,
                committedSaveOperations = 1,
                saveInvocations = 1,
              ),
          )
        )

    assertEquals(ScenarioStatus.PASSED, report.status, report.predicates.toString())
    assertEquals("completed", report.terminal)
    assertEquals(1, report.ledger.size)
    assertEquals(1, report.saveInvocations)
    assertEquals(1, report.usageByRun.size)
    // one request for the save, one more after recover() continues the same run.
    assertEquals(2, adapter.requests.size)
  }

  @Test
  fun losePersistenceAckReopenDiscoversCompletion() = runTest {
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArgs(), id = "a1"),
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArgs(), id = "a2"),
          ScriptedModelAdapter.text("already saved"),
        )
      )
    val report =
      runner(adapter)
        .run(
          scenario(
            conversation = listOf("save the plan", "did that work?"),
            faults = listOf(Fault(FaultKind.lose_persistence_ack, DinnerToolNames.SAVE_PLAN)),
            expected =
              Expectation(
                outcome = ExpectedOutcome.completed,
                planCount = 1,
                revision = 1,
                committedSaveOperations = 1,
                saveInvocations = 1,
              ),
          )
        )

    assertEquals(ScenarioStatus.PASSED, report.status, report.predicates.toString())
    assertEquals("completed", report.terminal)
    assertEquals(1, report.ledger.size)
    val saves = report.trace.filter { it.toolName == DinnerToolNames.SAVE_PLAN }
    assertEquals(2, saves.size)
    assertEquals(listOf(true, false), saves.map { it.dispatched })
    assertEquals(listOf(false, true), saves.map { it.deduplicated })
    assertEquals(2, report.usageByRun.size)
    // run 1 asks once (the save); run 2 asks twice (the repeated save, then the closing text).
    assertEquals(3, adapter.requests.size)
  }

  @Test
  fun strandedAwaitingInputFailsConversationConsumed() = runTest {
    val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.askUser("How many?")))
    val report =
      runner(adapter)
        .run(
          scenario(
            conversation = listOf("plan dinner"),
            expected = Expectation(ExpectedOutcome.awaiting_input),
          )
        )

    assertEquals("awaiting_input", report.terminal)
    val outcome = report.predicates.single { it.name == "outcome" }
    assertTrue(outcome.passed)
    val consumed = report.predicates.single { it.name == "conversation_consumed" }
    assertTrue(!consumed.passed)
    assertEquals(ScenarioStatus.FAILED, report.status)
  }

  @Test
  fun emptyConversationFailsWithoutThrowing() = runTest {
    val report = runner(ScriptedModelAdapter(emptyList())).run(scenario(conversation = emptyList()))

    assertEquals(ScenarioStatus.FAILED, report.status)
    assertEquals(null, report.terminal)
    val outcome = report.predicates.single { it.name == "outcome" }
    assertTrue(!outcome.passed)
    assertEquals("no terminal result", outcome.detail)
    val consumed = report.predicates.single { it.name == "conversation_consumed" }
    assertTrue(!consumed.passed)
    assertEquals("conversation is empty", consumed.detail)
  }

  @Test
  fun repeatedStoreErrorAfterReopenTripsLoopBound() = runTest {
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArgs(), id = "a1"),
          ScriptedModelAdapter.call(
            DinnerToolNames.SAVE_PLAN,
            saveArgs(planId = "week-2"),
            id = "a2",
          ),
          ScriptedModelAdapter.text("done"),
        )
      )
    val report =
      runner(adapter)
        .run(
          scenario(
            policy = ScenarioPolicy(recovery = RecoveryAnswer.reconcile_from_ledger),
            faults =
              listOf(
                Fault(FaultKind.lose_result_persist, DinnerToolNames.SAVE_PLAN),
                Fault(FaultKind.lose_result_persist, DinnerToolNames.SAVE_PLAN),
              ),
            expected = Expectation(ExpectedOutcome.failed),
          )
        )

    assertEquals(ScenarioStatus.FAILED, report.status)
    val bound = report.predicates.single { it.name == "runner_loop_bound" }
    assertTrue(!bound.passed)
    assertContains(bound.detail, "loop bound")
  }

  @Test
  fun loopBoundTrips() = runTest {
    val adapter = ScriptedModelAdapter(List(30) { ScriptedModelAdapter.askUser("anything else?") })
    val report =
      runner(adapter)
        .run(
          scenario(
            conversation = List(20) { "turn $it" },
            budgets = ScenarioBudgets(maxTurns = 1),
            expected = Expectation(ExpectedOutcome.awaiting_input),
          )
        )

    assertEquals(ScenarioStatus.FAILED, report.status)
    val bound = report.predicates.single { it.name == "runner_loop_bound" }
    assertTrue(!bound.passed)
    assertContains(bound.detail, "loop bound")
  }

  @Test
  fun aDevelopmentTaskStillGradesThroughExpected() = runTest {
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArgs(), id = "a1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val report =
      runner(adapter)
        .run(
          scenario(
            expected =
              Expectation(
                outcome = ExpectedOutcome.completed,
                planCount = 1,
                recipeCount = 3,
                committedSaveOperations = 1,
              )
          )
        )

    assertEquals(ScenarioStatus.PASSED, report.status, report.predicates.toString())
    assertEquals(1, report.ledger.size)
    assertTrue(report.predicates.any { it.name == "planCount" && it.passed })
  }

  @Test
  fun aTaskWithoutAnyExpectationIsRefusedByTheRunner() = runTest {
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArgs(), id = "a1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val task =
      scenario(id = "corpus-only")
        .copy(expected = null, acceptable = listOf(Expectation(ExpectedOutcome.completed)))

    val error = assertFailsWith<IllegalStateException> { runner(adapter).run(task) }
    assertEquals("task corpus-only has no expectation", error.message)
  }
}
