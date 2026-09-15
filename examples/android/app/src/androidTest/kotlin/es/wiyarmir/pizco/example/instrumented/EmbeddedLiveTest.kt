package es.wiyarmir.pizco.example.instrumented

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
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
import es.wiyarmir.pizco.example.device.CloseCycle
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
import es.wiyarmir.pizco.model.llama.LlamaAdapter
import es.wiyarmir.pizco.model.llama.LlamaConfig
import es.wiyarmir.pizco.model.llama.LlamaDiagnostics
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

  private lateinit var engineConfig: LlamaConfig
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
    // One configuration for the whole suite: everything but the path is the pinned default
    // (R-150), and nCtx is what the context-occupancy measure divides the prompt tokens by.
    engineConfig = LlamaConfig(modelPath = checkNotNull(path))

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
        "${Build.SUPPORTED_ABIS[0]} build=${BUILD_CONFIGURATION.name.lowercase()} " +
        "model=${engineConfig.modelPath} nCtx=${engineConfig.nCtx}"
    )
  }

  @Test
  fun theEmbeddedDeviceSubset() = runBlocking {
    val failures = mutableListOf<String>()
    val warmedUp = mutableSetOf<AttemptMode>()
    var attempts = 0
    for (repeat in 1..REPEATS) {
      // Alternating mode order per repeat (design §6.1, §6.3): the order is part of the design, so
      // it is derived from the repeat index rather than left to the list's declaration order.
      val order = if (repeat % 2 == 1) modes else modes.reversed()
      for (mode in order) {
        val warmUp = warmedUp.add(mode)
        for (scenario in scenarios) {
          // Only the very first attempt of the whole run loads the model into a process that had
          // not loaded it; warmUp stays what design §6.4 defines it as, the first attempt of its
          // mode, which is a different fact and is reported separately.
          val record = runAttempt(scenario, mode, repeat, warmUp, freshProcess = attempts++ == 0)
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
    freshProcess: Boolean,
  ): DeviceAttempt {
    val namespace =
      File(context.cacheDir, "embedded/${scenario.id}-${mode.wireName}-$repeat").apply {
        deleteRecursively()
        mkdirs()
      }
    val baselineRss = Vm.rssBytes()
    val baselinePss = currentPssBytes(context)
    val sampler = PssSampler(context)
    val loadMillis = AtomicLong(-1)
    val engine = AtomicReference<LlamaEngine?>(null)
    val measured = AtomicReference<MeasuringAdapter?>(null)
    val llamaAdapter = AtomicReference<LlamaAdapter?>(null)
    val failures = mutableListOf<String>()

    val factory = AdapterFactory { config ->
      val llama = config as AdapterConfig.Llama
      val started = System.nanoTime()
      val loaded = LlamaEngine.load(engineConfig.copy(modelPath = llama.modelPath))
      loadMillis.set((System.nanoTime() - started) / 1_000_000)
      engine.set(loaded)
      val inner = loaded.adapter(llama.constrained)
      llamaAdapter.set(inner)
      val adapter = MeasuringAdapter(inner)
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
              AdapterConfig.Llama(
                engineConfig.modelPath,
                constrained = mode == AttemptMode.CONSTRAINED,
              ),
            adapterFactory = factory,
            sessionId = "device-${scenario.id}",
          )
        )
      try {
        val cancellation =
          if (scenario.cancellation != null)
            runCancellation(owner, scenario, failures) {
              snapshotOf(measured.get(), llamaAdapter.get())
            }
          else null
        if (scenario.cancellation == null) runPrompt(owner, scenario, failures)
        // The cancellation path snapshots its own generation *before* the reusability probe, which
        // is a second generation over the same adapter and would otherwise overwrite every timing
        // on the record. The probe's own figures are deliberately not recorded: what it proves is
        // the boolean in the cancellation contract, not a latency.
        val generation = cancellation?.snapshot ?: snapshotOf(measured.get(), llamaAdapter.get())

        val effect = gradeStore(owner, scenario.store, failures)
        val outcome =
          when {
            cancellation != null && cancellation.inconclusive -> AttemptOutcome.INCONCLUSIVE
            failures.isNotEmpty() -> AttemptOutcome.FAILED
            scenario.expectedOutcome == ExpectedOutcome.CANCELLED -> AttemptOutcome.CANCELLED
            else -> AttemptOutcome.PASSED
          }
        val highWater = Vm.highWaterBytes()
        val thermal = thermalState()
        owner.onCleared()
        awaitEngineClosed(engine)
        sampler.stop()
        // Ruling B's three load-close cycles, measured once per suite run. Cycle 1 is *this*
        // attempt's own load and close, so the first attempt stays a genuine fresh-process load;
        // two further cycles follow it here.
        val cycles = if (freshProcess) loadCloseCycles() else null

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
          thermalState = thermal,
          loadCloseCycles = cycles,
          measures =
            measures(
              loadMillis = loadMillis.get(),
              freshProcess = freshProcess,
              generation = generation,
              baselineRss = baselineRss,
              baselinePss = baselinePss,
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
    /** Freezes this generation's figures; called before the reusability probe, never after. */
    snapshot: () -> GenerationSnapshot,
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
        snapshot = snapshot(),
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

    // Everything the record says about *this* generation is taken here, before the probe below
    // runs a second one over the same adapter and overwrites its marks.
    val frozen = snapshot()

    // Reusable: the same engine answers a following generation.
    val reusable =
      owner.send("Say ok.") == OperationStart.Started &&
        awaitIdle(owner) != null &&
        owner.recentEvents().filterIsInstance<RunEvent.RunFinished>().any {
          it.result is RunResult.Completed
        }
    if (!reusable) failures += "the engine did not answer a following generation"

    return CancellationOutcome(
      snapshot = frozen,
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

  /**
   * The design §6.4 terms, each stated or explicitly labelled. The three the app cannot see from
   * the `ModelAdapter` contract come from the engine's own per-generation statistics (R-174).
   */
  private fun measures(
    loadMillis: Long,
    freshProcess: Boolean,
    generation: GenerationSnapshot,
    baselineRss: Long?,
    baselinePss: Long?,
    highWater: Long?,
    pssMax: Long?,
  ): List<Measure> = buildList {
    val stats = generation.stats
    val partial = stats?.cancelled == true
    add(
      Measure(
        MeasureTerm.MODEL_LOAD,
        loadMillis.takeIf { it >= 0 }?.toDouble(),
        MeasureUnit.MILLISECONDS,
        if (freshProcess)
          "fresh-process (first load in this instrumentation process); " +
            "filesystem cache state unknown"
        else "warm process, model reloaded",
      )
    )
    add(
      Measure(
        MeasureTerm.NATIVE_FIRST_TOKEN,
        stats?.firstTokenNanos?.let { it / 1_000_000.0 },
        MeasureUnit.MILLISECONDS,
        if (stats?.firstTokenNanos == null) "no token was sampled"
        else "generate start to the first sampled token; includes prompt processing",
      )
    )
    add(
      Measure(
        MeasureTerm.FIRST_VISIBLE_OUTPUT,
        generation.firstVisibleOutputMillis,
        MeasureUnit.MILLISECONDS,
        if (generation.firstVisibleOutputMillis == null) "no TextDelta was delivered"
        else if (partial) "the generation was cancelled" else null,
      )
    )
    add(
      Measure(
        MeasureTerm.END_TO_END,
        generation.endToEndMillis,
        MeasureUnit.MILLISECONDS,
        if (generation.endToEndMillis == null)
          "the generation had no terminal event; a cancelled one never does"
        else null,
      )
    )
    add(
      Measure(
        MeasureTerm.TOKENS_GENERATED,
        stats?.tokensGenerated?.toDouble(),
        MeasureUnit.TOKENS,
        if (stats == null) "the engine recorded no generation"
        else if (partial) "partial: the generation was cancelled" else null,
      )
    )
    add(
      Measure(
        MeasureTerm.DECODE_RATE,
        decodeRate(stats),
        MeasureUnit.TOKENS_PER_SECOND,
        if (decodeRate(stats) == null) "no decode wall time was measured"
        else "generated tokens over decode wall time, excluding prompt processing",
      )
    )
    add(
      Measure(
        MeasureTerm.PROMPT_TOKENS,
        stats?.promptTokens?.toDouble(),
        MeasureUnit.TOKENS,
        if (stats == null) "the engine recorded no generation" else null,
      )
    )
    add(
      Measure(
        MeasureTerm.CONTEXT_OCCUPANCY,
        stats?.let { it.promptTokens.toDouble() / engineConfig.nCtx },
        MeasureUnit.RATIO,
        if (stats == null) "the engine recorded no generation"
        else "${stats.promptTokens} prompt tokens of nCtx ${engineConfig.nCtx}",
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
        MeasureTerm.PRE_LOAD_BASELINE_PSS,
        baselinePss?.toDouble(),
        MeasureUnit.BYTES,
        if (baselinePss == null) "the platform did not answer getProcessMemoryInfo"
        else "sampled once before the engine loaded",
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

  /** Generated tokens over decode wall time, which is what design §6.4 defines the rate as. */
  private fun decodeRate(stats: LlamaDiagnostics.GenerationStats?): Double? {
    val nanos = stats?.decodeNanos ?: return null
    if (nanos <= 0 || stats.tokensGenerated <= 0) return null
    return stats.tokensGenerated * 1_000_000_000.0 / nanos
  }

  /**
   * `PowerManager.getCurrentThermalStatus()` where the platform exposes it (API 29+). A throttled
   * device's latencies are not the device's latencies, so §6.4 asks every record to state it.
   */
  private fun thermalState(): String? = runCatching {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@runCatching null
    val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    when (power.currentThermalStatus) {
      PowerManager.THERMAL_STATUS_NONE -> "none"
      PowerManager.THERMAL_STATUS_LIGHT -> "light"
      PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
      PowerManager.THERMAL_STATUS_SEVERE -> "severe"
      PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
      PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
      PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
      else -> "unknown"
    }
  }
    .getOrNull()

  /**
   * Design §6.4's "after close" row: current RSS and PSS after `close()`, for three load-close
   * cycles. Cycle 1 is the calling attempt's own load and close — which is why this runs after the
   * first attempt rather than before it, keeping that attempt a genuine fresh-process load (R-175)
   * — and two further cycles follow.
   */
  private suspend fun loadCloseCycles(): List<CloseCycle> = buildList {
    add(CloseCycle(1, Vm.rssBytes(), currentPssBytes(context), CYCLE_LABEL))
    for (cycle in 2..CLOSE_CYCLES) {
      val engine = LlamaEngine.load(engineConfig)
      engine.close()
      add(CloseCycle(cycle, Vm.rssBytes(), currentPssBytes(context), CYCLE_LABEL))
    }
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
    /** This generation's figures, taken before the reusability probe replaced them. */
    val snapshot: GenerationSnapshot,
    val inconclusive: Boolean,
  )

  /**
   * What one generation did, frozen at the moment it ended: the two timings the app can see, and
   * the engine's own statistics for the terms it cannot (R-174).
   */
  private data class GenerationSnapshot(
    val firstVisibleOutputMillis: Double?,
    val endToEndMillis: Double?,
    val stats: LlamaDiagnostics.GenerationStats?,
  )

  private fun snapshotOf(
    adapter: MeasuringAdapter?,
    llama: LlamaAdapter?,
  ): GenerationSnapshot =
    GenerationSnapshot(
      firstVisibleOutputMillis = adapter?.millis(adapter.firstDelta),
      endToEndMillis = adapter?.millis(adapter.terminal),
      stats = llama?.diagnostics?.lastGeneration,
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

    const val CLOSE_CYCLES = 3

    const val CYCLE_LABEL =
      "current RSS and PSS after close(), never VmHWM; cycle 1 is this attempt's own load"

    val BUILD_CONFIGURATION: BuildConfiguration =
      if (BuildConfig.DEBUG) BuildConfiguration.DEBUG else BuildConfiguration.RELEASE
  }
}
