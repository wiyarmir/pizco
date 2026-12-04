package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.model.ModelAdapter as CoreModelAdapter
import es.wiyarmir.pizco.model.ModelCapabilities as CoreModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent as CoreModelEvent
import es.wiyarmir.pizco.model.ModelFailure as CoreModelFailure
import es.wiyarmir.pizco.model.ModelIdentity as CoreModelIdentity
import es.wiyarmir.pizco.model.ModelRequest as CoreModelRequest
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.SerializationException

/**
 * Model adapters (spec §2.7).
 *
 * A [ModelAdapterHandle] is caller-owned: it is created before the sessions that use it and
 * [ModelAdapterHandle.close]d after the last of them is done. Nothing here exposes a `pizco-core`
 * or Ktor type on the Swift boundary.
 */
public class ModelAdapterHandle
internal constructor(
  internal val core: CoreModelAdapter,
  /**
   * Tool names this adapter uses for itself. A registry that declares one of them collides with the
   * adapter, which is checked when the session is opened (spec §2.4) — not by the registry, which
   * knows nothing about the adapter it will be paired with.
   */
  public val reservedToolNames: List<String>,
  /**
   * Where this adapter's late emissions are counted. `Pizco.createSession` binds it to the
   * session's counter so they land on the run that was generating (R-86).
   */
  internal val lateCompletions: LateCompletionCounter,
  private val onClose: () -> Unit,
) {
  /** The adapter's stable identity. Never contains a credential. */
  public val identity: String
    get() = core.identity.id

  @OptIn(ExperimentalAtomicApi::class) private val closed = AtomicBoolean(false)

  /** Releases whatever the adapter owns (an HTTP client, say). Idempotent. */
  @OptIn(ExperimentalAtomicApi::class)
  public fun close() {
    if (closed.compareAndSet(false, true)) onClose()
  }
}

/**
 * Exactly one of [handle] and [error] is present. [error] is a human-readable reason the adapter
 * could not be built; a rejected call built nothing, so there is nothing to close.
 */
public class AdapterOutcome(public val handle: ModelAdapterHandle?, public val error: String?)

/** Constructors for the adapters the facade offers. */
public object Adapters {
  /**
   * An OpenAI-compatible chat-completions adapter over Ktor's Darwin engine.
   *
   * The handle owns the HTTP client it creates, and [ModelAdapterHandle.close] closes it. [apiKey]
   * reaches only the request's `Authorization` header: it is never part of [identity], a log line
   * or a `toString`.
   *
   * [baseUrl] and [model] must not be blank. They are validated **before** anything is built, so a
   * blank one is an [AdapterOutcome] with an error and no client, never a Kotlin exception crossing
   * into Swift (which, from a function that is not `@Throws`, terminates the process).
   *
   * [imageInput] is what the host knows the configured model accepts; the endpoint cannot be asked.
   * Null means a message with an image is refused at send; a negative limit is an error, checked
   * with the others before anything is built.
   */
  public fun http(
    baseUrl: String,
    model: String,
    apiKey: String?,
    temperature: Double?,
    seed: Int?,
    imageInput: HostImageInput? = null,
  ): AdapterOutcome {
    if (baseUrl.isBlank()) return AdapterOutcome(null, "baseUrl must not be blank")
    if (model.isBlank()) return AdapterOutcome(null, "model must not be blank")
    imageInput?.invalidReason()?.let {
      return AdapterOutcome(null, it)
    }
    val config =
      OpenAiChatConfig(
        baseUrl = baseUrl,
        model = model,
        apiKey = apiKey,
        temperature = temperature,
        seed = seed,
        imageInput = imageInput?.toCore(),
      )
    val client = HttpClient(Darwin)
    return AdapterOutcome(
      ModelAdapterHandle(
        core = OpenAiChatAdapter(client, config),
        reservedToolNames = listOf(config.askUserToolName),
        lateCompletions = LateCompletionCounter(),
        onClose = { client.close() },
      ),
      null,
    )
  }

