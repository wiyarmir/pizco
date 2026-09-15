package es.wiyarmir.pizco.example.instrumented

import android.os.Build
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import es.wiyarmir.pizco.example.BuildConfig
import es.wiyarmir.pizco.example.config.AdapterConfig
import es.wiyarmir.pizco.example.config.AdapterFactory
import es.wiyarmir.pizco.example.config.AdapterHandle
import es.wiyarmir.pizco.example.device.ArgumentGrade
import es.wiyarmir.pizco.example.device.AttemptGrades
import es.wiyarmir.pizco.example.device.AttemptMode
import es.wiyarmir.pizco.example.device.AttemptOutcome
import es.wiyarmir.pizco.example.device.BuildConfiguration
import es.wiyarmir.pizco.example.device.CancellationContract
import es.wiyarmir.pizco.example.device.CancellationTrigger
import es.wiyarmir.pizco.example.device.ConfirmationAnswer
import es.wiyarmir.pizco.example.device.DeviceAttempt
import es.wiyarmir.pizco.example.device.DeviceIdentity
import es.wiyarmir.pizco.example.device.DeviceScenario
import es.wiyarmir.pizco.example.device.EnvelopeGrade
import es.wiyarmir.pizco.example.device.ExpectedOutcome
import es.wiyarmir.pizco.example.device.JsonSchemaCheck
import es.wiyarmir.pizco.example.device.Measure
import es.wiyarmir.pizco.example.device.MeasureTerm
import es.wiyarmir.pizco.example.device.MeasureUnit
import es.wiyarmir.pizco.example.device.StorePredicates
import es.wiyarmir.pizco.example.domain.Item
import es.wiyarmir.pizco.example.session.OperationStart
import es.wiyarmir.pizco.example.session.Phase
import es.wiyarmir.pizco.example.session.SessionOwner
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelIdentity
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.llama.LlamaConfig
import es.wiyarmir.pizco.model.llama.LlamaEngine
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.fail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.jsonObject
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The embedded device subset (design §6.3): the same app, the same ViewModel and the same durable
 * repository, over an embedded llama.cpp engine loading the pinned GGUF from the app's own files
 * directory.
 *
 * It is configured by **instrumentation arguments**, never by `BuildConfig` and never by the app's
 * settings (R-136): `pizcoEmbeddedModel` is the path to the model on the device, and the optional
 * `pizcoEmbeddedMode` and `pizcoScenarios` narrow the matrix for a diagnostic run. With no model
 * argument every case here is **skipped** through `Assume`, with the reason printed — never
 * silently passed. That is what the managed-emulator run does: the emulator has no model, and an
 * arm64 emulator is not where this evidence is produced.
 *
 * The matrix is 2 modes × 3 repeats per scenario, mode order alternating per repeat, each attempt
 * starting from a fresh storage namespace and a freshly loaded engine, and each attempt writing one
 * `DeviceAttempt` record — validated against the shared schema before it is written — into
 * `filesDir/attempts/`. `examples/android/device.sh` pulls them.
 */
@RunWith(AndroidJUnit4::class)
class EmbeddedLiveTest {

  private lateinit var modelPath: String
  private lateinit var scenarios: List<DeviceScenario>
  private lateinit var modes: List<AttemptMode>
  private lateinit var attemptsDir: File

  /** The app under test: its files and cache directories are where the app's own state lives. */
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  /**
   * The instrumentation APK, which is where the scenario assets are packaged: the Gradle copy task
   * adds them to the *androidTest* source set, so `targetContext.assets` would not find them.
   */
  private val testContext = InstrumentationRegistry.getInstrumentation().context

  private val schema by lazy {
    DeviceAttempt.JSON.parseToJsonElement(
        testContext.assets.open("device-scenarios/device-attempt.schema.json").use {
          it.readBytes().decodeToString()
        }
      )
      .jsonObject
  }

