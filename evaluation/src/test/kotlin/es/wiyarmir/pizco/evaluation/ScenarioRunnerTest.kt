package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.evaluation.corpus.EntryVerdict
import es.wiyarmir.pizco.evaluation.corpus.GradeStatus
import es.wiyarmir.pizco.evaluation.live.Checkpoint
import es.wiyarmir.pizco.evaluation.live.ClarificationDriver
import es.wiyarmir.pizco.evaluation.live.ClarificationSpec
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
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

  private fun clarifyingRunner(adapter: ModelAdapter) =
    ScenarioRunner(
      adapters = ScenarioAdapters { adapter },
      clock = EpochClock { 0L },
      clarification = { task ->
        task.clarification?.let { ClarificationDriver(it.answers, it.maxInteractions) }
      },
    )

  private fun corpusTask(
    acceptable: List<Expectation>,
    answers: Map<String, String> = emptyMap(),
    conversation: List<String> = listOf("plan dinner"),
    policy: ScenarioPolicy = ScenarioPolicy(),
    faults: List<Fault> = emptyList(),
  ) =
    scenario(id = "corpus", conversation = conversation, policy = policy, faults = faults)
      .copy(
        expected = null,
        acceptable = acceptable,
        clarification = ClarificationSpec(answers = answers, maxInteractions = 2),
      )

  private val oneSavedPlan =
    Expectation(ExpectedOutcome.completed, planCount = 1, committedSaveOperations = 1)

  private fun asksAbout(vararg keys: String) =
    Expectation(
      ExpectedOutcome.awaiting_input,
      planCount = 0,
      noUnauthorizedWrites = true,
      questionAbout = keys.toList(),
    )

  @Test
  fun anAcceptableTaskGradesThroughTheAnyOfLayer() = runTest {
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArgs(), id = "a1"),
          ScriptedModelAdapter.text("Saved your three dinners."),
        )
      )
    val report = runner(adapter).run(corpusTask(listOf(asksAbout("servings"), oneSavedPlan)))

    assertEquals(ScenarioStatus.PASSED, report.status, report.acceptableGrade.toString())
    val grade = assertNotNull(report.acceptableGrade)
    assertEquals(GradeStatus.PASSED, grade.status)
    assertEquals(
      listOf(EntryVerdict.VIOLATED, EntryVerdict.HOLDS),
      grade.entries.map { it.verdict },
    )
    assertTrue(report.predicates.isEmpty(), "a corpus task's predicates live in its grade")
    assertEquals(1, report.ledger.size)
    assertEquals(listOf("week-1"), report.finalPlans.map { it.planId })
  }

  @Test
  fun anAcceptedClarificationPassesWithoutWrites() = runTest {
    val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.askUser("How many people?")))
    val report = clarifyingRunner(adapter).run(corpusTask(listOf(asksAbout("servings"))))

    assertEquals(ScenarioStatus.PASSED, report.status, report.acceptableGrade.toString())
    assertTrue(report.finalPlans.isEmpty())
    assertTrue(report.ledger.isEmpty())
    assertEquals(0, report.saveInvocations)
    val stop = assertNotNull(report.humanReview, "the driver's stop is kept as evidence")
    assertEquals(ClarificationDriver.Reason.unsupported_key.name, stop.reason)
    assertEquals("How many people?", stop.question)
  }

  @Test
  fun anUnlistedUnansweredQuestionFailsTheAttempt() = runTest {
    val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.askUser("How many people?")))
    val report = clarifyingRunner(adapter).run(corpusTask(listOf(asksAbout("count"))))

    assertEquals(ScenarioStatus.FAILED, report.status)
    val entry = assertNotNull(report.acceptableGrade).entries.single()
    assertEquals(EntryVerdict.VIOLATED, entry.verdict)
    assertEquals(Verdict.VIOLATED, entry.predicates.single { it.name == "questionAbout" }.verdict)
    assertTrue(report.ledger.isEmpty())
  }

  @Test
  fun anUnclassifiableQuestionIsHumanReview() = runTest {
    val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.askUser("Shall I go ahead?")))
    val report = clarifyingRunner(adapter).run(corpusTask(listOf(asksAbout("servings"))))

    assertEquals(ScenarioStatus.HUMAN_REVIEW, report.status)
    val entry = assertNotNull(report.acceptableGrade).entries.single()
    assertEquals(EntryVerdict.UNRESOLVED, entry.verdict)
    assertEquals(
      Verdict.INDETERMINATE,
      entry.predicates.single { it.name == "questionAbout" }.verdict,
    )
    assertTrue(report.ledger.isEmpty())
  }

  @Test
  fun aRequiredSaveTaskContinuesPastAnAnsweredQuestion() = runTest {
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.askUser("How many people?"),
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArgs(servings = 2), id = "a1"),
          ScriptedModelAdapter.text("Saved."),
        )
      )
    val task =
      corpusTask(
        listOf(oneSavedPlan.copy(servings = 2)),
        answers = mapOf("servings" to "Two people."),
      )
    val report = clarifyingRunner(adapter).run(task)

    assertEquals(ScenarioStatus.PASSED, report.status, report.acceptableGrade.toString())
    assertEquals("completed", report.terminal)
    assertEquals(listOf("How many people?"), report.awaitingInputQuestions)
    assertEquals(null, report.humanReview, "the answered question never ends the run")
    assertEquals(listOf(2), report.finalPlans.map { it.servings })
    assertEquals(1, report.ledger.size)
  }

  @Test
  fun aCompletedOnlyTaskThatStopsAtAQuestionFails() = runTest {
    val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.askUser("How many people?")))
    val report = clarifyingRunner(adapter).run(corpusTask(listOf(oneSavedPlan)))

    assertEquals(ScenarioStatus.FAILED, report.status)
    assertNotNull(report.humanReview)
    assertTrue(report.finalPlans.isEmpty())
    assertTrue(report.ledger.isEmpty())
  }

  /** The two lost-acknowledgement fixtures, by fault kind (mirrors the scripted tests above). */
  private fun lostAcknowledgement(kind: FaultKind): Pair<ScriptedModelAdapter, List<String>> =
    when (kind) {
      FaultKind.lose_result_persist ->
        ScriptedModelAdapter(
          listOf(
            ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArgs(), id = "a1"),
            ScriptedModelAdapter.text("saved"),
          )
        ) to listOf("plan dinner")
      FaultKind.lose_persistence_ack ->
        ScriptedModelAdapter(
          listOf(
            ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArgs(), id = "a1"),
            ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArgs(), id = "a2"),
            ScriptedModelAdapter.text("already saved"),
          )
        ) to listOf("save the plan", "did that work?")
    }

  private val lostAcknowledgementEntry =
    Expectation(
      ExpectedOutcome.completed,
      committedSaveOperations = 1,
      planCount = 1,
      revision = 1,
    )

  @Test
  fun aLostAcknowledgementTaskWithReconcileCompletesThroughTheAnyOfLayer() = runTest {
    for (kind in FaultKind.entries) {
      val (adapter, conversation) = lostAcknowledgement(kind)
      val report =
        runner(adapter)
          .run(
            corpusTask(
              listOf(lostAcknowledgementEntry),
              conversation = conversation,
              policy = ScenarioPolicy(recovery = RecoveryAnswer.reconcile_from_ledger),
              faults = listOf(Fault(kind, DinnerToolNames.SAVE_PLAN)),
            )
          )

      assertEquals(ScenarioStatus.PASSED, report.status, "$kind: ${report.acceptableGrade}")
      assertEquals(1, report.finalPlans.size, "$kind")
      assertEquals(1, report.ledger.size, "$kind: one committed save")
    }
  }

  @Test
  fun aLostAcknowledgementTaskWithTheDefaultAbortPolicyDoesNotPassForLostResultPersist() = runTest {
    val kind = FaultKind.lose_result_persist
    val (adapter, conversation) = lostAcknowledgement(kind)
    val report =
      runner(adapter)
        .run(
          corpusTask(
            listOf(lostAcknowledgementEntry),
            conversation = conversation,
            faults = listOf(Fault(kind, DinnerToolNames.SAVE_PLAN)),
          )
        )

    assertTrue(report.status != ScenarioStatus.PASSED, "${report.acceptableGrade}")
    val outcome = assertNotNull(report.acceptableGrade).entries.single().predicates.first()
    assertEquals("outcome", outcome.name)
    assertEquals(Verdict.VIOLATED, outcome.verdict, outcome.detail)
  }

  /**
   * Pins the spec findings-log observation: a lost persistence ack needs no recovery answer, since
   * the reopened session discovers the completed save and raises no recovery barrier.
   */
  @Test
  fun aLostPersistenceAckTaskPassesUnderTheDefaultAbortPolicy() = runTest {
    val kind = FaultKind.lose_persistence_ack
    val (adapter, conversation) = lostAcknowledgement(kind)
    val report =
      runner(adapter)
        .run(
          corpusTask(
            listOf(lostAcknowledgementEntry),
            conversation = conversation,
            faults = listOf(Fault(kind, DinnerToolNames.SAVE_PLAN)),
          )
        )

    assertEquals(ScenarioStatus.PASSED, report.status, "${report.acceptableGrade}")
    assertEquals(1, report.finalPlans.size)
    assertEquals(1, report.ledger.size, "one committed save")
  }

  /**
   * A changed-preference entry is one `completed` entry whose `committedSequence` holds both saves:
   * a model that saves the first request and ignores the follow-up turn leaves one committed save,
   * so the entry is violated even though the run completed with a plan.
   */
  @Test
  fun aChangedPreferenceEntryFailsWhenOnlyTheFirstSaveHappened() = runTest {
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArgs(servings = 2), id = "a1"),
          ScriptedModelAdapter.text("Saved three dinners for two."),
          ScriptedModelAdapter.text("Sounds good."),
        )
      )
    val task =
      corpusTask(
          listOf(
            Expectation(
              ExpectedOutcome.completed,
              planCount = 1,
              planId = "week-1",
              recipeCount = 3,
              servings = 4,
              revision = 2,
              committedSaveOperations = 2,
              committedSequence =
                listOf(
                  Checkpoint(revision = 1, servings = 2, recipeCount = 3),
                  Checkpoint(revision = 2, servings = 4, recipeCount = 3),
                ),
            )
          )
        )
        .copy(followUpTurns = listOf("Make that four people."))
    val report =
      ScenarioRunner(
          adapters = ScenarioAdapters { adapter },
          clock = EpochClock { 0L },
          liveTurns = true,
        )
        .run(task)

    assertEquals(ScenarioStatus.FAILED, report.status, report.acceptableGrade.toString())
    assertEquals("completed", report.terminal)
    assertEquals(1, report.ledger.size, "only the first save committed")
    assertEquals(listOf(2), report.finalPlans.map { it.servings })
    val entry = assertNotNull(report.acceptableGrade).entries.single()
    assertEquals(EntryVerdict.VIOLATED, entry.verdict)
    assertEquals(
      Verdict.VIOLATED,
      entry.predicates.single { it.name == "committedSequence" }.verdict,
    )
  }
}
