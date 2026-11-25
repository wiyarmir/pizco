package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.model.ModelIdentity
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.model.Usage
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What the adapter rejected, in the order it rejected it.
 *
 * Core repairs an invalid envelope from the finish reason alone; the reason *why* it was invalid is
 * not part of `ModelResponse`, and the evaluation grader needs it to tell a grammar violation from
 * a truncation. An append-only, thread-safe collector, per adapter, per design §2.1.
 */
public class LlamaDiagnostics {

  /** [output] is the engine's own output, trimmed to [OUTPUT_LIMIT] characters. */
  public data class Rejection(val reason: String, val output: String)

  /**
   * Why one generation's decode loop left, as the shim decided it (R-225).
   *
   * [DEADLINE] and [CANCELLED_BY_HOST] are the distinction the shim exists to make: the adapter
   * raises the shim's cancel flag for a cancellation the host asked for **and** for the one core's
   * own `withTimeoutOrNull` produces when the run's wall budget runs out, so the flag alone cannot
   * say which happened. The generation's own deadline can, and the shim tests it first.
   */
  public enum class StopCause {
    /** The model emitted an end-of-generation token. */
    EOS,
    /** `maxOutputTokens`, or the context, was reached. */
    LENGTH,
    /** The generation's own wall deadline had passed. Nobody's cancellation; a budget. */
    DEADLINE,
    /** Cancellation was requested while the generation still had wall budget left. */
    CANCELLED_BY_HOST;

    internal companion object {
      fun of(stopReason: Int): StopCause =
        when (stopReason) {
          PlCodes.STOP_LENGTH -> LENGTH
          PlCodes.STOP_DEADLINE -> DEADLINE
          PlCodes.STOP_CANCELLED -> CANCELLED_BY_HOST
          else -> EOS
        }
    }
  }

  /**
   * What one generation's decode loop did, in the terms design §6.4 measures.
   *
   * The loop is the only place these are knowable: one `pl_gen_step` is one sampled token, the
   * first of them also processes the prompt, and `pl_gen_prompt_tokens` states what the rendered
   * prompt tokenised to. [promptTokens] with the engine's `nCtx` is the context occupancy.
   *
   * - [firstTokenNanos]: generate start (the adapter's own entry, before the request is prepared or
   *   the prompt rendered) to the return of the first `pl_gen_step`, which is prompt processing
   *   plus the first sampled token.
   * - [decodeNanos]: that first step's return to the loop's exit — decode wall time, excluding
   *   prompt processing, which is what a decode rate divides [tokensGenerated] by.
   * - [stop]: why the loop left, the shim's own verdict.
   * - [constrained]: whether the adapter that ran it was grammar-constrained.
   */
  public data class GenerationStats(
    val promptTokens: Int,
    val tokensGenerated: Int,
    val firstTokenNanos: Long?,
    val decodeNanos: Long?,
    val stop: StopCause,
    val constrained: Boolean,
  ) {
    /**
     * The loop left because a cancellation was **asked for**, so the figures describe a partial
     * generation.
     *
     * A generation that ran out of the run's wall budget is [StopCause.DEADLINE] and is **not**
     * cancelled: reading it as one turned every budget exhaustion into an engine that looked
     * cancelled, which is the defect R-225 names.
     */
    public val cancelled: Boolean
      get() = stop == StopCause.CANCELLED_BY_HOST
  }

  private val recorded = CopyOnWriteArrayList<Rejection>()

  private val generations = CopyOnWriteArrayList<GenerationStats>()

  private val _firstTokens = MutableStateFlow(0)

  public fun rejections(): List<Rejection> = recorded.toList()

  /** Every generation this adapter ran, oldest first. */
  public fun generations(): List<GenerationStats> = generations.toList()

  /** The most recent generation's statistics, or null before the first one finished its loop. */
  public val lastGeneration: GenerationStats?
    get() = generations.lastOrNull()

