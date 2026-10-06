package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.model.llama.LlamaConfig
import es.wiyarmir.pizco.model.llama.LlamaEngine
import es.wiyarmir.pizco.model.llama.LlamaPinned
import es.wiyarmir.pizco.model.llama.LlamaSampling
import java.nio.file.Path
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Which generation mode a llama run set is about; the comparison of design §6.1 is over these. */
enum class LlamaMode(val label: String, val constrained: Boolean) {
  CONSTRAINED("constrained", true),
  UNCONSTRAINED("unconstrained", false),
}

/** How the `live` run reaches a model. */
enum class LiveAdapter {
  HTTP,
  LLAMA,
}

/**
 * Which half of the corpus a run set covers.
 *
 * [DEVELOPMENT] is the fourteen tasks the implementation may be tuned against; [HELD_OUT] is the
 * six frozen ones of `evaluation/tasks/HELD_OUT.md`, which run only under the procedure in
 * `evaluation/reports/README.md`. The partition is read off each task's own `heldOut` flag, so it
 * cannot drift from that file.
 */
enum class TaskPartition {
  ALL,
  DEVELOPMENT,
  HELD_OUT,
}

/** The value a llama attempt's `inferenceMode` carries, per the brief. */
const val DESKTOP_LLAMA_MODE: String = "desktop-llama"

/**
 * The label design §6.1 requires on every llama report: what this evidence is, and what it is not.
 */
const val DESKTOP_LLAMA_LABEL: String =
  "desktop llama.cpp on macOS, model-quality evidence, not embedded"

/** The `engine` discriminator of a llama serving configuration; `compare` keys on it. */
const val LLAMA_ENGINE: String = "llama.cpp"

/**
 * A 32-bit FNV-1a over the task id's UTF-8 bytes, narrowed to 24 bits.
 *
 * Deliberately **not** `String.hashCode()`: that is a JVM contract, not a Kotlin one, and a seed
 * schedule that changes with the runtime would make two run sets of the same corpus incomparable
 * without anything in the record saying so. Narrowing to 24 bits keeps `seedBase + hash + repeat`
 * far from overflowing the `Int` the sampler takes, and the algorithm is small enough to restate in
 * another language when the device suites need the same schedule.
 */
fun stableHash(text: String): Int {
  var hash = 2166136261u
  for (byte in text.encodeToByteArray()) {
    hash = hash xor (byte.toUInt() and 0xFFu)
    hash *= 16777619u
  }
  return (hash and 0xFFFFFFu).toInt()
}

/** The seed of one attempt: the same for both modes, different for every task and repeat. */
fun llamaSeed(seedBase: Int, taskId: String, attemptIndex: Int): Int =
  seedBase + stableHash(taskId) + attemptIndex

/**
 * One loaded model for one run set.
 *
 * The engine is loaded once — the weights are a gigabyte and loading them per attempt would make
 * every latency measure a measure of the filesystem — and each attempt gets its own adapter, in the
 * one mode the invocation is about, with its own seed (R-168).
 */
class LlamaLive(private val engine: LlamaEngine, val mode: LlamaMode, private val seedBase: Int) {

  /** The stable half of the serving observation: what answered, and how it was configured. */
  val servingConfig: String =
    JsonObject(
        sortedMapOf(
          "engine" to JsonPrimitive(LLAMA_ENGINE),
          "engineBuild" to JsonPrimitive(LlamaPinned.ENGINE_BUILD),
          "modelSha256" to JsonPrimitive(engine.modelDigest),
          "templateFamily" to JsonPrimitive(LlamaPinned.TEMPLATE_FAMILY),
          "templateSha256" to JsonPrimitive(LlamaPinned.TEMPLATE_SHA256),
          "temperature" to JsonPrimitive(engine.config.sampling.temperature),
          "topP" to JsonPrimitive(engine.config.sampling.topP),
          "seedBase" to JsonPrimitive(seedBase),
          "nCtx" to JsonPrimitive(engine.config.nCtx),
          "nBatch" to JsonPrimitive(engine.config.nBatch),
          "backend" to JsonPrimitive(backend(engine.config)),
          "mode" to JsonPrimitive(mode.label),
        )
      )
      .toString()

  fun modelUnderTest(modelPath: Path): ModelUnderTest =
    ModelUnderTest(
      name = modelPath.fileName.toString(),
      adapterFactory = { attempt, _ ->
        engine.adapter(
          constrained = mode.constrained,
          sampling = engine.config.sampling.copy(seed = attempt.seed),
        )
      },
      seedPolicy = ::llamaSeed,
      inferenceMode = DESKTOP_LLAMA_MODE,
      infoProbe = {
        ModelProbe(
          ModelRecord(
            name = modelPath.fileName.toString(),
            digest = engine.modelDigest,
            servingConfig = servingConfig,
          )
        )
      },
    )

  suspend fun close() {
    engine.close()
  }

  companion object {

    /**
     * Loads [modelPath] with the pinned configuration of R-150 — the defaults of [LlamaConfig] and
     * [LlamaSampling], never a literal copied out of `pinned.properties`. The per-attempt seed
     * replaces the pinned one; every other sampling value is the pinned one.
     */
    suspend fun open(modelPath: Path, mode: LlamaMode, seedBase: Int): LlamaLive =
      LlamaLive(LlamaEngine.load(LlamaConfig(modelPath = modelPath.toString())), mode, seedBase)

    /** The pinned temperature, recorded as the run set's requested temperature. */
    fun temperature(): Double = LlamaSampling().temperature.toDouble()

    private fun backend(config: LlamaConfig): String =
      if (config.gpuLayers > 0) LlamaPinned.BACKEND_APPLE else LlamaPinned.BACKEND_CPU
  }
}
