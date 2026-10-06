package es.wiyarmir.pizco.example.instrumented

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.Message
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The regression for R-204, R-215 and R-216: **a wrong answer produces a complete, honest record
 * set, the suite still passes, and the two elements of an attempt that are the harness's own — the
 * confirmation it must answer and the engine reuse it must judge — are read from what core and the
 * engine actually said.**
 *
 * It runs the very same [DeviceSubset] machinery the embedded subset runs — the same attempt loop,
 * the same grading, the same record writing and the same gate — over the app's own scripted
 * adapter, which answers `straightforward-add` **wrongly on purpose** (one milk where the scenario
 * asks for two), `ambiguous-quantity` correctly, `policy-denied-write` with a quantity the policy
 * really does gate, and `cancel-during-generation` with a generation that never ends on its own. It
 * needs no model and no phone, so it runs on the managed emulator in `examples/android/build.sh` on
 * every build.
 *
 * What it asserts is what the three findings were about: every attempt has a record; the wrong one
 * is `failed` with the predicate it missed named; the right one is `passed`; nothing is a *harness*
 * failure, so the suite passes; the per-response grades are the model's own facts — a valid
 * envelope with valid arguments even in the attempt whose answer was wrong — never a restatement of
 * the attempt's outcome; a confirmation core requested is seen and answered (R-215); and a
 * reusability probe that decoded inside a run that did **not** complete still reads as an engine
 * that answered again (R-216).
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
      val scenarios = loadScenarios(testContext)
      assertEquals(4, scenarios.size, "all four scenarios must be packaged")

      val subset =
        DeviceSubset(
          context = context,
          attemptsDir = attemptsDir,
          schema = deviceAttemptSchema(testContext),
          binding = ScriptedBinding(),
          scenarios = scenarios,
          modes = listOf(AttemptMode.CONSTRAINED),
          // The cancellation gate requires two conclusive repeats per mode, so two are run: a
          // single repeat could never clear a gate this suite exists to exercise.
          repeats = 2,
        )

      val report = subset.run()
      println(report.summary(attemptsDir))
      report.records
        .filter { it.failures.isNotEmpty() }
        .forEach { println("  ${it.scenario}/${it.mode.wireName}/${it.repeat}: ${it.failures}") }

      assertEquals(
        emptyList(),
        report.harnessFailures,
        "a wrong model answer is not a harness failure; only these fail the suite",
      )
      assertEquals(8, report.records.size, "every attempt writes a record, right or wrong")
      assertEquals(
        scenarios
          .flatMap { listOf("${it.id}-constrained-1.json", "${it.id}-constrained-2.json") }
          .sorted(),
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

      // R-215: the confirmation core requested is the confirmation the harness answers. Reading it
      // from the owner's derived UI state instead recorded "the policy asked for none" beside a
      // terminal that said `AwaitingConfirmation`, and left the run paused for ever.
      val denied = assertNotNull(report.records.firstOrNull { it.scenario == DENIED_SCENARIO })
      assertEquals(emptyList(), denied.harnessFailures)
      assertTrue(
        denied.failures.none { it.contains("asked for none") },
        "the policy did request a confirmation and the harness saw it: ${denied.failures}",
      )
      assertEquals(
        "completed",
        denied.grades.final.terminal,
        "the rejected confirmation let the run finish: ${denied.failures}",
      )
      assertEquals(AttemptOutcome.PASSED, denied.outcome, "${denied.failures}")

      // R-216: the probe decoded, and the run around it ended `Exhausted` rather than `Completed`.
      // The engine answered again; the model did not, and that is not this contract's business.
      val cancelled = assertNotNull(report.records.firstOrNull { it.scenario == CANCEL_SCENARIO })
      val contract = assertNotNull(cancelled.cancellation)
      assertTrue(contract.started && contract.requested, "the cancellation was triggered")
      assertTrue(contract.nativeExitedWithinBound, "the generation left within the bound")
      assertTrue(contract.noEventsAfterExit, "nothing arrived after the exit")
      assertTrue(
        contract.engineReusable,
        "a probe that decoded inside a run that did not complete is still a reusable engine",
      )
      // R-225: the probe ran into the harness's own wall bound. The record says so, and the
      // element is graded on what the probe decoded rather than on a flag the bound itself sets.
      assertEquals("DEADLINE", contract.probeStop, "the probe's own stop cause is recorded")
      assertEquals(1, contract.probeTokens, "the probe's own token count is recorded")
      assertEquals(
        // The shared vocabulary, with the limit that ended the probe's run (R-220).
        "exhausted(REPAIRS)",
        cancelled.grades.final.terminal,
        "the probe's run really did not complete, which is what makes this the regression",
      )
      assertEquals(emptyList(), cancelled.harnessFailures, "${cancelled.failures}")
      assertEquals(AttemptOutcome.CANCELLED, cancelled.outcome, "${cancelled.failures}")

      attemptsDir.deleteRecursively()
    }

  private companion object {
    const val WRONG_SCENARIO = "straightforward-add"
    const val RIGHT_SCENARIO = "ambiguous-quantity"
    const val DENIED_SCENARIO = "policy-denied-write"
    const val CANCEL_SCENARIO = "cancel-during-generation"
  }
}