  @Before
  fun requireAModelOnTheDevice() {
    val arguments: Bundle = InstrumentationRegistry.getArguments()
    val path = arguments.getString(ARG_MODEL)?.takeIf { it.isNotBlank() }
    val reason =
      "the embedded subset needs the instrumentation argument $ARG_MODEL naming a GGUF on the " +
        "device (examples/android/device.sh pushes it and passes -P$ARG_MODEL); got $path"
    if (path == null || !File(path).isFile) {
      println("SKIPPED EmbeddedLiveTest: $reason")
    }
    Assume.assumeTrue(reason, path != null && File(path).isFile)
    modelPath = checkNotNull(path)

    val onlyMode = arguments.getString(ARG_MODE)?.takeIf { it.isNotBlank() }
    modes =
      AttemptMode.entries
        .filter { onlyMode == null || it.wireName.equals(onlyMode, true) }
        .also { check(it.isNotEmpty()) { "$ARG_MODE=$onlyMode names no mode" } }
    val onlyScenarios =
      arguments.getString(ARG_SCENARIOS)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
    scenarios =
      loadScenarios()
        .filter { onlyScenarios == null || it.id in onlyScenarios }
        .also { check(it.isNotEmpty()) { "$ARG_SCENARIOS=$onlyScenarios names no scenario" } }

    attemptsDir = File(context.filesDir, "attempts").apply { mkdirs() }
    println(
      "embedded subset: ${Build.MODEL} Android ${Build.VERSION.RELEASE} " +
        "${Build.SUPPORTED_ABIS[0]} build=${BUILD_CONFIGURATION.name.lowercase()} model=$modelPath"
    )
  }

  @Test
  fun theEmbeddedDeviceSubset() = runBlocking {
    val failures = mutableListOf<String>()
    val warmedUp = mutableSetOf<AttemptMode>()
    for (repeat in 1..REPEATS) {
      // Alternating mode order per repeat (design §6.1, §6.3): the order is part of the design, so
      // it is derived from the repeat index rather than left to the list's declaration order.
      val order = if (repeat % 2 == 1) modes else modes.reversed()
      for (mode in order) {
        val warmUp = warmedUp.add(mode)
        for (scenario in scenarios) {
          val record = runAttempt(scenario, mode, repeat, warmUp)
          write(record)
          if (record.outcome == AttemptOutcome.FAILED) {
            failures += "${scenario.id}/${mode.wireName}/$repeat: ${record.failures}"
          }
        }
      }
    }
    println("embedded subset: ${attemptsDir.listFiles()?.size ?: 0} records under $attemptsDir")
    if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
  }

  // -- One attempt -------------------------------------------------------------------------------

  private suspend fun runAttempt(
    scenario: DeviceScenario,
    mode: AttemptMode,
    repeat: Int,
    warmUp: Boolean,
  ): DeviceAttempt {
    val namespace =
      File(context.cacheDir, "embedded/${scenario.id}-${mode.wireName}-$repeat").apply {
        deleteRecursively()
        mkdirs()
      }
    val baselineRss = Vm.rssBytes()
    val sampler = PssSampler(context)
    val loadMillis = AtomicLong(-1)
    val engine = AtomicReference<LlamaEngine?>(null)
    val measured = AtomicReference<MeasuringAdapter?>(null)
    val failures = mutableListOf<String>()

    val factory = AdapterFactory { config ->
      val llama = config as AdapterConfig.Llama
      val started = System.nanoTime()
      val loaded = LlamaEngine.load(LlamaConfig(modelPath = llama.modelPath))
      loadMillis.set((System.nanoTime() - started) / 1_000_000)
      engine.set(loaded)
      val adapter = MeasuringAdapter(loaded.adapter(llama.constrained))
      measured.set(adapter)
      AdapterHandle(adapter) {
        loaded.close()
        engine.set(null)
      }
    }

    return coroutineScopeOf { scope ->
      sampler.start(scope)
      val owner =
        SessionOwner(
          SessionOwner.Deps(
            storeDir = namespace,
            adapterConfig =
              AdapterConfig.Llama(modelPath, constrained = mode == AttemptMode.CONSTRAINED),
            adapterFactory = factory,
            sessionId = "device-${scenario.id}",
          )
        )
      try {
        val cancellation =
          if (scenario.cancellation != null) runCancellation(owner, scenario, failures) else null
        if (scenario.cancellation == null) runPrompt(owner, scenario, failures)

        val effect = gradeStore(owner, scenario.store, failures)
        val outcome =
          when {
            cancellation != null && cancellation.inconclusive -> AttemptOutcome.INCONCLUSIVE
            failures.isNotEmpty() -> AttemptOutcome.FAILED
            scenario.expectedOutcome == ExpectedOutcome.CANCELLED -> AttemptOutcome.CANCELLED
            else -> AttemptOutcome.PASSED
          }
        val adapter = measured.get()
        val highWater = Vm.highWaterBytes()
        owner.onCleared()
        awaitEngineClosed(engine)
        sampler.stop()

        DeviceAttempt(
          format = DeviceAttempt.FORMAT,
          scenario = scenario.id,
          mode = mode,
          repeat = repeat,
          warmUp = warmUp,
          outcome = outcome,
          grades = gradeResponses(owner, effect),
          cancellation = cancellation?.contract,
          device =
            DeviceIdentity(
              model = Build.MODEL,
              os = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
              backend = "cpu",
              build = BUILD_CONFIGURATION,
            ),
          measures =
            measures(
              loadMillis = loadMillis.get(),
              warmUp = warmUp,
              adapter = adapter,
              baselineRss = baselineRss,
              highWater = highWater,
              pssMax = sampler.maxBytes,
            ),
          failures = failures.toList(),
        )
      } finally {
        sampler.stop()
        namespace.deleteRecursively()
      }
    }
  }

