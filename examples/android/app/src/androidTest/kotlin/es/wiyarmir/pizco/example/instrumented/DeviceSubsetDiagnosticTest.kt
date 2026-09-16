package es.wiyarmir.pizco.example.instrumented

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.example.config.AdapterConfig
import es.wiyarmir.pizco.example.config.AdapterFactory
import es.wiyarmir.pizco.example.config.AdapterHandle
import es.wiyarmir.pizco.example.device.AttemptMode
import es.wiyarmir.pizco.example.device.AttemptOutcome
import es.wiyarmir.pizco.example.device.CloseCycle
import es.wiyarmir.pizco.example.device.Measure
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelIdentity
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.model.llama.ArgumentGrade
import es.wiyarmir.pizco.model.llama.EnvelopeGrade
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The regression for R-204: **a wrong answer produces a complete, honest record set, and the suite
 * still passes.**
 *
 * It runs the very same [DeviceSubset] machinery the embedded subset runs — the same attempt loop,
 * the same grading, the same record writing and the same gate — over the app's own scripted
 * adapter, which answers `straightforward-add` **wrongly on purpose** (one milk where the scenario
 * asks for two) and `ambiguous-quantity` correctly. It needs no model and no phone, so it runs on
 * the managed emulator in `examples/android/build.sh` on every build.
 *
 * What it asserts is what the finding was about: every attempt has a record; the wrong one is
 * `failed` with the predicate it missed named; the right one is `passed`; nothing is a *harness*
 * failure, so the suite passes; and the per-response grades are the model's own facts — a valid
 * envelope with valid arguments even in the attempt whose answer was wrong — never a restatement of
 * the attempt's outcome.
 */
@RunWith(AndroidJUnit4::class)
class DeviceSubsetDiagnosticTest {

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val testContext = InstrumentationRegistry.getInstrumentation().context

  @Test
  fun aWrongAnswerIsRecordedAndReportedAndDoesNotFailTheHarness() =
    runBlocking<Unit> {
      val attemptsDir =
        File(context.cacheDir, "diagnostic-attempts").apply {
          deleteRecursively()
          mkdirs()
        }
      val scenarios =
        loadScenarios(testContext).filter { it.id in setOf(WRONG_SCENARIO, RIGHT_SCENARIO) }
      assertEquals(2, scenarios.size, "the two scripted scenarios must both be packaged")

      val subset =
        DeviceSubset(
          context = context,
          attemptsDir = attemptsDir,
          schema = deviceAttemptSchema(testContext),
          binding = ScriptedBinding(),
          scenarios = scenarios,
          modes = listOf(AttemptMode.CONSTRAINED),
          repeats = 1,
        )

      val report = subset.run()
      println(report.summary(attemptsDir))

      assertEquals(
        emptyList(),
        report.harnessFailures,
        "a wrong model answer is not a harness failure; only these fail the suite",
      )
      assertEquals(2, report.records.size, "every attempt writes a record, right or wrong")
      assertEquals(
        scenarios.map { "${it.id}-constrained-1.json" }.sorted(),
        attemptsDir.listFiles().orEmpty().map { it.name }.sorted(),
        "the records are on disk, not only in memory",
      )

      val wrong = assertNotNull(report.records.firstOrNull { it.scenario == WRONG_SCENARIO })
      assertEquals(AttemptOutcome.FAILED, wrong.outcome)
      assertEquals(emptyList(), wrong.harnessFailures)
      assertTrue(
        wrong.failures.any { it.contains("present 2 × milk") },
        "the failed predicate is named in the record: ${wrong.failures}",
      )
      assertEquals(
        listOf("present 2 × milk"),
        wrong.grades.final.failedPredicates,
        "the grades name the predicate the model missed, and only it",
      )
      assertEquals(
        listOf(EnvelopeGrade.VALID, EnvelopeGrade.VALID),
        wrong.grades.responses.map { it.envelope },
        "both envelopes were well formed; a wrong quantity is not a malformed envelope",
      )
      assertEquals(
        listOf(ArgumentGrade.VALID, ArgumentGrade.NA),
        wrong.grades.responses.map { it.arguments },
        "the arguments validated; the second response called no tool",
      )
      assertEquals(
        listOf("add_item: completed(success)"),
        wrong.grades.responses.first().effect.policyOutcomes,
      )
      assertContains(
        wrong.grades.responses.first().effect.predicateRefs,
        "ledgerLength",
        "a response that dispatched an action points at the attempt's predicates by name",
      )

      val right = assertNotNull(report.records.firstOrNull { it.scenario == RIGHT_SCENARIO })
      assertEquals(AttemptOutcome.PASSED, right.outcome)
      assertEquals(emptyList(), right.failures)
      assertEquals(
        listOf(EnvelopeGrade.VALID),
        right.grades.responses.map { it.envelope },
        "an ask_user answer is a valid envelope, not an unevaluated one",
      )
      attemptsDir.deleteRecursively()
    }