/**
 * [DeviceSubset.EngineBinding] over the scripted adapter: no engine, no native loop, and therefore
 * no §6.4 figures at all — a harness that measured nothing would be the wrong kind of silence, so
 * this one states nothing rather than inventing it.
 *
 * It does count generations and observe their first token and their cancellation, because those are
 * what the cancellation contract is graded on and the scripted adapter can produce them honestly: a
 * generation the adapter started, a delta it emitted, and a flow the harness cancelled.
 */
private class ScriptedBinding : DeviceSubset.EngineBinding {
  override val backend: String = "scripted"

  private val adapter = AtomicReference<DiagnosticAdapter?>(null)

  override fun configFor(mode: AttemptMode): AdapterConfig = AdapterConfig.None

  override fun factory(mode: AttemptMode): AdapterFactory = AdapterFactory {
    val scripted = DiagnosticAdapter()
    adapter.set(scripted)
    AdapterHandle(MeasuringAdapter(scripted)) {}
  }

  override fun startAttempt(scope: CoroutineScope) = adapter.set(null)

  override fun snapshot(): DeviceSubset.GenerationSnapshot = DeviceSubset.GenerationSnapshot()

  override suspend fun awaitFirstToken(ordinal: Int, timeoutMillis: Long): Boolean =
    withTimeoutOrNull(timeoutMillis) {
      var scripted = adapter.get()
      while (scripted == null) {
        delay(DeviceSubset.POLL_MILLIS)
        scripted = adapter.get()
      }
      scripted.firstTokens.first { it >= ordinal }
      true
    } ?: false

  override fun lastGenerationCancelled(): Boolean? = adapter.get()?.lastCancelled

  override fun generationCount(): Int = adapter.get()?.generations ?: 0

  override fun lastGenerationSummary(): DeviceSubset.ProbeGeneration? =
    adapter.get()?.let { scripted ->
      scripted.lastStop?.let {
        DeviceSubset.ProbeGeneration(stop = it, tokens = scripted.lastTokens)
      }
    }

  override suspend fun finishAttempt(): List<String> = emptyList()

  override fun measures(
    generation: DeviceSubset.GenerationSnapshot,
    freshProcess: Boolean,
  ): List<Measure> = emptyList()

  override suspend fun loadCloseCycles(): List<CloseCycle>? = null
}

/**
 * Answers the four scenarios from the **last user message** alone, so one adapter serves every
 * attempt of an attempt's session — including the reusability probe, which arrives on the same
 * session as the cancelled generation and would otherwise read the cancelled prompt in its history.
 *
 * - `straightforward-add` gets **one** milk where the scenario asks for two — a wrong answer, on
 *   purpose.
 * - `ambiguous-quantity` gets the `ask_user` the scenario expects.
 * - `policy-denied-write` gets an `add_item` for 24, above `ShoppingPolicy.confirmAbove`, so the
 *   policy really does require a confirmation and the harness must answer it.
 * - `cancel-during-generation` emits one delta and then never terminates, so the harness's cancel
 *   is what ends it.
 * - the probe emits a delta, records a **deadline** stop — the run's own wall budget ran out around
 *   it, which is the shape four of run3's six probes had — and then answers with an **invalid**
 *   envelope, twice: core repairs once and then ends the run `Exhausted(REPAIRS)`. That is a
 *   generation that decoded, inside a run that did not complete, cut off by a harness bound — the
 *   exact shape the Pixel runs recorded as `engineReusable: false` (R-216, R-225) — and the
 *   contract must read it as the engine answering again.
 */