  /** Sends the prompt, answers any confirmation the scenario declares, and grades the outcome. */
  private suspend fun runPrompt(
    owner: SessionOwner,
    scenario: DeviceScenario,
    failures: MutableList<String>,
  ) {
    assertEquals(OperationStart.Started, owner.send(scenario.prompt), "the owner refused the send")
    awaitIdle(owner) ?: failures.add("the run did not finish within ${ATTEMPT_MILLIS}ms")

    val pending = owner.state.value.phase as? Phase.AwaitingConfirmation
    when (scenario.confirmation) {
      null ->
        if (pending != null) {
          failures += "the policy asked for a confirmation this scenario does not declare"
          owner.resume(ConfirmationDecision.Reject(pending.actionKey, "not part of this scenario"))
          awaitIdle(owner)
        }
      ConfirmationAnswer.APPROVE,
      ConfirmationAnswer.REJECT -> {
        if (pending == null) {
          failures += "the scenario expects a confirmation and the policy asked for none"
        } else {
          val decision =
            if (scenario.confirmation == ConfirmationAnswer.APPROVE)
              ConfirmationDecision.Approve(pending.actionKey)
            else ConfirmationDecision.Reject(pending.actionKey, "denied by the device subset")
          assertEquals(OperationStart.Started, owner.resume(decision))
          awaitIdle(owner) ?: failures.add("the resumed run did not finish")
        }
      }
    }

    val finished = owner.recentEvents().filterIsInstance<RunEvent.RunFinished>().lastOrNull()
    val actual = finished?.result
    val matches =
      when (scenario.expectedOutcome) {
        ExpectedOutcome.COMPLETED -> actual is RunResult.Completed
        ExpectedOutcome.AWAITING_INPUT -> actual is RunResult.AwaitingInput
        ExpectedOutcome.CANCELLED -> false
      }
    if (!matches) failures += "expected ${scenario.expectedOutcome}, the run ended $actual"
  }

