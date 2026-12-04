package es.wiyarmir.pizco.example.perf

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.example.domain.ShoppingInstructions
import es.wiyarmir.pizco.example.domain.ShoppingList
import es.wiyarmir.pizco.example.domain.ToolHooks
import es.wiyarmir.pizco.example.session.shoppingTools
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.llama.LlamaConfig
import es.wiyarmir.pizco.model.llama.LlamaEngine
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Test

/**
 * The embedded engine in the benchmark build: one fresh process, one load of the pinned GGUF, one
 * generation of the first `evaluation/device-scenarios` case, one close.
 *
 * The model path is the instrumentation argument `pizcoPerfModel`. perf.sh has the app create its
 * external files directory ([prepareModelDirectory]), pushes the model to
 * `/sdcard/Android/data/<app>/files/models/`, checks its SHA-256 there from the shell and then from
 * the app ([verifyModel]) first: the benchmark build is not debuggable, so the app's private
 * directory, which device.sh reaches through `run-as`, is out of reach (pre-flight F-12).
 *
 * The request is the one the app would send for that case's prompt — the app's instructions and its
 * two tools' specs, built from the app's own classes — handed straight to the engine's adapter in
 * constrained mode, the app's default. It is one generation, not a session turn: no tool runs and
 * nothing is persisted. The metric keys are the evidence README's (its key column maps each one to
 * its term); a figure that was not observed is left out of `metrics` and named in `labels`.
 */
class EmbeddedPerf {

  /**
   * Not a measurement and writes no record: has the app create its own external files directory,
   * `files/models`, before perf.sh pushes the model into it. A directory `adb shell` creates there
   * belongs to the shell's uid and the app cannot read it; one the app creates belongs to the app
   * and the shell may still write into it (R-497).
   */
  @Test
  fun prepareModelDirectory() {
    val directory =
      checkNotNull(
        InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(MODELS)
      ) {
        "the app under test has no external files directory"
      }
    println("model directory: ${directory.absolutePath}")
  }

