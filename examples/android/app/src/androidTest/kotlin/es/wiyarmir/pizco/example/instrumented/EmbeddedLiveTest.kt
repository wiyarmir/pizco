package es.wiyarmir.pizco.example.instrumented

import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import es.wiyarmir.pizco.example.config.AdapterConfig
import es.wiyarmir.pizco.example.config.AdapterFactory
import es.wiyarmir.pizco.example.config.AdapterHandle
import es.wiyarmir.pizco.example.device.AttemptMode
import es.wiyarmir.pizco.example.device.CloseCycle
import es.wiyarmir.pizco.example.device.DeviceAttempt
import es.wiyarmir.pizco.example.device.DeviceScenario
import es.wiyarmir.pizco.example.device.Measure
import es.wiyarmir.pizco.example.device.MeasureTerm
import es.wiyarmir.pizco.example.device.MeasureUnit
import es.wiyarmir.pizco.model.llama.LlamaAdapter
import es.wiyarmir.pizco.model.llama.LlamaConfig
import es.wiyarmir.pizco.model.llama.LlamaDiagnostics
import es.wiyarmir.pizco.model.llama.LlamaEngine
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.fail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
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
 * arm64 emulator is not where this evidence is produced. With the argument set and no file at that
 * path the suite **fails** instead (R-211): an embedded run was requested and did not happen, and
 * R-136 calls that a failure, not a skip.
 *
 * The matrix, the attempt machinery and the grading are [DeviceSubset]'s, which
 * `DeviceSubsetDiagnosticTest` drives over a scripted adapter on the managed emulator — so the
 * honesty of the records produced here is itself under test on every build. What this class adds is
 * the engine: a real `LlamaEngine` per attempt, its per-generation statistics (R-174) and the §6.4
 * memory figures Android exposes.
 *
 * **What fails this test.** Only the harness: a refused admission, an engine failure, a run that
 * never finished, a record that violates the schema, a cancellation contract that did not hold on
 * enough repeats. A model-quality miss is written into its record as `outcome: failed` with the
 * predicate named, counted in the summary line, and never fails the suite (R-204): an unstated 100%
 * model-quality threshold is not what this evidence is for.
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

  @Before
  fun requireAModelOnTheDevice() {
    val arguments: Bundle = InstrumentationRegistry.getArguments()
    val path = arguments.getString(ARG_MODEL)?.takeIf { it.isNotBlank() }
    // No argument at all is a run that was never asked for: the managed-emulator build passes none
    // and every case here skips itself, with the reason printed.
    val reason =
      "the embedded subset needs the instrumentation argument $ARG_MODEL naming a GGUF on the " +
        "device (examples/android/device.sh pushes it and passes -P$ARG_MODEL); got $path"
    if (path == null) {
      println("SKIPPED EmbeddedLiveTest: $reason")
    }
    Assume.assumeTrue(reason, path != null)
    // An argument naming a file that is not there is the opposite: an embedded run *was* requested
    // and did not happen, which under R-136 is a failure of the harness and never a skip. Skipping
    // it is how a device run reports "all green" for a suite that never loaded a model (R-211).
    if (!File(path!!).isFile) {
      fail(
        "$ARG_MODEL=$path was passed, so an embedded run was requested, but no file is there: the " +
          "model was never pushed, or something removed the app's private directory between the " +
          "push and this suite"
      )
    }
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
      loadScenarios(testContext)
        .filter { onlyScenarios == null || it.id in onlyScenarios }
        .also { check(it.isNotEmpty()) { "$ARG_SCENARIOS=$onlyScenarios names no scenario" } }

    attemptsDir = File(context.filesDir, "attempts").apply { mkdirs() }
    println(
      "embedded subset: ${Build.MODEL} Android ${Build.VERSION.RELEASE} " +
        "${Build.SUPPORTED_ABIS[0]} build=${DeviceSubset.BUILD_CONFIGURATION.name.lowercase()} " +
        "model=${engineConfig.modelPath} nCtx=${engineConfig.nCtx}"
    )
  }

  @Test
  fun theEmbeddedDeviceSubset() =
    runBlocking<Unit> {
      val subset =
        DeviceSubset(
          context = context,
          attemptsDir = attemptsDir,
          schema = deviceAttemptSchema(testContext),
          binding = LlamaBinding(context, engineConfig),
          scenarios = scenarios,
          modes = modes,
        )

      val report = subset.run()
      // Always printed, whatever the verdict: the counts are the evidence this run produced.
      println(report.summary(attemptsDir))
      report.records
        .filter { it.failures.isNotEmpty() }
        .forEach { println("  ${it.scenario}/${it.mode.wireName}/${it.repeat}: ${it.failures}") }

      if (report.harnessFailures.isNotEmpty()) fail(report.harnessFailures.joinToString("\n"))
    }

  private companion object {
    const val ARG_MODEL = "pizcoEmbeddedModel"
    const val ARG_MODE = "pizcoEmbeddedMode"
    const val ARG_SCENARIOS = "pizcoScenarios"
  }
}

// -- The engine ----------------------------------------------------------------------------------

/**
 * [DeviceSubset.EngineBinding] over a real `LlamaEngine`: one load and one close per attempt, the
 * engine's own per-generation statistics, and the §6.4 memory figures Android exposes.
 */