  private companion object {
    const val WRONG_SCENARIO = "straightforward-add"
    const val RIGHT_SCENARIO = "ambiguous-quantity"
  }
}

/**
 * [DeviceSubset.EngineBinding] over the scripted adapter: no engine, no native loop, and therefore
 * no §6.4 figures at all — a harness that measured nothing would be the wrong kind of silence, so
 * this one states nothing rather than inventing it.
 */
private class ScriptedBinding : DeviceSubset.EngineBinding {
  override val backend: String = "scripted"

  override fun configFor(mode: AttemptMode): AdapterConfig = AdapterConfig.None

  override fun factory(mode: AttemptMode, onModelEvent: (ModelEvent) -> Unit): AdapterFactory =
    AdapterFactory {
      AdapterHandle(MeasuringAdapter(DiagnosticAdapter(), onModelEvent)) {}
    }

  override fun startAttempt(scope: CoroutineScope) = Unit

  override fun snapshot(): DeviceSubset.GenerationSnapshot = DeviceSubset.GenerationSnapshot()

  override suspend fun awaitFirstToken(ordinal: Int, timeoutMillis: Long): Boolean = false

  override fun lastGenerationCancelled(): Boolean? = null

  override suspend fun finishAttempt(): List<String> = emptyList()

  override fun measures(
    generation: DeviceSubset.GenerationSnapshot,
    freshProcess: Boolean,
  ): List<Measure> = emptyList()

  override suspend fun loadCloseCycles(): List<CloseCycle>? = null
}

/**
 * Answers the two scripted scenarios from the prompt alone, so one adapter serves every attempt:
 * `straightforward-add` gets **one** milk where the scenario asks for two — a wrong answer, on
 * purpose — and `ambiguous-quantity` gets the `ask_user` the scenario expects.
 */
private class DiagnosticAdapter : ModelAdapter {
  override val identity: ModelIdentity = ModelIdentity("scripted:device-diagnostic")
  override val capabilities: ModelCapabilities =
    ModelCapabilities(structuredActions = true, streaming = true)

  override fun generate(request: ModelRequest): Flow<ModelEvent> = flow {
    val asked = request.messages.joinToString(" ") { message -> message.toString() }
    val alreadyAdded = asked.contains("add_item")
    val response =
      when {
        asked.contains("apples", ignoreCase = true) ->
          ModelResponse("How many apples would you like?", finishReason = FinishReason.ASK_USER)
        alreadyAdded -> ModelResponse("Added.", finishReason = FinishReason.STOP)
        else ->
          ModelResponse(
            "",
            actions =
              listOf(
                ActionRequest(
                  ActionId("act-diagnostic-1"),
                  "add_item",
                  buildJsonObject {
                    put("name", JsonPrimitive("milk"))
                    // Deliberately wrong: the scenario's predicate asks for two.
                    put("quantity", JsonPrimitive(1))
                    put("request_id", JsonPrimitive("diagnostic-milk"))
                  },
                )
              ),
            finishReason = FinishReason.TOOL_CALLS,
          )
      }
    emit(ModelEvent.Complete(response))
  }
}
