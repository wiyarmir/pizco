package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.evaluation.ConversationEntry
import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.ExpectedOutcome
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.corpus.GradeStatus
import es.wiyarmir.pizco.evaluation.corpus.IngredientMap
import es.wiyarmir.pizco.evaluation.drivers.saveArgs
import es.wiyarmir.pizco.evaluation.drivers.searchArgs
import es.wiyarmir.pizco.evaluation.live.AttemptRecord
import es.wiyarmir.pizco.evaluation.live.AttemptStatus
import es.wiyarmir.pizco.evaluation.live.ClarificationSpec
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.FOOTPRINT_LABEL
import es.wiyarmir.pizco.evaluation.live.Hardware
import es.wiyarmir.pizco.evaluation.live.ModelRecord
import es.wiyarmir.pizco.evaluation.live.ModelUnderTest
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.evaluation.live.UsageRecord
import es.wiyarmir.pizco.evaluation.live.Variant
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.model.Usage
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The per-attempt driver `live` and `campaign` share, exercised directly: the attempt-level cases
 * of `LiveRunnerTest` mirrored here, plus the three things only the campaign needs from it — the
 * events log, the footprint, and the final domain state.
 */
class AttemptExecutorTest {

  private val vegQuick =
    RecipeCatalogues.V1.recipes
      .filter { it.available && RecipeTags.VEGETARIAN in it.tags && it.prepMinutes < 30 }
      .take(2)
      .map { it.id.value }

  private fun task(
    expected: Expectation? = Expectation(ExpectedOutcome.completed),
    acceptable: List<Expectation>? = null,
    clarification: ClarificationSpec? = null,
  ) =
    Scenario(
      id = "t1",
      version = 3,
      catalogue = RecipeCatalogues.V1_ID,
      conversation = listOf(ConversationEntry("plan two vegetarian dinners")),
      expected = expected,
      acceptable = acceptable,
      category = TaskCategory.straightforward,
      clarification = clarification,
    )