  /**
   * An adapter implemented by the host (spec §2.7): a bring-your-own-inference production
   * capability, and what makes a deterministic Swift test double possible without a second
   * framework.
   *
   * [structuredActions] and [streaming] are core's capability flags. [reservedToolNames] are the
   * names the handler uses for itself, if any. [imageInput] is the image input the handler accepts;
   * null refuses a message with an image at send. There is no error channel here, so a negative
   * limit is read as 0 and every image sent fails `image_limit_exceeded` (R-492). The handle owns
   * nothing, so `close()` is a no-op.
   */
  public fun host(
    handler: ModelAdapterHandler,
    identity: String,
    structuredActions: Boolean,
    streaming: Boolean,
    reservedToolNames: List<String>,
    imageInput: HostImageInput? = null,
  ): ModelAdapterHandle {
    val counter = LateCompletionCounter()
    return ModelAdapterHandle(
      core =
        HostModelAdapter(
          handler = handler,
          identity = identity,
          capabilities = CoreModelCapabilities(structuredActions, streaming, imageInput?.toCore()),
          lateEmissions = counter,
        ),
      reservedToolNames = reservedToolNames,
      lateCompletions = counter,
      onClose = {},
    )
  }
}

/**
 * How the facade answers one emission. Exactly one of the two methods is called for every emission,
 * possibly on another thread and possibly long after the emission returned.
 *
 * A producer **must await its acknowledgement before emitting again**: that is the whole of the
 * backpressure protocol. Emitting while an emission is still unacknowledged is refused immediately
 * with [rejected] `"overrun"` and the event is dropped.
 *
 * [rejected] reasons, all of them meaning the event was **not** delivered:
 * - `"overrun"` — another emission was still unacknowledged.
 * - `"after_terminal"` — a terminal event had already been delivered.
 * - `"cancelled"` — the run cancelled this generation.
 * - `"closed"` — the generation is over.
 */
public interface EmitAck {
  public fun accepted()

  public fun rejected(reason: String)
}

/** What a [ModelAdapterHandler] emits during one generation. */
public interface ModelEmitter {
  public fun textDelta(text: String, ack: EmitAck)

  /**
   * The terminal success. [responseJson] is a `ModelResponse` in the facade's canonical encoding;
   * one the facade cannot decode still ends the generation, as a `host_response_malformed` model
   * failure whose code is part of the message the run's owner sees, not a separate field.
   */
  public fun complete(responseJson: String, ack: EmitAck)

  /**
   * The terminal failure.
   *
   * Core folds every model failure into one run failure: the run's owner sees `model_error` with
   * [message]. [code] and [retryable] are recorded on the model event for adapters and diagnostics
   * that read them, and neither reaches the run's failure code. Put anything the caller must see in
   * [message].
   */
  public fun fail(code: String, message: String, retryable: Boolean, ack: EmitAck)

  /**
   * The host abandoned this generation. It is reported as a **model failure** (`model_cancelled`),
   * not as a cancellation of a run its owner never cancelled; `retryable = true` is recorded for
   * adapters that inspect it, and the run's owner sees `model_error` with the message.
   */
  public fun cancelled(ack: EmitAck)
}

/**
 * A model adapter authored by the host (spec §2.7). [startGenerate] is start / emitter / cancel
 * token, never a `suspend` method Swift cannot cancel; the returned token is cancelled when the run
 * cancels the generation.
 *
 * [requestJson] is a versioned `HostModelRequest` (`format` 2): instructions, the message history,
 * the tool specs with their JSON schemas, the generation limits, the repair hint and the resolved
 * bytes of every image the messages reference, base64 in `images`.
 */
public interface ModelAdapterHandler {
  public fun startGenerate(requestJson: String, emitter: ModelEmitter): HostCancelToken?
}