  /**
   * How many generations of this adapter have returned their **first sampled native token** (design
   * §6.3's `after_first_native_token` trigger).
   *
   * It is raised inside the decode loop, at the return of the first `pl_gen_step`, before any
   * envelope has been parsed and whatever the envelope turns out to be: a `call` or an `ask_user`
   * response never produces a `TextDelta`, so a host that waits for visible text is not waiting for
   * native progress at all. The count is generation-scoped — a host awaits `>= n` for the n-th
   * generation of this adapter — which needs no buffering, no replay and no subscription race.
   */
  public val firstTokens: StateFlow<Int> = _firstTokens.asStateFlow()

  /** Awaits the first sampled native token of the [ordinal]-th generation of this adapter. */
  public suspend fun awaitFirstToken(ordinal: Int = 1) {
    firstTokens.first { it >= ordinal }
  }

  internal fun recordFirstToken() {
    _firstTokens.update { it + 1 }
  }

  internal fun record(reason: String, output: String) {
    recorded.add(Rejection(reason, output.take(OUTPUT_LIMIT)))
  }

  internal fun record(stats: GenerationStats) {
    generations.add(stats)
  }

  private companion object {
    const val OUTPUT_LIMIT = 2_000
  }
}

/**
 * The `ModelAdapter` over one [LlamaEngine].
 *
 * The generation loop is blocking native code, so it runs on `Dispatchers.IO` in a coroutine of its
 * own and hands events back through a channel. Coroutine cancellation therefore does not simply
 * abandon the waiter: it raises the shim's cancel flag and then *awaits the loop's exit* before the
 * flow completes, so the native context is free by the time the caller resumes.
 */