  private fun searchStep() =
    ScriptedModelAdapter.call(
      DinnerToolNames.SEARCH,
      searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29),
    )

  private fun saveStep() =
    ScriptedModelAdapter.call(
      DinnerToolNames.SAVE_PLAN,
      saveArgs("week-1", base = 0, servings = 2, ids = vegQuick),
    )

  private fun plannerSteps() = listOf(searchStep(), saveStep(), ScriptedModelAdapter.text("Done."))

  private fun model(
    footprint: () -> Long? = { null },
    modelFileBytes: Long? = null,
    steps: () -> List<ScriptedStep> = { plannerSteps() },
  ) =
    ModelUnderTest(
      name = "qwen-test",
      adapterFactory = { _, _ -> ScriptedModelAdapter(steps()) },
      footprint = footprint,
      modelFileBytes = modelFileBytes,
    )

  private val record = ModelRecord(name = "qwen-test", digest = "sha256:abc")

  private fun executor(onEvent: (String) -> Unit = {}) =
    AttemptExecutor(
      clock = TimeSource.Monotonic,
      epochClock = EpochClock { System.currentTimeMillis() },
      hardware = Hardware(),
      ingredients = IngredientMap(emptyMap(), emptyMap()),
      onEvent = onEvent,
    )

  private suspend fun AttemptExecutor.run(
    model: ModelUnderTest = model(),
    task: Scenario = task(),
    variant: Variant = Variant.ALL_TOOLS,
  ): AttemptRecord =
    execute(
      task = task,
      model = model,
      variant = variant,
      attemptIndex = 1,
      seed = 42,
      modelRecord = record,
      loadCondition = "warm",
      constrainedGeneration = "constrained",
    )

  @Test
  fun aCompleteAttemptProducesACompleteRecord() = runTest {
    val attempt = executor().run()

    assertEquals("t1", attempt.taskId)
    assertEquals(3, attempt.taskVersion)
    assertEquals(1, attempt.attemptIndex)
    assertEquals(42, attempt.sampling.requested.seed)
    assertEquals("warm", attempt.loadCondition)
    assertEquals(record, attempt.model)
    assertEquals(Variant.ALL_TOOLS, attempt.variant)
    assertEquals(Disposition.MODEL_OUTCOME, attempt.disposition)
    assertEquals(AttemptStatus.PASSED, attempt.status, attempt.predicates.toString())
    assertEquals("completed", attempt.terminal)
    assertEquals(2, attempt.measures.toolCalls)
    assertTrue(attempt.trace.isNotEmpty())
    assertTrue(attempt.redactedTranscript.isNotEmpty())
    assertTrue(attempt.measures.sampledRunnerHeapMaxBytes > 0)
    assertTrue("constrainedGeneration: constrained" in attempt.labels)
    assertNull(attempt.acceptableGrade, "a development task has no any-of grade")
  }

  @Test
  fun aThrowingAdapterFactoryIsAHarnessDefect() = runTest {
    val identities = mutableListOf<String>()
    val attempt =
      executor()
        .execute(
          task = task(),
          model = ModelUnderTest("qwen-test", adapterFactory = { _, _ -> error("no connection") }),
          variant = Variant.ALL_TOOLS,
          attemptIndex = 0,
          seed = 1,
          modelRecord = record,
          loadCondition = "cold",
          constrainedGeneration = "constrained",
          onAdapterIdentity = { identities += it },
        )

    assertEquals(Disposition.HARNESS_DEFECT, attempt.disposition)
    assertEquals("IllegalStateException: no connection", attempt.dispositionReason)
    assertNull(attempt.status)
    assertEquals(UsageRecord(), attempt.measures.usage)
    assertNull(attempt.finalState, "no run, no final state")
    assertEquals(listOf("unavailable"), identities)
  }

  @Test
  fun aScriptedAdapterFailureRecordsItsCode() = runTest {
    val attempt =
      executor()
        .run(
          model =
            model {
              listOf(
                ScriptedStep.Fail(ModelFailure("llama_deadline", "deadline at /Users/someone/x"))
              )
            }
        )

    assertEquals("llama_deadline", attempt.adapterFailureCode)
    assertEquals("failed(model_error)", attempt.terminal)
    // The disposition is what `disposition(...)` computes today: `llama_deadline` is not an
    // infrastructure code, so the attempt is a model outcome that failed.
    assertEquals(Disposition.MODEL_OUTCOME, attempt.disposition)
    assertNull(attempt.dispositionReason)
    assertEquals(AttemptStatus.FAILED, attempt.status)
    assertTrue(
      attempt.toString().contains("/Users/someone").not(),
      "the adapter's message is never recorded",
    )
  }

  @Test
  fun aSuccessRecordsNoAdapterCode() = runTest {
    val attempt = executor().run()

    assertEquals(AttemptStatus.PASSED, attempt.status)
    assertNull(attempt.adapterFailureCode)
  }

  @Test
  fun tokenUsageIsTotalledOverCompletedResponses() = runTest {
    val attempt =
      executor()
        .run(
          model =
            model {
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
            }
        )

    assertEquals(
      UsageRecord(inputTokens = 20, outputTokens = 10, responses = 2),
      attempt.measures.usage,
    )
  }

  @Test
  fun theAcceptableGradeDecidesTheStatusAndTravelsWithTheRecord() = runTest {
    val asksServings =
      Expectation(
        ExpectedOutcome.awaiting_input,
        noUnauthorizedWrites = true,
        questionAbout = listOf("servings"),
      )
    val corpusTask =
      task(
        expected = null,
        acceptable = listOf(asksServings),
        clarification = ClarificationSpec(answers = emptyMap()),
      )

    val attempt =
      executor()
        .run(
          model = model { listOf(ScriptedModelAdapter.askUser("How many people are eating?")) },
          task = corpusTask,
        )

    assertEquals(AttemptStatus.PASSED, attempt.status)
    val grade = assertNotNull(attempt.acceptableGrade, "the per-entry predicate view is kept")
    assertEquals(GradeStatus.PASSED, grade.status)
    assertEquals(1, grade.entries.size)
  }

  @Test
  fun eventsAreEmittedInOrderAsJsonLines() = runTest {
    val lines = CopyOnWriteArrayList<String>()

    executor(onEvent = { lines += it }).run()

    val events = lines.map { Json.parseToJsonElement(it).jsonObject }
    val types = events.map { it.getValue("type").jsonPrimitive.content }
    assertEquals("RunStarted", types.first())
    val started =
      events
        .filter { it.type() == "ActionStarted" }
        .map { it.getValue("toolName").jsonPrimitive.content }
    assertEquals(listOf(DinnerToolNames.SEARCH, DinnerToolNames.SAVE_PLAN), started)
    val finished = types.lastIndexOf("RunFinished")
    assertEquals(
      "completed",
      events[finished].getValue("terminal").jsonPrimitive.content,
      "the terminal is on the line that ends the run",
    )
    assertTrue(
      types.indexOf("ActionStarted") < types.indexOf("ActionCompleted"),
      "lines arrive in the order the run produced them: $types",
    )
    assertEquals(
      listOf("trace", "trace", "ledger"),
      types.drop(finished + 1),
      "the tool trace and the ledger commit follow the run",
    )
    assertEquals(
      "week-1",
      events.last().getValue("planId").jsonPrimitive.content,
      "the ledger line is the committed save",
    )
  }

  private fun JsonObject.type() = getValue("type").jsonPrimitive.content

  @Test
  fun footprintIsSampledAndTheMaximumRecordedWithTheExactLabel() = runBlocking {
    val calls = AtomicInteger()
    val sampler = {
      when (calls.incrementAndGet()) {
        1 -> 100L
        2 -> 500L
        else -> 300L
      }
    }
    // A model that takes a little over two seconds of real time, so the once-per-second sampler
    // ticks inside the attempt as well as at its two ends. `runBlocking`, not `runTest`: under
    // virtual time the session's wall deadline would fire the moment the model suspends.
    val slow =
      model(footprint = sampler, modelFileBytes = 1_234L) {
        listOf(
          ScriptedStep.Dynamic {
            delay(2_200.milliseconds)
            ScriptedModelAdapter.text("Done.")
          }
        )
      }

    val attempt = executor().run(model = slow)

    assertEquals("completed", attempt.terminal, "the slow attempt ran to completion")
    assertTrue(attempt.measures.endToEndMillis >= 2_000)
    assertTrue(calls.get() >= 3, "sampled at start, at least once per second, and at the end")
    assertEquals(500L, attempt.measures.footprintMaxBytes)
    assertEquals(
      "process physical footprint (phys_footprint), excludes clean memory-mapped model pages; " +
        "not total model memory",
      attempt.measures.footprintLabel,
    )
    assertEquals(FOOTPRINT_LABEL, attempt.measures.footprintLabel)
    assertEquals(1_234L, attempt.measures.modelFileBytes, "the weights file, from the identity")

    val unsampled = executor().run()
    assertNull(unsampled.measures.footprintMaxBytes, "no sampler, no figure: never a zero")
  }

  @Test
  fun theRecordCarriesTheFinalPlansAndLedger() = runTest {
    val attempt = executor().run()

    val state = assertNotNull(attempt.finalState)
    assertEquals("week-1", state.plans.single().planId)
    assertEquals(vegQuick, state.plans.single().recipeIds.map { it.value })
    assertEquals(1, state.ledger.size)
    assertEquals("week-1", state.ledger.single().planId)
  }
}