  /**
   * The cancellation contract of design §6.3, graded element by element rather than as an outcome:
   * generation started, cancellation was requested, the native loop exited within the scenario's
   * bound, nothing arrived after the exit, and the engine is still usable.
   *
   * The loop's exit is observable precisely because `LlamaAdapter` awaits it under `NonCancellable`
   * before its flow completes: when the owner's operation slot empties, the native context is free.
   */
  private suspend fun runCancellation(
    owner: SessionOwner,
    scenario: DeviceScenario,
    failures: MutableList<String>,
  ): CancellationOutcome {
    val trigger = checkNotNull(scenario.cancellation)
    check(trigger.trigger == CancellationTrigger.AFTER_FIRST_NATIVE_TOKEN) {
      "unknown cancellation trigger ${trigger.trigger}"
    }
    assertEquals(OperationStart.Started, owner.send(scenario.prompt))

    // Real evidence that generation started, never a sleep: the first event the adapter produced.
    val started =
      withTimeoutOrNull(ATTEMPT_MILLIS) {
        while (
          owner.recentEvents().none { it is RunEvent.TextDelta || it is RunEvent.RunFinished }
        ) {
          delay(POLL_MILLIS)
        }
        owner.recentEvents().none { it is RunEvent.RunFinished }
      } ?: false

    if (!started) {
      // Either the run finished before anything could be cancelled, or nothing ever arrived.
      awaitIdle(owner)
      val completed = owner.recentEvents().any { it is RunEvent.RunFinished }
      if (!completed) failures += "the generation produced nothing within ${ATTEMPT_MILLIS}ms"
      return CancellationOutcome(
        contract =
          CancellationContract(
            started = false,
            requested = false,
            nativeExitedWithinBound = false,
            boundMillis = trigger.boundMillis,
            latencyMillis = null,
            noEventsAfterExit = false,
            engineReusable = false,
          ),
        inconclusive = completed,
      )
    }

    val before = owner.recentEvents().size
    val requestedAt = System.nanoTime()
    owner.cancel()
    val exited = awaitIdle(owner) != null
    val latency = (System.nanoTime() - requestedAt) / 1_000_000
    val withinBound = exited && latency <= trigger.boundMillis
    if (!exited) failures += "the native loop did not exit within ${ATTEMPT_MILLIS}ms"
    else if (!withinBound)
      failures += "cancellation took ${latency}ms, past ${trigger.boundMillis}ms"

    delay(SETTLE_MILLIS)
    val quiet = owner.recentEvents().size == before && owner.list.ledger.isEmpty()
    if (!quiet) failures += "an event or effect arrived after the native loop exited"

    // Reusable: the same engine answers a following generation.
    val reusable =
      owner.send("Say ok.") == OperationStart.Started &&
        awaitIdle(owner) != null &&
        owner.recentEvents().filterIsInstance<RunEvent.RunFinished>().any {
          it.result is RunResult.Completed
        }
    if (!reusable) failures += "the engine did not answer a following generation"

    return CancellationOutcome(
      contract =
        CancellationContract(
          started = true,
          requested = true,
          nativeExitedWithinBound = withinBound,
          boundMillis = trigger.boundMillis,
          latencyMillis = latency,
          noEventsAfterExit = quiet,
          engineReusable = reusable,
        ),
      inconclusive = false,
    )
  }

  // -- Grading -----------------------------------------------------------------------------------

  /** The store predicates, as verdict lines; a failed one is also an attempt failure. */
  private fun gradeStore(
    owner: SessionOwner,
    predicates: StorePredicates,
    failures: MutableList<String>,
  ): List<String> = buildList {
    val items: List<Item> = owner.list.items.value
    predicates.itemsPresent.forEach { expected ->
      val held = items.any {
        it.name.equals(expected.name, true) && it.quantity == expected.quantity
      }
      add("present ${expected.quantity} × ${expected.name}: $held")
      if (!held) failures += "the repository does not hold ${expected.quantity} × ${expected.name}"
    }
    predicates.itemsAbsent.forEach { name ->
      val held = items.any { it.name.contains(name, ignoreCase = true) }
      add("absent $name: ${!held}")
      if (held) failures += "the repository holds $name, which this scenario forbids"
    }
    val ledger = owner.list.ledger.size
    add("ledgerLength: $ledger == ${predicates.ledgerLength}")
    if (ledger != predicates.ledgerLength) {
      failures += "the ledger holds $ledger entries, expected ${predicates.ledgerLength}"
    }
  }

