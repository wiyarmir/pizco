package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.model.ModelCapabilities

/** One emission, expressed the way a Swift producer would write it. */
internal typealias Emission = (ModelEmitter, EmitAck) -> Unit

internal fun delta(text: String): Emission = { emitter, ack -> emitter.textDelta(text, ack) }

internal fun complete(responseJson: String): Emission = { emitter, ack ->
  emitter.complete(responseJson, ack)
}

internal fun fail(code: String, message: String, retryable: Boolean): Emission = { emitter, ack ->
  emitter.fail(code, message, retryable, ack)
}

internal fun hostCancelled(): Emission = { emitter, ack -> emitter.cancelled(ack) }

internal fun capabilities(structuredActions: Boolean = true, streaming: Boolean = true) =
  ModelCapabilities(structuredActions, streaming)

/** Counts how often a host token was cancelled. */
internal class EmissionToken : HostCancelToken {
  var cancellations: Int = 0
    private set

  override fun cancel() {
    cancellations++
  }
}

/**
 * A well-behaved Swift-style producer, written in Kotlin: it emits one step, waits for that step's
 * acknowledgement, and only then emits the next. It keeps going after a rejection too, so a test
 * can see what the facade answers once the generation is over.
 */
internal class ChainHandler(
  private val steps: List<Emission>,
  private val token: HostCancelToken? = null,
) : ModelAdapterHandler {
  /** `"accepted"` or `"rejected:<reason>"`, in the order the facade answered. */
  val outcomes: MutableList<String> = mutableListOf()

  /** How many steps have been handed to the emitter. */
  var emitted: Int = 0
    private set

  var requestJson: String? = null
    private set

  var emitter: ModelEmitter? = null
    private set

  var starts: Int = 0
    private set

  override fun startGenerate(requestJson: String, emitter: ModelEmitter): HostCancelToken? {
    this.requestJson = requestJson
    this.emitter = emitter
    starts++
    emitNext()
    return token
  }

  private fun emitNext() {
    val index = emitted
    if (index >= steps.size) return
    emitted = index + 1
    val ack =
      object : EmitAck {
        override fun accepted() = settle("accepted")

        override fun rejected(reason: String) = settle("rejected:$reason")
      }
    steps[index](emitter!!, ack)
  }

  private fun settle(outcome: String) {
    outcomes += outcome
    emitNext()
  }
}

/** Records what one emission was answered, without emitting anything else. */
internal class RecordingAck : EmitAck {
  val outcomes: MutableList<String> = mutableListOf()

  override fun accepted() {
    outcomes += "accepted"
  }

  override fun rejected(reason: String) {
    outcomes += "rejected:$reason"
  }
}