/** Buffer capacity of one generation, in events (spec §2.7). */
internal const val HOST_MODEL_BUFFER: Int = 16

internal const val REASON_OVERRUN: String = "overrun"
internal const val REASON_AFTER_TERMINAL: String = "after_terminal"
internal const val REASON_CANCELLED: String = "cancelled"
internal const val REASON_CLOSED: String = "closed"

/** Failure code for a host that reported its own generation cancelled. */
internal const val HOST_MODEL_CANCELLED: String = "model_cancelled"

/**
 * Core's `ModelAdapter` over a Swift-authored [ModelAdapterHandler].
 *
 * `generate` is a `channelFlow` of capacity [HOST_MODEL_BUFFER] fused by `buffer`, with exactly one
 * in-flight sender per generation. The acknowledged emitter ([AckedEmitter]) is lossless by
 * construction: an event is acknowledged only after the suspending `send` that delivered it
 * returned, so a producer that awaits its acknowledgement runs at the collector's pace.
 */
internal class HostModelAdapter(
  private val handler: ModelAdapterHandler,
  identity: String,
  override val capabilities: CoreModelCapabilities,
  /**
   * Counts emissions refused because the generation was already over. The adapter handle hands in
   * the counter it also exposes to `Pizco.createSession`, which binds it to the session's counter,
   * so a refusal lands on the run that was generating (R-86).
   */
  internal val lateEmissions: LateCompletionCounter = LateCompletionCounter(),
) : CoreModelAdapter {
  override val identity: CoreModelIdentity = CoreModelIdentity(identity)

  override fun generate(request: CoreModelRequest): Flow<CoreModelEvent> = channelFlow {
    val emitter = AckedEmitter(lateEmissions)
    val slot = CancelTokenSlot()
    try {
      slot.install(handler.startGenerate(encodeHostRequest(request), emitter))
      emitter.pump(this)
    } catch (cancellation: CancellationException) {
      // The run cancelled the generation: tell the host, and release a parked producer.
      emitter.markCancelled()
      slot.cancel()
      throw cancellation
    } finally {
      emitter.markClosed()
    }
  }
    .buffer(HOST_MODEL_BUFFER)
}

/** What the emitter does with an emission, decided by its own state. */
private enum class EmitterState {
  OPEN,
  TERMINAL,
  CANCELLED,
  CLOSED,
}

/** One emission waiting for the sender coroutine. */
private class Pending(val event: CoreModelEvent, val terminal: Boolean, val ack: EmitAck)

/**
 * The acknowledged emitter of spec §2.7.
 *
 * One pending pair at a time, behind an atomic slot. An emission arriving while the slot is taken
 * is refused with `"overrun"` and nothing is allocated for it; otherwise the pair goes into the
 * slot and the single sender coroutine is woken through a conflated channel. The sender `send`s the
 * event (suspending until the bounded buffer has room), clears the slot and only then acknowledges
 * it — clearing first so a producer resumed by its acknowledgement can emit again without racing
 * its own slot.
 */
@OptIn(ExperimentalAtomicApi::class)
private class AckedEmitter(private val lateEmissions: LateCompletionCounter) : ModelEmitter {
  private val state = AtomicReference(EmitterState.OPEN)
  private val pending = AtomicReference<Pending?>(null)
  private val wake = Channel<Unit>(Channel.CONFLATED)

  override fun textDelta(text: String, ack: EmitAck) {
    offer(CoreModelEvent.TextDelta(text), terminal = false, ack = ack)
  }

  override fun complete(responseJson: String, ack: EmitAck) {
    offer(decodeComplete(responseJson), terminal = true, ack = ack)
  }

  override fun fail(code: String, message: String, retryable: Boolean, ack: EmitAck) {
    offer(
      CoreModelEvent.Failed(CoreModelFailure(code, message, retryable)),
      terminal = true,
      ack = ack,
    )
  }