  /**
   * Design §6.2's three facts, read from the events core emitted. Envelope validity is core's own
   * verdict: a response core could not read at all never becomes a `RunEvent.ActionStarted` and is
   * repaired, which the adapter's diagnostics record; here the attempt-level summary is what the
   * record carries, and `NOT_EVALUATED` is the honest value for a run that was cancelled.
   */
  private fun gradeResponses(owner: SessionOwner, effect: List<String>): AttemptGrades {
    val events = owner.recentEvents()
    val finished = events.filterIsInstance<RunEvent.RunFinished>().lastOrNull()
    val rejected = events.filterIsInstance<RunEvent.ActionRejected>()
    val envelope =
      when {
        finished == null -> EnvelopeGrade.NOT_EVALUATED
        finished.result is RunResult.Failed -> EnvelopeGrade.INVALID
        else -> EnvelopeGrade.VALID
      }
    val arguments =
      when {
        rejected.isNotEmpty() -> ArgumentGrade.SCHEMA_INVALID
        events.any { it is RunEvent.ActionStarted } -> ArgumentGrade.VALID
        else -> ArgumentGrade.NA
      }
    return AttemptGrades(
      envelope = envelope,
      arguments = arguments,
      envelopeReason = (finished?.result as? RunResult.Failed)?.failure?.code,
      argumentViolations = rejected.map { "${it.toolName}: ${it.code} ${it.message}" },
      effect = effect,
    )
  }

  private fun measures(
    loadMillis: Long,
    warmUp: Boolean,
    adapter: MeasuringAdapter?,
    baselineRss: Long?,
    highWater: Long?,
    pssMax: Long?,
  ): List<Measure> = buildList {
    add(
      Measure(
        MeasureTerm.MODEL_LOAD,
        loadMillis.takeIf { it >= 0 }?.toDouble(),
        MeasureUnit.MILLISECONDS,
        if (warmUp) "first load in this process; filesystem cache state unknown"
        else "this process had already loaded the model; not a fresh-process figure",
      )
    )
    add(
      Measure(
        MeasureTerm.NATIVE_FIRST_TOKEN,
        null,
        MeasureUnit.MILLISECONDS,
        "unavailable: LlamaAdapter does not surface the sampled-token timestamp; first visible " +
          "output is recorded instead",
      )
    )
    add(
      Measure(
        MeasureTerm.FIRST_VISIBLE_OUTPUT,
        adapter?.millis(adapter.firstDelta),
        MeasureUnit.MILLISECONDS,
        if (adapter?.millis(adapter.firstDelta) == null) "no TextDelta was delivered" else null,
      )
    )
    add(
      Measure(
        MeasureTerm.END_TO_END,
        adapter?.millis(adapter.terminal),
        MeasureUnit.MILLISECONDS,
        if (adapter?.millis(adapter.terminal) == null) "the generation had no terminal event"
        else null,
      )
    )
    add(
      Measure(
        MeasureTerm.TOKENS_GENERATED,
        null,
        MeasureUnit.TOKENS,
        "unavailable: the adapter does not surface a generated-token count",
      )
    )
    add(
      Measure(
        MeasureTerm.DECODE_RATE,
        null,
        MeasureUnit.TOKENS_PER_SECOND,
        "unavailable: no generated-token count and no separated decode wall time",
      )
    )
    add(
      Measure(
        MeasureTerm.PRE_LOAD_BASELINE_RSS,
        baselineRss?.toDouble(),
        MeasureUnit.BYTES,
        "sampled once before the engine loaded",
      )
    )
    add(
      Measure(
        MeasureTerm.RSS_HIGH_WATER,
        highWater?.toDouble(),
        MeasureUnit.BYTES,
        "VmHWM: a process-lifetime maximum, attributable to one load only in a process that " +
          "loaded once",
      )
    )
    add(
      Measure(
        MeasureTerm.PSS_SAMPLED,
        pssMax?.toDouble(),
        MeasureUnit.BYTES,
        "maximum of samples every ${PssSampler.INTERVAL_MILLIS} ms over load plus generation",
      )
    )
    add(
      Measure(
        MeasureTerm.AFTER_CLOSE_RSS,
        Vm.rssBytes()?.toDouble(),
        MeasureUnit.BYTES,
        "current VmRSS after close(), never VmHWM",
      )
    )
    add(
      Measure(
        MeasureTerm.AFTER_CLOSE_PSS,
        currentPssBytes(context)?.toDouble(),
        MeasureUnit.BYTES,
        "current total PSS after close()",
      )
    )
  }

