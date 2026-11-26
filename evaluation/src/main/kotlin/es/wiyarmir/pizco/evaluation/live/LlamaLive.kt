package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.model.llama.LlamaConfig
import es.wiyarmir.pizco.model.llama.LlamaEngine
import es.wiyarmir.pizco.model.llama.LlamaPinned
import es.wiyarmir.pizco.model.llama.LlamaSampling
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

/** A model file as the run set saw it: where, its digest and size, and what its header says. */
data class LlamaModelIdentity(
  val path: Path,
  val sha256: String,
  val bytes: Long,
  val metadata: GgufMetadata,
)

/**
 * One loaded model for one run set.
 *
 * The engine is loaded once — the weights are a gigabyte and loading them per attempt would make
 * every latency measure a measure of the filesystem — and each attempt gets its own adapter, in the
 * one mode the invocation is about, with its own seed (R-168).
 */
class LlamaLive
internal constructor(
  private val engine: LlamaEngine,
  val identity: LlamaModelIdentity,
  val mode: LlamaMode,
  private val seedBase: Int,
  /** Shared by every instance over [engine], so the engine is closed once whichever closes it. */
  private val closed: AtomicBoolean,
) {
  constructor(
    engine: LlamaEngine,
    identity: LlamaModelIdentity,
    mode: LlamaMode,
    seedBase: Int,
  ) : this(engine, identity, mode, seedBase, AtomicBoolean(false))

  /** The stable half of the serving observation: what answered, and how it was configured. */
  val servingConfig: String = servingConfigFor(identity, engine.config, mode, seedBase)

  fun modelUnderTest(modelPath: Path): ModelUnderTest =
    ModelUnderTest(
      name = modelName(modelPath),
      adapterFactory = { attempt, _ ->
        engine.adapter(
          constrained = mode.constrained,
          sampling = engine.config.sampling.copy(seed = attempt.seed),
        )
      },
      seedPolicy = ::llamaSeed,
      inferenceMode = DESKTOP_LLAMA_MODE,
      // `rssCurrentBytes` is `phys_footprint` on Apple hosts; -1 where the host has no reading.
      footprint = { engine.footprint().rssCurrentBytes.takeIf { it >= 0 } },
      modelFileBytes = identity.bytes,
      promptRenderer = engine::renderRequestPrompt,
      infoProbe = {
        ModelProbe(
          ModelRecord(
            name = modelName(modelPath),
            digest = identity.sha256,
            quantization = quantizationName(identity.metadata.fileType),
            parameterSize = identity.metadata.sizeLabel ?: UNAVAILABLE,
            servingConfig = servingConfig,
          )
        )
      },
    )

  private fun modelName(modelPath: Path): String =
    identity.metadata.name ?: modelPath.fileName.toString()

  /** Closes the engine this instance shares; a second close, on either instance, does nothing. */
  suspend fun close() {
    if (!closed.compareAndSet(false, true)) return
    try {
      engine.close()
    } catch (e: IllegalStateException) {
      // A generation is still admitted: the engine is open, and a later close must still free it.
      closed.set(false)
      throw e
    }
  }

  companion object {

    /**
     * Loads [modelPath] with the pinned configuration of R-150 — the defaults of [LlamaConfig] and
     * [LlamaSampling], never a literal copied out of `pinned.properties`. The per-attempt seed
     * replaces the pinned one; every other sampling value is the pinned one.
     */
    suspend fun open(modelPath: Path, mode: LlamaMode, seedBase: Int): LlamaLive {
      val (engine, identity) = load(modelPath)
      return LlamaLive(engine, identity, mode, seedBase)
    }

    /**
     * One engine, both modes: [LlamaLive] fixes its mode at construction and an attempt names no
     * grammar, so a campaign picks a cell's grammar by picking the instance. Both share one load of
     * the weights and one close.
     */
    suspend fun openBoth(modelPath: Path, seedBase: Int): Map<LlamaMode, LlamaLive> {
      val (engine, identity) = load(modelPath)
      val closed = AtomicBoolean(false)
      return LlamaMode.entries.associateWith { LlamaLive(engine, identity, it, seedBase, closed) }
    }

    /**
     * The file is digested twice, once here for the identity and once by [LlamaEngine.load] for the
     * adapter's: the two must agree, or the record would name weights other than those that answer.
     */
    private suspend fun load(modelPath: Path): Pair<LlamaEngine, LlamaModelIdentity> {
      val identity =
        withContext(Dispatchers.IO) {
          LlamaModelIdentity(
            path = modelPath,
            sha256 = sha256Of(modelPath),
            bytes = Files.size(modelPath),
            metadata = GgufHeader.read(modelPath),
          )
        }
      val engine = LlamaEngine.load(LlamaConfig(modelPath = modelPath.toString()))
      if (identity.sha256 != engine.modelDigest) {
        engine.close()
        throw IllegalStateException(
          "model digest mismatch for $modelPath: identity ${identity.sha256}, " +
            "engine ${engine.modelDigest}; the file changed while it was loaded"
        )
      }
      return engine to identity
    }

    /**
     * The serving configuration of [identity] under [config]. Everything about the model comes from
     * the file's own header: the pinned template hash describes the pinned 1.7B only, and a record
     * of the 2B that carried it would be a wrong record that looked right.
     */
    fun servingConfigFor(
      identity: LlamaModelIdentity,
      config: LlamaConfig,
      mode: LlamaMode,
      seedBase: Int,
    ): String =
      JsonObject(
          sortedMapOf(
            "engine" to JsonPrimitive(LLAMA_ENGINE),
            "engineBuild" to JsonPrimitive(LlamaPinned.ENGINE_BUILD),
            "modelSha256" to JsonPrimitive(identity.sha256),
            "modelBytes" to JsonPrimitive(identity.bytes),
            "modelName" to JsonPrimitive(identity.metadata.name ?: UNAVAILABLE),
            "architecture" to JsonPrimitive(identity.metadata.architecture),
            "fileType" to JsonPrimitive(identity.metadata.fileType),
            "finetune" to JsonPrimitive(identity.metadata.finetune ?: "none"),
            "templateFamily" to JsonPrimitive(LlamaPinned.TEMPLATE_FAMILY),
            "templateSha256" to JsonPrimitive(identity.metadata.chatTemplateSha256 ?: UNAVAILABLE),
            "temperature" to JsonPrimitive(config.sampling.temperature),
            "topP" to JsonPrimitive(config.sampling.topP),
            "seedBase" to JsonPrimitive(seedBase),
            "nCtx" to JsonPrimitive(config.nCtx),
            "nBatch" to JsonPrimitive(config.nBatch),
            "backend" to JsonPrimitive(backend(config)),
            "mode" to JsonPrimitive(mode.label),
          )
        )
        .toString()

    internal fun sha256Of(path: Path): String {
      val digest = MessageDigest.getInstance("SHA-256")
      Files.newInputStream(path).use { input ->
        val buffer = ByteArray(1 shl 20)
        while (true) {
          val read = input.read(buffer)
          if (read < 0) break
          digest.update(buffer, 0, read)
        }
      }
      return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** The pinned temperature, recorded as the run set's requested temperature. */
    fun temperature(): Double = LlamaSampling().temperature.toDouble()

    private fun backend(config: LlamaConfig): String =
      if (config.gpuLayers > 0) LlamaPinned.BACKEND_APPLE else LlamaPinned.BACKEND_CPU
  }
}
