package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelRequest
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Sampling for one adapter. The defaults are the pinned values of `pinned.properties` (R-150). */
public data class LlamaSampling(
  val temperature: Float = 0.2f,
  val topP: Float = 0.95f,
  val seed: Int = 20260915,
)

/**
 * Everything the engine needs to open a model. The defaults are `pinned.properties` (R-150);
 * `PinnedDefaultsTest` fails if the two drift apart.
 */
public data class LlamaConfig(
  val modelPath: String,
  val nCtx: Int = 4096,
  val nBatch: Int = 512,
  /** 0 leaves llama.cpp's own default. */
  val threads: Int = 0,
  /** Metal offload on Apple hosts; 0 for the CPU backend Android uses. */
  val gpuLayers: Int = 999,
  val sampling: LlamaSampling = LlamaSampling(),
  /** Appended to the rendered prompt to suppress Qwen's thinking block. */
  val thinkingSuppressionPrefix: String = "<think>\n\n</think>\n\n",
)

/**
 * Process memory, not engine memory, and separated the way §6 asks: [rssCurrentBytes] is what the
 * process holds now, [rssHighWaterBytes] the lifetime high-water mark. Either is -1 where the host
 * does not expose it.
 */
public data class Footprint(val rssCurrentBytes: Long, val rssHighWaterBytes: Long)

/**
 * One loaded llama.cpp model and its context.
 *
 * Admission is non-queuing: one [AtomicReference] slot, claimed by compare-and-set. A second
 * concurrent generation is refused immediately with `llama_busy` rather than waiting, and [close]
 * claims the same slot with a terminal marker, so it is refused while a generation holds it and no
 * generation can start after it (design §3.2).
 */
public class LlamaEngine
internal constructor(
  internal val native: Native,
  internal val handle: Long,
  public val config: LlamaConfig,
  /** SHA-256 of the model file, hex; the identity string carries its first twelve characters. */
  public val modelDigest: String,
) {

  private val slot = AtomicReference<Any?>(null)

  /**
   * An adapter over this engine. [constrained] chooses grammar-constrained or free generation and
   * nothing else; both modes share the engine and the prompt.
   *
   * [sampling] defaults to the engine's own, and is a parameter because a run set loads the model
   * once and then wants one seed per attempt (R-168): the seed belongs to the generation, not to
   * the weights, and `pl_gen_start` takes it per generation.
   */
  public fun adapter(
    constrained: Boolean,
    sampling: LlamaSampling = config.sampling,
  ): LlamaAdapter = LlamaAdapter(this, constrained, sampling)

  /**
   * The exact prompt a generation sends for [messages]: the GGUF's embedded chat template, then
   * [LlamaConfig.thinkingSuppressionPrefix]. Null when the template did not render.
   */
  internal fun prompt(messages: List<ChatMessage>): ByteArray? =
    native
      .render(
        handle,
        Array(messages.size) { messages[it].role.encodeToByteArray() },
        Array(messages.size) { messages[it].content.encodeToByteArray() },
      )
      ?.plus(config.thinkingSuppressionPrefix.encodeToByteArray())

  /**
   * The prompt a generation of [request] in [constrained] mode sends, tools included: what
   * [LlamaProtocol.prepare] builds, through the GGUF's embedded chat template, as text. It lets a
   * harness read what the model is actually shown. Both modes send the same prompt; only the
   * grammar differs. Throws [IllegalStateException] when the template does not render.
   */
  internal fun renderRequestPrompt(request: ModelRequest, constrained: Boolean): String {
    val prepared = LlamaProtocol.prepare(request, constrained)
    return checkNotNull(prompt(prepared.messages)) { "the chat template did not render" }
      .decodeToString()
  }

  /** [renderRequestPrompt] for a tool-less request of [messages] under [instructions]. */
  internal fun renderPrompt(messages: List<Message>, instructions: String?): String =
    renderRequestPrompt(
      ModelRequest(instructions.orEmpty(), messages, tools = emptyList(), GenerationLimits()),
      constrained = false,
    )

  /** Process memory as the shim reads it. Cheap; safe during a generation. */
  public fun footprint(): Footprint {
    val values = native.footprint()
    return Footprint(values[0], values[1])
  }

  /**
   * Frees the context and the model. Idempotent. Throws [IllegalStateException] while a generation
   * is admitted: an engine freed underneath a live decode loop is a native crash, not an error.
   *
   * Once the slot is claimed as [CLOSED] the native release must happen: every later [close]
   * returns early, so a release skipped because the caller was cancelled before the hop to
   * `Dispatchers.IO` would be a permanent leak with nothing left to retry it. The claim and the
   * free are therefore one [NonCancellable] region, exactly as `SessionOwner.installAdapter` does
   * for a displaced handle (R-183).
   */
  public suspend fun close() {
    while (true) {
      when (slot.get()) {
        CLOSED -> return
        null ->
          if (slot.compareAndSet(null, CLOSED)) {
            withContext(NonCancellable) {
              withContext(Dispatchers.IO) { native.engineClose(handle) }
            }
            return
          }
        else ->
          throw IllegalStateException(
            "a generation is admitted on this engine; cancel it before closing"
          )
      }
    }
  }

  /** Claims the slot, or reports why it could not be claimed. */
  internal fun admit(generation: Any): Admission =
    when {
      slot.compareAndSet(null, generation) -> Admission.ADMITTED
      slot.get() === CLOSED -> Admission.CLOSED
      else -> Admission.BUSY
    }

  internal fun release(generation: Any) {
    slot.compareAndSet(generation, null)
  }

  internal enum class Admission {
    ADMITTED,
    BUSY,
    CLOSED,
  }

  public companion object {
    private val CLOSED = Any()

    /**
     * Loads [config]'s model on `Dispatchers.IO`, digesting the file on the way so the adapter's
     * identity names exactly the weights that answered.
     */
    public suspend fun load(config: LlamaConfig): LlamaEngine =
      open(JniNative, config, digestOf(config.modelPath))

    /**
     * `pl_engine_open` is blocking C that no cancellation can interrupt: once it has been entered
     * it returns a live handle whatever the caller does. Acquisition therefore runs under
     * [NonCancellable], and a caller that was cancelled while it blocked gets the handle freed here
     * — before its cancellation propagates — rather than leaking a model nobody owns.
     */
    internal suspend fun open(
      native: Native,
      config: LlamaConfig,
      modelDigest: String,
    ): LlamaEngine {
      val caller = currentCoroutineContext()
      return withContext(NonCancellable) {
        val status = IntArray(1)
        val handle =
          withContext(Dispatchers.IO) {
            native.engineOpen(
              config.modelPath.encodeToByteArray(),
              config.nCtx,
              config.nBatch,
              config.threads,
              config.gpuLayers,
              vocabOnly = false,
              status,
            )
          }
        // The status decides, never the handle's sign: a tagged heap pointer is a negative Long
        // and rejecting it would abandon a live engine (R-209).
        check(status[0] == PlCodes.OK && handle != 0L) {
          "llama.cpp could not open ${config.modelPath} (pl_engine_open returned ${status[0]})"
        }
        if (!caller.isActive) {
          withContext(Dispatchers.IO) { native.engineClose(handle) }
          caller.ensureActive()
        }
        LlamaEngine(native, handle, config, modelDigest)
      }
    }

    private suspend fun digestOf(modelPath: String): String =
      withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        File(modelPath).inputStream().use { input ->
          val buffer = ByteArray(1 shl 20)
          while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
          }
        }
        digest.digest().joinToString("") { byte -> "%02x".format(byte) }
      }
  }
}