  override fun cancelled(ack: EmitAck) {
    offer(
      CoreModelEvent.Failed(
        CoreModelFailure(
          HOST_MODEL_CANCELLED,
          "host adapter reported cancellation",
          retryable = true,
        )
      ),
      terminal = true,
      ack = ack,
    )
  }

  private fun offer(event: CoreModelEvent, terminal: Boolean, ack: EmitAck) {
    val before = state.load()
    if (before != EmitterState.OPEN) return refuse(ack, before)
    if (pending.load() != null) return ack.rejected(REASON_OVERRUN)
    val pair = Pending(event, terminal, ack)
    if (!pending.compareAndSet(null, pair)) return ack.rejected(REASON_OVERRUN)
    // A state change racing with the store above must not strand the pair in the slot: whoever
    // still holds it answers the producer.
    val after = state.load()
    if (after != EmitterState.OPEN && pending.compareAndSet(pair, null)) return refuse(ack, after)
    wake.trySend(Unit)
  }

  private fun refuse(ack: EmitAck, state: EmitterState) {
    lateEmissions.increment()
    ack.rejected(
      when (state) {
        EmitterState.TERMINAL -> REASON_AFTER_TERMINAL
        EmitterState.CANCELLED -> REASON_CANCELLED
        EmitterState.CLOSED -> REASON_CLOSED
        EmitterState.OPEN -> REASON_CLOSED // unreachable: `offer` only refuses a closed state
      }
    )
  }

  /** The single sender. Returns once a terminal event has been delivered and acknowledged. */
  suspend fun pump(scope: ProducerScope<CoreModelEvent>) {
    while (true) {
      wake.receive()
      // A conflated wake-up can outlive the pair that caused it; the slot is the truth.
      val pair = pending.load() ?: continue
      scope.send(pair.event)
      if (pair.terminal) state.store(EmitterState.TERMINAL)
      pending.store(null)
      pair.ack.accepted()
      if (pair.terminal) return
    }
  }

  fun markCancelled() {
    state.store(EmitterState.CANCELLED)
    // The window this closes is between the slot being cleared and `ack.accepted()` being called:
    // a cancellation landing there acknowledges an event whose buffer is about to die with the
    // generation, so the collector will never see it. Between `send` returning and the clear the
    // pair is still in the slot, so it is this same refusal that answers the producer.
    pending.exchange(null)?.ack?.rejected(REASON_CANCELLED)
  }

  fun markClosed() {
    // `TERMINAL` and `CANCELLED` are both sticky: what the generation ended *as* is more useful to
    // a host than "it ended", and it must not depend on whether the emission raced the shutdown.
    // `CLOSED` is therefore only ever reached from `OPEN` — a generation torn down before any
    // terminal was delivered.
    state.compareAndSet(EmitterState.OPEN, EmitterState.CLOSED)
    pending.exchange(null)?.ack?.rejected(reasonOf(state.load()))
    wake.close()
  }

  private fun reasonOf(state: EmitterState): String =
    when (state) {
      EmitterState.CANCELLED -> REASON_CANCELLED
      EmitterState.TERMINAL -> REASON_AFTER_TERMINAL
      else -> REASON_CLOSED
    }

  private fun decodeComplete(responseJson: String): CoreModelEvent =
    try {
      CoreModelEvent.Complete(decodeHostResponse(responseJson))
    } catch (failure: SerializationException) {
      malformed(failure.message)
    } catch (failure: IllegalArgumentException) {
      malformed(failure.message)
    }

  /**
   * Core keeps only a model failure's message, so the code is repeated in the message: it is the
   * only part of it the run's owner will ever read.
   */
  private fun malformed(message: String?): CoreModelEvent =
    CoreModelEvent.Failed(
      CoreModelFailure(
        HOST_RESPONSE_MALFORMED,
        "$HOST_RESPONSE_MALFORMED: ${message ?: "the host's response could not be decoded"}",
        retryable = false,
      )
    )
}