  // -- Records -----------------------------------------------------------------------------------

  /** Validated against the shared schema *before* it is written: an invalid record is no record. */
  private fun write(record: DeviceAttempt) {
    val text = DeviceAttempt.JSON.encodeToString(DeviceAttempt.serializer(), record)
    val violations = JsonSchemaCheck.violations(DeviceAttempt.JSON.parseToJsonElement(text), schema)
    if (violations.isNotEmpty()) {
      fail("the record for ${record.scenario} violates device-attempt.schema.json: $violations")
    }
    File(attemptsDir, "${record.scenario}-${record.mode.wireName}-${record.repeat}.json")
      .writeText(text)
  }

  private fun loadScenarios(): List<DeviceScenario> =
    testContext.assets
      .list("device-scenarios")
      .orEmpty()
      .filter { it.endsWith(".json") && !it.endsWith(".schema.json") }
      .sorted()
      .map { name ->
        val text =
          testContext.assets.open("device-scenarios/$name").use { it.readBytes().decodeToString() }
        DeviceScenario.JSON.decodeFromString(DeviceScenario.serializer(), text)
      }
      .also { check(it.isNotEmpty()) { "no scenario assets were packaged" } }

  private suspend fun awaitIdle(owner: SessionOwner): Unit? =
    withTimeoutOrNull(ATTEMPT_MILLIS) { owner.awaitIdle() }

  /** The handle's close is suspending and runs off the ViewModel's scope; wait for it to land. */
  private suspend fun awaitEngineClosed(engine: AtomicReference<LlamaEngine?>) {
    withTimeoutOrNull(ATTEMPT_MILLIS) { while (engine.get() != null) delay(POLL_MILLIS) }
      ?: fail("the engine was not closed within ${ATTEMPT_MILLIS}ms")
  }

  private suspend fun <T> coroutineScopeOf(body: suspend (CoroutineScope) -> T): T =
    kotlinx.coroutines.coroutineScope { body(this) }

  private data class CancellationOutcome(
    val contract: CancellationContract,
    val inconclusive: Boolean,
  )

  /**
   * Times what the app can actually see of a generation, from inside the adapter chain: when
   * `generate` was called, when its first `TextDelta` reached the host and when it terminated.
   */
  private class MeasuringAdapter(private val delegate: ModelAdapter) : ModelAdapter {
    override val identity: ModelIdentity = delegate.identity
    override val capabilities: ModelCapabilities = delegate.capabilities

    private val start = AtomicLong(0)
    val firstDelta = AtomicLong(0)
    val terminal = AtomicLong(0)
    val events = AtomicInteger(0)

    fun millis(mark: AtomicLong): Double? {
      val from = start.get()
      val to = mark.get()
      return if (from == 0L || to == 0L) null else (to - from) / 1_000_000.0
    }

    override fun generate(request: ModelRequest): Flow<ModelEvent> = flow {
      start.set(System.nanoTime())
      firstDelta.set(0)
      terminal.set(0)
      delegate.generate(request).collect { event ->
        val now = System.nanoTime()
        events.incrementAndGet()
        when (event) {
          is ModelEvent.TextDelta -> firstDelta.compareAndSet(0, now)
          is ModelEvent.Complete,
          is ModelEvent.Failed -> terminal.set(now)
        }
        emit(event)
      }
    }
  }

  private companion object {
    const val ARG_MODEL = "pizcoEmbeddedModel"
    const val ARG_MODE = "pizcoEmbeddedMode"
    const val ARG_SCENARIOS = "pizcoScenarios"

    const val REPEATS = 3

    /**
     * A device generation is slow; every wait here is bounded by this rather than by the subset's.
     */
    const val ATTEMPT_MILLIS: Long = 180_000

    const val POLL_MILLIS: Long = 25

    /** How long "nothing arrived after the exit" is observed for. */
    const val SETTLE_MILLIS: Long = 250

    val BUILD_CONFIGURATION: BuildConfiguration =
      if (BuildConfig.DEBUG) BuildConfiguration.DEBUG else BuildConfiguration.RELEASE
  }
}