public class LlamaAdapter
internal constructor(
  private val engine: LlamaEngine,
  private val constrained: Boolean,
  private val sampling: LlamaSampling = engine.config.sampling,
) : ModelAdapter {

  private val instance = UUID.randomUUID().toString().take(8)
  private val actions = AtomicLong()

  /** The decode reasons behind this adapter's `LENGTH` and `ERROR` completions. */
  public val diagnostics: LlamaDiagnostics = LlamaDiagnostics()

  override val identity: ModelIdentity =
    ModelIdentity(
      "llama:${engine.modelDigest.take(12)}:${if (constrained) "constrained" else "unconstrained"}"
    )

  override val capabilities: ModelCapabilities =
    ModelCapabilities(structuredActions = true, streaming = true)

  override fun generate(request: ModelRequest): Flow<ModelEvent> = flow {
    // Generate start, as design §6.4 defines it: the adapter's own entry, before the request is
    // prepared or the prompt rendered. Every timing below is relative to it, and it is taken here
    // rather than in the loop so both bindings measure the same span.
    val startedAt = System.nanoTime()
    // The generation's deadline is anchored here, on the shim's own clock, and not at `genStart`
    // below: `limits.deadline` is what remained of the run's wall budget when core handed the
    // request over, and the prompt render and tokenisation that follow are spent inside that
    // budget. Anchoring after them displaced the shim's deadline past core's own
    // `withTimeoutOrNull`, so the shim's deadline could never fire first and PL_STOP_DEADLINE was
    // unreachable in an agentic run (R-225).
    val deadlineAnchorNanos = engine.native.nowNanos()
    val prepared = LlamaProtocol.prepare(request, constrained)
    val deadlineNanos =
      prepared.remaining?.let { deadlineAnchorNanos + it.inWholeNanoseconds } ?: 0L
    val generation = Generation(engine.native)
    when (engine.admit(generation)) {
      LlamaEngine.Admission.BUSY -> {
        emit(failed(LlamaCodes.BUSY, "a generation is already admitted", retryable = true))
        return@flow
      }
      LlamaEngine.Admission.CLOSED -> {
        emit(failed(LlamaCodes.NATIVE_ERROR, "the engine is closed"))
        return@flow
      }
      LlamaEngine.Admission.ADMITTED -> Unit
    }

    val events = Channel<ModelEvent>(Channel.UNLIMITED)
    val loop =
      CoroutineScope(Dispatchers.IO).launch {
        try {
          runGeneration(prepared, request, generation, events, startedAt, deadlineNanos)
        } catch (cancellation: CancellationException) {
          throw cancellation
        } catch (failure: Throwable) {
          // Reported rather than rethrown: the loop is not the collector's child, so a rethrow
          // would reach the default handler as an uncaught exception instead of the caller.
          events.trySend(
            ModelEvent.Failed(
              ModelFailure(
                LlamaCodes.NATIVE_ERROR,
                failure.message ?: failure::class.simpleName.orEmpty(),
                cause = failure,
              )
            )
          )
        } finally {
          generation.free()
          events.close()
        }
      }
    try {
      for (event in events) emit(event)
    } finally {
      // Cancellation reaches here as well as normal completion. Raise the flag, then wait for the
      // native loop to leave, so the flow never completes before the generation is released.
      withContext(NonCancellable) {
        generation.requestCancel()
        loop.join()
        engine.release(generation)
      }
    }
  }

  private suspend fun runGeneration(
    prepared: PreparedRequest,
    request: ModelRequest,
    generation: Generation,
    events: SendChannel<ModelEvent>,
    startedAt: Long,
    deadlineNanos: Long,
  ) {
    val native = engine.native
    val rendered =
      native.render(
        engine.handle,
        Array(prepared.messages.size) { prepared.messages[it].role.encodeToByteArray() },
        Array(prepared.messages.size) { prepared.messages[it].content.encodeToByteArray() },
      )
    if (rendered == null) {
      events.send(failed(LlamaCodes.NATIVE_ERROR, "the chat template did not render"))
      return
    }

    val status = IntArray(1)
    val handle =
      native.genStart(
        engine.handle,
        rendered + engine.config.thinkingSuppressionPrefix.encodeToByteArray(),
        prepared.grammar?.encodeToByteArray(),
        prepared.maxOutputTokens ?: 0,
        deadlineNanos,
        sampling.temperature,
        sampling.topP,
        sampling.seed,
        status,
      )
    // As in LlamaEngine.open: the status decides, never the handle's sign (R-209).
    if (status[0] != PlCodes.OK || handle == 0L) {
      events.send(startFailure(status[0]))
      return
    }
    generation.publish(handle)

    val extractor = LlamaProtocol.Extractor()
    val assembler = Utf8Assembler()
    val output = StringBuilder()
    val piece = ByteArray(PIECE_BYTES)
    var firstTokenAt = 0L
    var tokens = 0
    try {
      while (true) {
        val bytes = native.genStep(handle, piece)
        if (bytes == PlCodes.STEP_FINISHED) break
        if (bytes < 0) {
          events.send(failed(LlamaCodes.NATIVE_ERROR, "pl_gen_step returned $bytes"))
          return
        }
        // One returned step is one sampled token; the first also processed the prompt.
        if (firstTokenAt == 0L) {
          firstTokenAt = System.nanoTime()
          // Native progress, announced where it happens: this is the only moment the shim has
          // actually decoded something, and it is what design §6.3's cancellation trigger names.
          diagnostics.recordFirstToken()
        }
        tokens++
        // bytes == 0 is a token that rendered as nothing, not the end of the stream.
        if (bytes > 0) emitText(assembler.feed(piece, bytes), output, extractor, events)
      }
    } finally {
      // Recorded on every exit, including the error return above and a cancelled loop: a record
      // that says nothing about a generation that happened would be the wrong kind of silence.
      diagnostics.record(
        LlamaDiagnostics.GenerationStats(
          promptTokens = native.genPromptTokens(handle),
          tokensGenerated = tokens,
          firstTokenNanos = if (firstTokenAt == 0L) null else firstTokenAt - startedAt,
          decodeNanos = if (firstTokenAt == 0L) null else System.nanoTime() - firstTokenAt,
          stop = LlamaDiagnostics.StopCause.of(native.genStopReason(handle)),
          constrained = constrained,
        )
      )
    }
    emitText(assembler.finish(), output, extractor, events)
    extractor.finish()

    // A cancelled generation has no terminal event: the flow is being cancelled around it.
    val reason = native.genStopReason(handle)
    if (reason == PlCodes.STOP_CANCELLED || generation.cancelRequested()) return
    if (reason == PlCodes.STOP_DEADLINE) {
      events.send(failed(LlamaCodes.DEADLINE, "the run's remaining wall time elapsed"))
    } else {
      events.send(terminal(output.toString(), request, reason == PlCodes.STOP_LENGTH))
    }
  }

  private suspend fun emitText(
    text: String,
    output: StringBuilder,
    extractor: LlamaProtocol.Extractor,
    events: SendChannel<ModelEvent>,
  ) {
    if (text.isEmpty()) return
    output.append(text)
    extractor.feed(text)?.let { events.send(ModelEvent.TextDelta(it)) }
  }

  /** The §2.1 mapping: a repairable envelope violation is a completion, never a failure. */
  private fun terminal(
    output: String,
    request: ModelRequest,
    stoppedOnLength: Boolean,
  ): ModelEvent =
    when (val decoded = LlamaProtocol.decode(output, request, stoppedOnLength, ::mintActionId)) {
      is DecodeResult.Response -> ModelEvent.Complete(decoded.response.copy(usage = usage()))
      is DecodeResult.Truncated -> {
        diagnostics.record(decoded.reason, output)
        ModelEvent.Complete(ModelResponse("", finishReason = FinishReason.LENGTH, usage = usage()))
      }
      is DecodeResult.Invalid -> {
        diagnostics.record(decoded.reason, output)
        ModelEvent.Complete(ModelResponse("", finishReason = FinishReason.ERROR, usage = usage()))
      }
    }

  /** The token counts of the generation just recorded, which is the one being completed. */
  private fun usage(): Usage? =
    diagnostics.lastGeneration?.let { Usage(it.promptTokens, it.tokensGenerated) }

  private fun startFailure(code: Int): ModelEvent =
    when (code) {
      PlCodes.E_BUSY -> failed(LlamaCodes.BUSY, "the shim is already generating", retryable = true)
      PlCodes.E_CONTEXT_OVERFLOW ->
        failed(
          LlamaCodes.CONTEXT_OVERFLOW,
          "the rendered prompt does not fit in n_ctx minus maxOutputTokens",
        )
      PlCodes.E_GRAMMAR -> failed(LlamaCodes.NATIVE_ERROR, "llama.cpp rejected the grammar")
      else -> failed(LlamaCodes.NATIVE_ERROR, "pl_gen_start returned $code")
    }

  private fun failed(code: String, message: String, retryable: Boolean = false): ModelEvent.Failed =
    ModelEvent.Failed(ModelFailure(code, message, retryable = retryable))

  private fun mintActionId(): ActionId = ActionId("act_${instance}_${actions.incrementAndGet()}")

  /**
   * One generation's native handle and its cancel state.
   *
   * The collector's `finally` and the decode loop run on different threads, and a cancel can arrive
   * before `pl_gen_start` has even returned a handle. A coroutine [Mutex] guards the three short
   * transitions — publish, cancel, free — so a cancel never reaches a freed handle and a cancel
   * raised before the handle existed is applied the moment it does. The long decode loop runs
   * outside the lock, which is the whole point: it must remain cancellable.
   */
  private class Generation(private val native: Native) {
    private val lifecycle = Mutex()
    private var handle = 0L
    private var cancelled = false
    private var freed = false

    suspend fun publish(value: Long) = lifecycle.withLock {
      handle = value
      if (cancelled) native.genCancel(value)
    }

    suspend fun requestCancel() = lifecycle.withLock {
      cancelled = true
      if (handle != 0L && !freed) native.genCancel(handle)
    }

    suspend fun cancelRequested(): Boolean = lifecycle.withLock { cancelled }

    suspend fun free() = lifecycle.withLock {
      if (handle != 0L && !freed) {
        freed = true
        native.genFree(handle)
      }
    }
  }

  private companion object {
    /** llama.cpp's own piece buffer is 512 bytes; no token piece exceeds it. */
    const val PIECE_BYTES = 512
  }
}