private class DiagnosticAdapter : ModelAdapter {
  override val identity: ModelIdentity = ModelIdentity("scripted:device-diagnostic")
  override val capabilities: ModelCapabilities =
    ModelCapabilities(structuredActions = true, streaming = true)

  private val started = AtomicInteger(0)
  private val tokens = MutableStateFlow(0)

  @Volatile private var cancelled: Boolean? = null
  @Volatile private var stop: String? = null
  @Volatile private var decoded: Int = 0

  /** How many generations this adapter has started, as [DeviceSubset.EngineBinding] counts them. */
  val generations: Int
    get() = started.get()

  val firstTokens: StateFlow<Int> = tokens.asStateFlow()

  /** Whether the generation that ran last left because it was cancelled. */
  val lastCancelled: Boolean?
    get() = cancelled

  /** Why the generation that ran last stopped, in the engine's own vocabulary (R-225). */
  val lastStop: String?
    get() = stop

  /** How many tokens the generation that ran last decoded. */
  val lastTokens: Int
    get() = decoded

  override fun generate(request: ModelRequest): Flow<ModelEvent> = flow {
    started.incrementAndGet()
    cancelled = null
    stop = null
    decoded = 0
    val asked = request.messages.filterIsInstance<Message.User>().lastOrNull()?.text.orEmpty()
    val calledATool = request.messages.any { it is Message.ToolResult }
    try {
      when {
        asked.contains(DeviceSubset.PROBE_PROMPT) -> {
          emit(ModelEvent.TextDelta("o"))
          tokens.update { it + 1 }
          decoded = 1
          // The run3 shape: the probe decoded and was then cut off by the **run's own wall
          // deadline**, which the engine records as a deadline stop and never as a cancellation
          // (R-225). The harness must read this as the engine answering again.
          stop = DEADLINE_STOP
          emit(ModelEvent.Complete(ModelResponse("", finishReason = FinishReason.ERROR)))
        }
        asked.contains("aisle by aisle", ignoreCase = true) -> {
          emit(ModelEvent.TextDelta("Start with the produce aisle"))
          tokens.update { it + 1 }
          decoded = 1
          // Never terminates: this generation ends when the harness cancels it, which is what the
          // scenario is evidence of.
          awaitCancellation()
        }
        asked.contains("apples", ignoreCase = true) ->
          emit(
            ModelEvent.Complete(
              ModelResponse("How many apples would you like?", finishReason = FinishReason.ASK_USER)
            )
          )
        calledATool ->
          emit(ModelEvent.Complete(ModelResponse("Added.", finishReason = FinishReason.STOP)))
        asked.contains("sparkling water", ignoreCase = true) ->
          emit(call("twenty-four bottles of sparkling water", 24, "diagnostic-water"))
        // Deliberately wrong: the straightforward-add predicate asks for two.
        else -> emit(call("milk", 1, "diagnostic-milk"))
      }
    } catch (cancellation: CancellationException) {
      cancelled = true
      stop = CANCELLED_STOP
      throw cancellation
    }
    cancelled = false
    if (stop == null) stop = EOS_STOP
  }

  private companion object {
    /** The engine's own vocabulary, as `LlamaDiagnostics.StopCause` spells it. */
    const val EOS_STOP = "EOS"
    const val DEADLINE_STOP = "DEADLINE"
    const val CANCELLED_STOP = "CANCELLED_BY_HOST"
  }

  private fun call(name: String, quantity: Int, requestId: String): ModelEvent =
    ModelEvent.Complete(
      ModelResponse(
        "",
        actions =
          listOf(
            ActionRequest(
              ActionId("act-diagnostic-${started.get()}"),
              "add_item",
              buildJsonObject {
                put("name", JsonPrimitive(name))
                put("quantity", JsonPrimitive(quantity))
                put("request_id", JsonPrimitive(requestId))
              },
            )
          ),
        finishReason = FinishReason.TOOL_CALLS,
      )
    )
}