  /**
   * Not a measurement and writes no record: opens the pushed model from the app's own process and
   * checks its size and SHA-256 against `pizcoPerfModelBytes` and `pizcoPerfModelSha256` (perf.sh
   * passes pinned.properties'). perf.sh runs it right after the shell's checksum, so a model the
   * app's uid cannot read stops the run at setup rather than at the first embedded invocation.
   */
  @Test
  fun verifyModel() {
    val arguments = InstrumentationRegistry.getArguments()
    fun required(name: String): String =
      checkNotNull(arguments.getString(name)?.takeIf { it.isNotBlank() }) {
        "$name is required: perf.sh passes it"
      }
    val file = File(required(ARG_MODEL))
    val bytes = required(ARG_MODEL_BYTES).toLong()
    val sha256 = required(ARG_MODEL_SHA256).lowercase()
    check(file.isFile && file.canRead()) { "the app cannot read ${file.absolutePath}" }
    check(file.length() == bytes) {
      "${file.absolutePath} is ${file.length()} bytes to the app; perf.sh pushed $bytes"
    }
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buffer = ByteArray(1 shl 20)
      while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
      }
    }
    val actual = digest.digest().joinToString("") { "%02x".format(it) }
    check(actual == sha256) {
      "${file.absolutePath} reads back sha256 $actual in the app; pinned.properties pins $sha256"
    }
    println("model verified by the app: ${file.absolutePath}, $bytes bytes, sha256 $actual")
  }

  @Test
  fun subset() =
    runBlocking<Unit> {
      val run = PerfRun.of("EmbeddedPerf.subset")
      val modelPath =
        checkNotNull(run.argument(ARG_MODEL)) { "$ARG_MODEL is required: perf.sh passes it" }
      check(File(modelPath).isFile) { "$ARG_MODEL=$modelPath names no file on this device" }
      val scenario = firstScenario()
      val workspace = File(run.targetContext.filesDir, "perf-${System.nanoTime()}")
      val list = ShoppingList.open(workspace, Dispatchers.IO)
      val tools = shoppingTools(list, ToolHooks.NONE)
      val request =
        ModelRequest(
          instructions = ShoppingInstructions.TEXT,
          messages = listOf(Message.User(scenario.getString("prompt"))),
          tools = tools.specs(tools.names),
          limits = GenerationLimits(),
        )

      val metrics = mutableMapOf<String, Double>()
      val labels =
        mutableMapOf(
          "scenario" to scenario.getString("id"),
          "modelPath" to modelPath,
          "constrained" to "true",
          "pssWindow" to "load plus generation, sampled every $PSS_INTERVAL_MILLIS ms",
        )
      Vm.kb("VmRSS:")?.let { metrics["rssPreloadKb"] = it.toDouble() }

      val pssMax = AtomicLong(-1)
      val sampler =
        launch(Dispatchers.Default) {
          while (isActive) {
            pssKb(run.targetContext)?.let { kb ->
              pssMax.accumulateAndGet(kb) { a, b -> maxOf(a, b) }
            }
            delay(PSS_INTERVAL_MILLIS)
          }
        }

      val loadStarted = System.nanoTime()
      val engine = LlamaEngine.load(LlamaConfig(modelPath = modelPath))
      metrics["freshProcessModelLoadMs"] = (System.nanoTime() - loadStarted) / 1e6
      val adapter = engine.adapter(constrained = true)

      var firstDelta: Long? = null
      var terminal: Long? = null
      var terminalEvent = "none"
      val generateStarted = System.nanoTime()
      adapter.generate(request).collect { event ->
        val now = System.nanoTime()
        when (event) {
          is ModelEvent.TextDelta -> if (firstDelta == null) firstDelta = now
          is ModelEvent.Complete -> {
            terminal = now
            terminalEvent = "complete: ${event.response.finishReason}"
          }
          is ModelEvent.Failed -> {
            terminal = now
            terminalEvent = "failed: ${event.failure.code}"
          }
        }
      }
      sampler.cancel()
      sampler.join()
      Vm.kb("VmHWM:")?.let { metrics["vmHwmKb"] = it.toDouble() }
      if (pssMax.get() >= 0) metrics["pssSampledMaxKb"] = pssMax.get().toDouble()

      val stats = adapter.diagnostics.lastGeneration
      labels["terminal"] = terminalEvent
      labels["cancelled"] = (stats?.cancelled == true).toString()
      firstDelta?.let { metrics["firstVisibleOutputMs"] = (it - generateStarted) / 1e6 }
        ?: labels.put("firstVisibleOutputMs", "no TextDelta was delivered")
      terminal?.let { metrics["endToEndMs"] = (it - generateStarted) / 1e6 }
      stats?.firstTokenNanos?.let { metrics["nativeFirstTokenMs"] = it / 1e6 }
        ?: labels.put("nativeFirstTokenMs", "no token was sampled")
      val decodeNanos = stats?.decodeNanos
      if (stats != null && decodeNanos != null && decodeNanos > 0 && stats.tokensGenerated > 0) {
        metrics["decodeTokensPerSecond"] = stats.tokensGenerated * 1e9 / decodeNanos
      } else {
        labels["decodeTokensPerSecond"] = "no decode wall time was measured"
      }
      stats?.let {
        labels["promptTokens"] = it.promptTokens.toString()
        labels["tokensGenerated"] = it.tokensGenerated.toString()
      }

      engine.close()
      Vm.kb("VmRSS:")?.let { metrics["rssAfterCloseKb"] = it.toDouble() }
      pssKb(run.targetContext)?.let { metrics["pssAfterCloseKb"] = it.toDouble() }
      workspace.deleteRecursively()
      run.write(metrics, labels)
      checkNotNull(terminal) { "the generation ended without a terminal event" }
      // The record above stays on the device for diagnosis, but the invocation fails, so perf.sh
      // stops: a failed generation's timings never enter the summary beside successful ones.
      check(terminalEvent.startsWith("complete")) {
        "the generation did not complete: $terminalEvent"
      }
    }

  /** The first scenario, by file name, of the copy packaged into this APK's assets. */
  private fun firstScenario(): JSONObject {
    val assets = InstrumentationRegistry.getInstrumentation().context.assets
    val name =
      assets
        .list(SCENARIOS)
        .orEmpty()
        .filter { it.endsWith(".json") && !it.endsWith(".schema.json") }
        .minOrNull() ?: error("no scenario assets were packaged")
    return JSONObject(assets.open("$SCENARIOS/$name").use { it.readBytes().decodeToString() })
  }

  private companion object {
    const val ARG_MODEL = "pizcoPerfModel"
    const val ARG_MODEL_BYTES = "pizcoPerfModelBytes"
    const val ARG_MODEL_SHA256 = "pizcoPerfModelSha256"
    const val SCENARIOS = "device-scenarios"
    const val MODELS = "models"
    const val PSS_INTERVAL_MILLIS = 500L
  }
}

/** `VmRSS` and `VmHWM` from `/proc/self/status`, in kilobytes as the kernel reports them. */
private object Vm {
  fun kb(prefix: String): Long? =
    File("/proc/self/status")
      .readLines()
      .firstOrNull { it.startsWith(prefix) }
      ?.let { line -> line.removePrefix(prefix).trim().removeSuffix("kB").trim().toLongOrNull() }
}

/** This process's total PSS in kilobytes, or null when the platform does not answer. */
private fun pssKb(context: Context): Long? =
  (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
    .getProcessMemoryInfo(intArrayOf(Process.myPid()))
    .firstOrNull()
    ?.totalPss
    ?.toLong()