internal class LlamaBinding(
  private val context: Context,
  private val engineConfig: LlamaConfig,
) : DeviceSubset.EngineBinding {

  override val backend: String = "cpu"

  private val loadMillis = AtomicLong(-1)
  private val engine = AtomicReference<LlamaEngine?>(null)
  private val measured = AtomicReference<MeasuringAdapter?>(null)
  private val llamaAdapter = AtomicReference<LlamaAdapter?>(null)
  private var sampler: PssSampler? = null
  private var baselineRss: Long? = null
  private var baselinePss: Long? = null

  override fun configFor(mode: AttemptMode): AdapterConfig =
    AdapterConfig.Llama(engineConfig.modelPath, constrained = mode == AttemptMode.CONSTRAINED)

  override fun factory(mode: AttemptMode): AdapterFactory = AdapterFactory { config ->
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

  override fun startAttempt(scope: CoroutineScope) {
    baselineRss = Vm.rssBytes()
    baselinePss = currentPssBytes(context)
    loadMillis.set(-1)
    engine.set(null)
    measured.set(null)
    llamaAdapter.set(null)
    sampler = PssSampler(context).also { it.start(scope) }
  }

  override fun snapshot(): DeviceSubset.GenerationSnapshot {
    val adapter = measured.get()
    return DeviceSubset.GenerationSnapshot(
      firstVisibleOutputMillis = adapter?.millis(adapter.firstDelta),
      endToEndMillis = adapter?.millis(adapter.terminal),
      stats = llamaAdapter.get()?.diagnostics?.lastGeneration,
    )
  }

  /**
   * The decode loop's own announcement of its first sampled native token — design §6.3's declared
   * `after_first_native_token` trigger. The adapter itself is built by the owner's initial open, so
   * the wait first waits for it to exist; both waits are bounded by [timeoutMillis] together.
   */
  override suspend fun awaitFirstToken(ordinal: Int, timeoutMillis: Long): Boolean =
    withTimeoutOrNull(timeoutMillis) {
      var adapter = llamaAdapter.get()
      while (adapter == null) {
        delay(DeviceSubset.POLL_MILLIS)
        adapter = llamaAdapter.get()
      }
      adapter.diagnostics.awaitFirstToken(ordinal)
      true
    } ?: false

  override fun lastGenerationCancelled(): Boolean? =
    llamaAdapter.get()?.diagnostics?.lastGeneration?.cancelled

  /** How many generations this attempt's engine has run, as the engine itself counted them. */
  override fun generationCount(): Int = llamaAdapter.get()?.diagnostics?.generations()?.size ?: 0

  /**
   * The engine's own account of the generation it ran last: why it stopped, and what it decoded.
   */
  override fun lastGenerationSummary(): DeviceSubset.ProbeGeneration? =
    llamaAdapter.get()?.diagnostics?.lastGeneration?.let {
      DeviceSubset.ProbeGeneration(stop = it.stop.name, tokens = it.tokensGenerated)
    }

  override fun decodeReasons(): List<String> =
    llamaAdapter.get()?.diagnostics?.rejections().orEmpty().map { it.reason }

  override suspend fun finishAttempt(): List<String> {
    val closed =
      withTimeoutOrNull(DeviceSubset.ATTEMPT_MILLIS) {
        while (engine.get() != null) delay(DeviceSubset.POLL_MILLIS)
      }
    sampler?.stop()
    sampler = null
    return if (closed != null) emptyList()
    else listOf("the engine was not closed within ${DeviceSubset.ATTEMPT_MILLIS}ms")
  }

  override suspend fun loadCloseCycles(): List<CloseCycle> = buildList {
    add(CloseCycle(1, Vm.rssBytes(), currentPssBytes(context), CYCLE_LABEL))
    for (cycle in 2..DeviceSubset.CLOSE_CYCLES) {
      val loaded = LlamaEngine.load(engineConfig)
      loaded.close()
      add(CloseCycle(cycle, Vm.rssBytes(), currentPssBytes(context), CYCLE_LABEL))
    }
  }

  /**
   * The design §6.4 terms, each stated or explicitly labelled. The three the app cannot see from
   * the `ModelAdapter` contract come from the engine's own per-generation statistics (R-174).
   */
  override fun measures(
    generation: DeviceSubset.GenerationSnapshot,
    freshProcess: Boolean,
  ): List<Measure> = buildList {
    val stats = generation.stats
    val partial = stats?.cancelled == true
    add(
      Measure(
        MeasureTerm.MODEL_LOAD,
        loadMillis.get().takeIf { it >= 0 }?.toDouble(),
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
        Vm.highWaterBytes()?.toDouble(),
        MeasureUnit.BYTES,
        "VmHWM: a process-lifetime maximum, attributable to one load only in a process that " +
          "loaded once",
      )
    )
    add(
      Measure(
        MeasureTerm.PSS_SAMPLED,
        sampler?.maxBytes?.toDouble(),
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

  private companion object {
    const val CYCLE_LABEL =
      "current RSS and PSS after close(), never VmHWM; cycle 1 is this attempt's own load"
  }
}

// -- The shared assets -----------------------------------------------------------------------

/** The scenario files, loaded verbatim from the instrumentation APK's assets (design §6.3). */
internal fun loadScenarios(testContext: Context): List<DeviceScenario> =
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

internal fun deviceAttemptSchema(testContext: Context) =
  DeviceAttempt.JSON.parseToJsonElement(
      testContext.assets.open("device-scenarios/device-attempt.schema.json").use {
        it.readBytes().decodeToString()
      }
    )
    .jsonObject
