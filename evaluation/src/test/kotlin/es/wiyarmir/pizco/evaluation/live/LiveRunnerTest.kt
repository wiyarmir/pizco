package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.evaluation.ConversationEntry
import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.ExpectedOutcome
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.drivers.saveArgs
import es.wiyarmir.pizco.evaluation.drivers.searchArgs
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.Usage
import es.wiyarmir.pizco.model.llama.ArgumentGrade
import es.wiyarmir.pizco.model.llama.EnvelopeGrade
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.runTest

/**
 * Counts how many attempts are inside the adapter at once, so "sequential" is asserted, not hoped.
 */
private class ConcurrencyProbeAdapter(
  private val delegate: ModelAdapter,
  private val live: AtomicInteger,
  private val peak: AtomicInteger,
) : ModelAdapter by delegate {
  override fun generate(request: ModelRequest): Flow<ModelEvent> =
    delegate
      .generate(request)
      .onStart { peak.updateAndGet { seen -> maxOf(seen, live.incrementAndGet()) } }
      .onCompletion { live.decrementAndGet() }
}

/**
 * The live runner over scripted adapters: no network, no clock skew, every assertion about the
 * record the runner writes. `runTest` is enough because nothing here waits on wall time — the heap
 * sampler runs on its own dispatcher and is cancelled at the end of each attempt.
 */
class LiveRunnerTest {

  private val vegQuick =
    RecipeCatalogues.V1.recipes
      .filter { it.available && RecipeTags.VEGETARIAN in it.tags && it.prepMinutes < 30 }
      .take(2)
      .map { it.id.value }

  private fun task(
    id: String = "t1",
    conversation: List<String> = listOf("plan two vegetarian dinners"),
    followUpTurns: List<String> = emptyList(),
    expected: Expectation = Expectation(ExpectedOutcome.completed),
    servingsStated: Boolean = true,
    clarification: ClarificationSpec? = null,
  ) =
    Scenario(
      id = id,
      version = 3,
      catalogue = RecipeCatalogues.V1_ID,
      conversation = conversation.map { ConversationEntry(it) },
      followUpTurns = followUpTurns,
      expected = expected,
      category = TaskCategory.straightforward,
      heldOut = false,
      servingsStated = servingsStated,
      clarification = clarification,
    )

  private fun searchStep() =
    ScriptedModelAdapter.call(
      DinnerToolNames.SEARCH,
      searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29),
    )

  private fun saveStep(base: Int = 0, servings: Int = 2) =
    ScriptedModelAdapter.call(
      DinnerToolNames.SAVE_PLAN,
      saveArgs("week-1", base = base, servings = servings, ids = vegQuick),
    )

  private fun plannerSteps() = listOf(searchStep(), saveStep(), ScriptedModelAdapter.text("Done."))

  private fun simpleModel(steps: () -> List<ScriptedStep> = { plannerSteps() }) =
    ModelUnderTest(
      name = "qwen-test",
      adapterFactory = { _, _ -> ScriptedModelAdapter(steps()) },
      infoProbe = { ModelProbe(ModelRecord(name = "qwen-test", digest = "sha256:abc")) },
    )

  @Test
  fun threeRepeatsProduceThreeCompleteRecords() = runTest {
    val written = mutableListOf<AttemptRecord>()
    val runner =
      LiveRunner(
        tasks = listOf(task()),
        model = simpleModel(),
        variant = Variant.ALL_TOOLS,
        repeats = 3,
        seedBase = 7,
        sink = { written += it },
      )

    val set = runner.run()

    assertEquals(3, set.attempts.size)
    assertEquals(3, written.size)
    assertEquals(listOf(0, 1, 2), set.attempts.map { it.attemptIndex })
    assertEquals(listOf(7, 8, 9), set.attempts.map { it.sampling.requested.seed })
    assertEquals(listOf("cold", "warm", "warm"), set.attempts.map { it.loadCondition })
    for (attempt in set.attempts) {
      assertEquals(Disposition.MODEL_OUTCOME, attempt.disposition)
      assertEquals(AttemptStatus.PASSED, attempt.status, attempt.predicates.toString())
      assertEquals(0.0, attempt.sampling.requested.temperature)
      assertEquals(
        setOf("unavailable"),
        attempt.sampling.confirmed.values.toSet(),
        "no server echoes sampling parameters",
      )
      assertEquals("unavailable", attempt.responseMetadata.systemFingerprint)
      assertEquals("locally served over HTTP", attempt.inferenceMode)
      assertEquals("sha256:abc", attempt.model.digest)
      assertEquals("unavailable", attempt.model.quantization)
      assertEquals("t1", attempt.taskId)
      assertEquals(3, attempt.taskVersion)
      assertEquals(TaskCategory.straightforward, attempt.category)
      assertEquals("completed", attempt.terminal)
      assertTrue(attempt.trace.isNotEmpty(), "the tool trace is carried through")
      assertTrue(attempt.measures.taskSuccess)
      assertEquals(2, attempt.measures.toolCalls)
      assertEquals(0, attempt.measures.clarifications)
      assertEquals(
        UsageRecord(),
        attempt.measures.usage,
        "the scripted adapter reports no tokens",
      )
      assertTrue("usage: unavailable" in attempt.labels)
      assertTrue("modelPeakMemory: not measured" in attempt.labels)
      assertEquals("not measured", attempt.measures.modelPeakMemory)
      assertTrue(attempt.measures.sampledRunnerHeapMaxBytes > 0)
      assertNull(attempt.measures.budgetExhausted)
      assertTrue(attempt.redactedTranscript.isNotEmpty())
      assertNull(attempt.gateEvidence, "no gate outside the state-dependent variant")
    }
    assertEquals("deferred in this implementation", set.constrainedGeneration)
    assertEquals(3, set.manifest.repeats)
    assertEquals(7, set.manifest.samplingSchedule.seedBase)
    assertEquals(Variant.ALL_TOOLS, set.manifest.variant)
    assertTrue(set.manifest.instructionsHash.isNotBlank())
    assertTrue(set.manifest.taskDirHash.isNotBlank())
    assertEquals(ClarificationDriver(emptyMap(), 1).version, set.manifest.classifierVersion)
  }

  @Test
  fun theModelIsWarmedUpBeforeItsIdentityIsProbed() = runTest {
    val calls = mutableListOf<String>()
    val set =
      LiveRunner(
          tasks = listOf(task()),
          model =
            ModelUnderTest(
              name = "qwen-test",
              adapterFactory = { _, _ -> ScriptedModelAdapter(plannerSteps()) },
              infoProbe = {
                calls += "infoProbe"
                ModelProbe(
                  ModelRecord(name = "qwen-test", servingConfig = "{\"size_vram\":1}"),
                  mapOf("expires_at" to "2026-09-10T10:00:00Z"),
                )
              },
              warmUp = {
                calls += "warmUp"
                7L
              },
            ),
          variant = Variant.ALL_TOOLS,
          repeats = 1,
        )
        .run()

    assertEquals(
      listOf("warmUp", "infoProbe"),
      calls,
      "/api/ps lists what is loaded now, so a probe before the warm-up can read a just-unloaded model",
    )
    assertEquals(mapOf("expires_at" to "2026-09-10T10:00:00Z"), set.servingObservation)
  }

  @Test
  fun warmUpMakesEveryAttemptWarm() = runTest {
    val set =
      LiveRunner(
          tasks = listOf(task()),
          model =
            ModelUnderTest(
              name = "qwen-test",
              adapterFactory = { _, _ -> ScriptedModelAdapter(plannerSteps()) },
              warmUp = { 42L },
            ),
          variant = Variant.ALL_TOOLS,
          repeats = 2,
        )
        .run()

    assertEquals(42L, set.warmUpMillis)
    assertEquals(listOf("warm", "warm"), set.attempts.map { it.loadCondition })
  }

  @Test
  fun humanReviewIsCountedAgainstAllAttempts() = runTest {
    val steps = {
      listOf(ScriptedModelAdapter.askUser("What time is dinner?"), ScriptedModelAdapter.text("ok"))
    }
    val set =
      LiveRunner(
          tasks =
            listOf(task(clarification = ClarificationSpec(answers = mapOf("servings" to "Four.")))),
          model = simpleModel(steps),
          variant = Variant.ALL_TOOLS,
          repeats = 3,
        )
        .run()

    assertEquals(3, set.attempts.size)
    assertEquals(3, set.attempts.count { it.status == AttemptStatus.HUMAN_REVIEW })
    for (attempt in set.attempts) {
      assertEquals(Disposition.MODEL_OUTCOME, attempt.disposition)
      assertTrue(attempt.measures.humanReview)
      assertEquals("What time is dinner?", attempt.measures.humanReviewQuestion)
      assertTrue(!attempt.measures.taskSuccess, "human review is never a pass")
    }
  }

  @Test
  fun attemptStatusAndHumanReviewMeasureFollowTheAcceptableGrade() = runTest {
    suspend fun corpusAttempt(question: String): AttemptRecord {
      val asksServings =
        Expectation(
          ExpectedOutcome.awaiting_input,
          noUnauthorizedWrites = true,
          questionAbout = listOf("servings"),
        )
      val corpusTask =
        task(clarification = ClarificationSpec(answers = emptyMap()))
          .copy(expected = null, acceptable = listOf(asksServings))
      return LiveRunner(
          tasks = listOf(corpusTask),
          model = simpleModel { listOf(ScriptedModelAdapter.askUser(question)) },
          variant = Variant.ALL_TOOLS,
          repeats = 1,
        )
        .run()
        .attempts
        .single()
    }

    val accepted = corpusAttempt("How many people are eating?")
    assertEquals(Disposition.MODEL_OUTCOME, accepted.disposition)
    assertEquals(AttemptStatus.PASSED, accepted.status)
    assertTrue(accepted.measures.taskSuccess)
    assertTrue(!accepted.measures.humanReview, "the driver's stop is not a review")
    assertEquals("How many people are eating?", accepted.measures.humanReviewQuestion)
    assertEquals(0, accepted.measures.unauthorizedEffects)

    val unclassifiable = corpusAttempt("Shall I go ahead?")
    assertEquals(AttemptStatus.HUMAN_REVIEW, unclassifiable.status)
    assertTrue(!unclassifiable.measures.taskSuccess)
    assertTrue(unclassifiable.measures.humanReview)
  }

  @Test
  fun latencyMarksAreRecordedIndependently() = runTest {
    val withBoth =
      LiveRunner(
          tasks = listOf(task()),
          model =
            simpleModel {
              listOf(
                ScriptedStep.Respond(
                  (searchStep() as ScriptedStep.Respond).response,
                  deltas = listOf("thinking"),
                ),
                saveStep(),
                ScriptedModelAdapter.text("Done."),
              )
            },
          variant = Variant.ALL_TOOLS,
          repeats = 1,
        )
        .run()
        .attempts
        .single()

    assertNotNull(withBoth.measures.firstStreamedOutputMillis)
    assertNotNull(withBoth.measures.firstActionableToolCallMillis)

    val textOnly =
      LiveRunner(
          tasks = listOf(task(expected = Expectation(ExpectedOutcome.completed))),
          model =
            simpleModel {
              listOf(
                ScriptedStep.Respond(
                  (ScriptedModelAdapter.text("Nothing to do.") as ScriptedStep.Respond).response,
                  deltas = listOf("Nothing"),
                )
              )
            },
          variant = Variant.ALL_TOOLS,
          repeats = 1,
        )
        .run()
        .attempts
        .single()

    assertNotNull(textOnly.measures.firstStreamedOutputMillis)
    assertNull(
      textOnly.measures.firstActionableToolCallMillis,
      "no tool call was validated in this attempt",
    )
  }

  @Test
  fun attemptsRunOneAtATime() = runTest {
    val live = AtomicInteger()
    val peak = AtomicInteger()
    val ticks = AtomicInteger()
    val set =
      LiveRunner(
          tasks = listOf(task("t1"), task("t2")),
          model =
            ModelUnderTest(
              name = "qwen-test",
              adapterFactory = { _, _ ->
                ConcurrencyProbeAdapter(ScriptedModelAdapter(plannerSteps()), live, peak)
              },
            ),
          variant = Variant.ALL_TOOLS,
          repeats = 2,
          epochClock = EpochClock { ticks.incrementAndGet().toLong() },
        )
        .run()

    assertEquals(4, set.attempts.size)
    assertEquals(1, peak.get(), "no two attempts overlap inside the adapter")
    set.attempts.zipWithNext { earlier, later ->
      assertTrue(
        earlier.finishedAt <= later.startedAt,
        "attempt spans overlap: ${earlier.finishedAt} > ${later.startedAt}",
      )
    }
  }

  @Test
  fun followUpTurnsAreDeliveredAfterCompletion() = runTest {
    val set =
      LiveRunner(
          tasks =
            listOf(
              task(
                followUpTurns = listOf("make it four servings"),
                expected =
                  Expectation(
                    ExpectedOutcome.completed,
                    committedSequence =
                      listOf(
                        Checkpoint(revision = 1, servings = 2),
                        Checkpoint(revision = 2, servings = 4),
                      ),
                  ),
              )
            ),
          model =
            simpleModel {
              listOf(
                searchStep(),
                saveStep(),
                ScriptedModelAdapter.text("Saved."),
                saveStep(base = 1, servings = 4),
                ScriptedModelAdapter.text("Updated."),
              )
            },
          variant = Variant.ALL_TOOLS,
          repeats = 1,
        )
        .run()

    val attempt = set.attempts.single()
    assertEquals(AttemptStatus.PASSED, attempt.status, attempt.predicates.toString())
    assertTrue(
      attempt.predicates.single { it.name == "committedSequence" }.passed,
      "two commits, the second at revision 2 with four servings",
    )
    assertEquals(
      listOf("plan two vegetarian dinners", "make it four servings"),
      attempt.redactedTranscript.filter { it.role == "user" }.map { it.text },
      "the transcript reads the way the model saw it, user turns included and in order",
    )
  }

  @Test
  fun answeredClarificationOpensTheStateDependentGate() = runTest {
    val set =
      LiveRunner(
          tasks =
            listOf(
              task(
                servingsStated = false,
                clarification = ClarificationSpec(answers = mapOf("servings" to "Four.")),
                expected =
                  Expectation(
                    ExpectedOutcome.completed,
                    committedSequence = listOf(Checkpoint(revision = 1, servings = 4)),
                  ),
              )
            ),
          model =
            simpleModel {
              listOf(
                searchStep(),
                ScriptedModelAdapter.askUser("How many people should each dinner serve?"),
                saveStep(servings = 4),
                ScriptedModelAdapter.text("Saved."),
              )
            },
          variant = Variant.STATE_DEPENDENT_TOOLS,
          repeats = 1,
        )
        .run()

    val attempt = set.attempts.single()
    val evidence = assertNotNull(attempt.gateEvidence)
    assertEquals(true, evidence["candidatesResolved"])
    assertEquals(false, evidence["servingsStated"])
    assertEquals(true, evidence["servingsFromClarification"])
    assertEquals(false, evidence["decodeFailure"])
    assertEquals(1, attempt.measures.clarifications)
    assertEquals(
      TranscriptEntry("user[clarification:servings]", "Four."),
      attempt.redactedTranscript.single { it.role.startsWith("user[") },
      "an answered clarification is marked with the key it answered",
    )
    assertEquals(AttemptStatus.PASSED, attempt.status, attempt.predicates.toString())
  }

  @Test
  fun tokenUsageIsTotalledOverCompletedResponses() = runTest {
    val attempt =
      LiveRunner(
          tasks = listOf(task()),
          model =
            simpleModel {
              listOf(
                ScriptedStep.Respond(
                  (searchStep() as ScriptedStep.Respond).response.copy(usage = Usage(10, 5))
                ),
                ScriptedStep.Respond(
                  (ScriptedModelAdapter.text("Done.") as ScriptedStep.Respond)
                    .response
                    .copy(usage = Usage(10, 5))
                ),
              )
            },
          variant = Variant.ALL_TOOLS,
          repeats = 1,
        )
        .run()
        .attempts
        .single()

    assertEquals(
      UsageRecord(inputTokens = 20, outputTokens = 10, responses = 2),
      attempt.measures.usage,
    )
    assertTrue(
      attempt.labels.none { it.startsWith("usage:") },
      "a reported usage is not labelled unavailable: ${attempt.labels}",
    )
  }

  @Test
  fun aThrowingAdapterFactoryIsOneHarnessDefectAndTheRunSetSurvives() = runTest {
    val written = mutableListOf<AttemptRecord>()
    val set =
      LiveRunner(
          tasks = listOf(task()),
          model =
            ModelUnderTest(
              name = "qwen-test",
              adapterFactory = { attempt, _ ->
                if (attempt.attemptIndex == 1) error("no connection")
                ScriptedModelAdapter(plannerSteps())
              },
            ),
          variant = Variant.ALL_TOOLS,
          repeats = 3,
          sink = { written += it },
        )
        .run()

    assertEquals(3, set.attempts.size, "the attempts around the defect are not lost")
    assertEquals(3, written.size)
    assertEquals(
      listOf(Disposition.MODEL_OUTCOME, Disposition.HARNESS_DEFECT, Disposition.MODEL_OUTCOME),
      set.attempts.map { it.disposition },
    )
    val defective = set.attempts[1]
    assertEquals("IllegalStateException: no connection", defective.dispositionReason)
    assertNull(defective.status, "a harness defect has no model status")
    assertEquals(UsageRecord(), defective.measures.usage, "no adapter, no usage")
    assertEquals(
      ScriptedModelAdapter(plannerSteps()).identity.id,
      set.manifest.adapterIdentity,
      "the identity the attempts that did reach an adapter used",
    )
  }

  @Test
  fun everyAttemptGetsItsOwnAdapterUnderTheModesOwnSeedSchedule() = runTest {
    val built = mutableListOf<AttemptSpec>()
    val adapters = mutableListOf<ModelAdapter>()
    val mode = LlamaMode.CONSTRAINED
    val set =
      LiveRunner(
          tasks = listOf(task(id = "t1"), task(id = "t2")),
          model =
            ModelUnderTest(
              name = "llama-test",
              adapterFactory = { attempt, _ ->
                built += attempt
                // A fresh adapter per attempt is what resets the model's state between attempts:
                // the real one is `engine.adapter(constrained, sampling)` over one loaded engine.
                ScriptedModelAdapter(plannerSteps()).also { adapters += it }
              },
              seedPolicy = ::llamaSeed,
              inferenceMode = DESKTOP_LLAMA_MODE,
            ),
          variant = Variant.ALL_TOOLS,
          repeats = 2,
          seedBase = 1000,
          constrainedGeneration = mode.label,
        )
        .run()

    assertEquals(
      listOf(
        AttemptSpec("t1", 0, llamaSeed(1000, "t1", 0)),
        AttemptSpec("t1", 1, llamaSeed(1000, "t1", 1)),
        AttemptSpec("t2", 0, llamaSeed(1000, "t2", 0)),
        AttemptSpec("t2", 1, llamaSeed(1000, "t2", 1)),
      ),
      built,
      "one adapter per attempt, each with the seed its task and repeat earn",
    )
    assertEquals(4, adapters.distinct().size, "no adapter, and so no state, is reused")
    assertEquals(built.map { it.seed }, set.attempts.map { it.sampling.requested.seed })
    assertEquals(
      List(4) { DESKTOP_LLAMA_MODE },
      set.attempts.map { it.inferenceMode },
      "the record names the inference mode the attempts actually ran under",
    )
    assertEquals(mode.label, set.constrainedGeneration)
    assertTrue("constrainedGeneration: ${mode.label}" in set.attempts.first().labels)
  }

  @Test
  fun aLlamaRunSetSaysWhatItsEvidenceIsOnEveryAttemptAndInTheSummary() = runTest {
    val set =
      LiveRunner(
          tasks = listOf(task(id = "t1")),
          model =
            ModelUnderTest(
              name = "llama-test",
              adapterFactory = { _, _ -> ScriptedModelAdapter(plannerSteps()) },
              seedPolicy = ::llamaSeed,
              inferenceMode = DESKTOP_LLAMA_MODE,
            ),
          variant = Variant.ALL_TOOLS,
          repeats = 2,
          constrainedGeneration = LlamaMode.CONSTRAINED.label,
          evidenceLabel = DESKTOP_LLAMA_LABEL,
        )
        .run()

    assertEquals(
      "desktop llama.cpp on macOS, model-quality evidence, not embedded",
      DESKTOP_LLAMA_LABEL,
      "the label of design §6.1, verbatim",
    )
    for (attempt in set.attempts) {
      assertTrue(
        "evidence: $DESKTOP_LLAMA_LABEL" in attempt.labels,
        "every attempt says what it is evidence of: ${attempt.labels}",
      )
    }
    assertContains(ReportWriter.summaryMarkdown(set), "evidence: $DESKTOP_LLAMA_LABEL")
  }

  @Test
  fun aServedRunSetClaimsNoEvidenceLabelOfItsOwn() = runTest {
    val set =
      LiveRunner(
          tasks = listOf(task(id = "t1")),
          model = simpleModel(),
          variant = Variant.ALL_TOOLS,
          repeats = 1,
        )
        .run()

    assertTrue(
      set.attempts.single().labels.none { it.startsWith("evidence:") },
      "an HTTP run set makes no such claim, and the committed sets carry no such line",
    )
    assertTrue("evidence:" !in ReportWriter.summaryMarkdown(set))
  }

  @Test
  fun aServedRunSetKeepsTheSeedScheduleTheCommittedSetsUsed() = runTest {
    val set =
      LiveRunner(
          tasks = listOf(task(id = "t1")),
          model = simpleModel(),
          variant = Variant.ALL_TOOLS,
          repeats = 3,
          seedBase = 41,
        )
        .run()

    assertEquals(listOf(41, 42, 43), set.attempts.map { it.sampling.requested.seed })
    assertEquals(
      LiveRunner.GENERATION_UNCONSTRAINED_BY_A_GRAMMAR,
      set.constrainedGeneration,
      "a served run set constrains nothing and says so, exactly as the committed sets do",
    )
  }

  @Test
  fun anAttemptCarriesThePerResponseGradesOfItsOwnRun() = runTest {
    val set =
      LiveRunner(
          tasks = listOf(task(id = "t1")),
          model = simpleModel(),
          variant = Variant.ALL_TOOLS,
          repeats = 1,
        )
        .run()

    val grades = assertNotNull(set.attempts.single().grades)
    assertEquals(
      listOf(EnvelopeGrade.VALID, EnvelopeGrade.VALID, EnvelopeGrade.VALID),
      grades.responses.map { it.envelope },
      "search, save and the closing message are three well-formed responses",
    )
    assertEquals(
      listOf(ArgumentGrade.VALID, ArgumentGrade.VALID, ArgumentGrade.NA),
      grades.responses.map { it.arguments },
    )
    assertEquals(false, grades.invalidThenRepaired)
    assertEquals("PASSED", grades.final.status)
    assertEquals(emptyList(), grades.final.failedPredicates)
    assertEquals(
      listOf("search_recipes: completed(success)"),
      grades.responses.first().effect.policyOutcomes,
    )
  }

  @Test
  fun theBaselineNeverBuildsTheModelAdapterAndIsNotGradedPerResponse() = runTest {
    val factoryCalls = AtomicInteger()
    val baselineTask =
      task()
        .copy(
          baseline =
            BaselineSpec(
              planId = "week-1",
              tags = listOf(RecipeTags.VEGETARIAN),
              count = 2,
              servings = 2,
            )
        )
    val set =
      LiveRunner(
          tasks = listOf(baselineTask),
          model =
            ModelUnderTest(
              name = "qwen-test",
              adapterFactory = { _, _ ->
                factoryCalls.incrementAndGet()
                ScriptedModelAdapter(plannerSteps())
              },
            ),
          variant = Variant.BASELINE,
          repeats = 1,
        )
        .run()

    assertEquals(0, factoryCalls.get(), "the baseline talks to no model")
    assertNull(
      set.attempts.single().grades,
      "a scripted planner produces no model response, so there is nothing to grade",
    )
    assertEquals(DeterministicPlanner.BASELINE_IDENTITY, set.manifest.adapterIdentity)
    assertEquals("deterministic baseline", set.attempts.single().inferenceMode)
    assertEquals(AttemptStatus.PASSED, set.attempts.single().status, set.attempts.toString())
    val sampling = set.attempts.single().sampling
    assertEquals(
      RequestedSampling(),
      sampling.requested,
      "no request leaves the process, so none is recorded as requested",
    )
    assertEquals(
      mapOf(
        "temperature" to "not used (baseline)",
        "seed" to "not used (baseline)",
        "maxTokens" to "not used (baseline)",
      ),
      sampling.confirmed,
    )
    assertTrue("sampling: not used (baseline)" in set.attempts.single().labels)
  }
}
