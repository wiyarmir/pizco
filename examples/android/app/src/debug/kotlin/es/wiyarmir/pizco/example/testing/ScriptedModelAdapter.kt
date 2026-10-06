package es.wiyarmir.pizco.example.testing

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.model.ModelIdentity
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import java.util.Collections
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The app's own scripted adapter. It copies the step vocabulary of `pizco-testing`'s
 * `ScriptedModelAdapter` — respond / fail / malformed / hang — deliberately rather than depending
 * on that module: only `pizco-core`, `pizco-model-http` and `pizco-model-llama` are published, so a
 * consumer cannot have it.
 *
 * It lives in `src/debug`, not in a test source set, because the debug test configuration
 * ([TestLaunch], design §4.2) drives the *installed app* with it: the black-box death test runs in
 * its own process and cannot hand the app an adapter. The JVM unit tests and the instrumented tests
 * compile against the debug variant, so they still see it; the release build compiles none of this
 * directory.
 */
sealed interface ScriptedStep {
  /** Streams [deltas], then completes with [response]. */
  data class Respond(val response: ModelResponse, val deltas: List<String> = emptyList()) :
    ScriptedStep

  data class Fail(val failure: ModelFailure, val afterDeltas: List<String> = emptyList()) :
    ScriptedStep

  /** Emits deltas then ends the flow with no terminal event (a protocol violation). */
  data class Malformed(val deltas: List<String> = listOf("{\"partial")) : ScriptedStep

  /** Suspends until cancelled. */
  data object Hang : ScriptedStep
}

class ScriptedModelAdapter(
  private val steps: List<ScriptedStep>,
  override val identity: ModelIdentity = ModelIdentity("scripted"),
  override val capabilities: ModelCapabilities =
    ModelCapabilities(structuredActions = true, streaming = true),
  /**
   * Called under the same lock that records the request, so an observer counts exactly what
   * [requests] holds. The death test needs the count *live*, from another process, and reading it
   * through a node the app draws is the only way in.
   */
  private val onRequest: (ModelRequest) -> Unit = {},
) : ModelAdapter {
  private val mutex = Mutex()
  private var index = 0
  // Appended under the mutex on the run's coroutine and read from a test's own thread, so the
  // list itself is synchronized: the same shape as the other append-only collectors in the suite.
  private val _requests = Collections.synchronizedList(mutableListOf<ModelRequest>())

  val requests: List<ModelRequest>
    get() = _requests.toList()

  override fun generate(request: ModelRequest): Flow<ModelEvent> = flow {
    val step = mutex.withLock {
      _requests += request
      onRequest(request)
      steps.getOrNull(index++)
    }
    if (step == null) {
      emit(
        ModelEvent.Failed(
          ModelFailure("script_exhausted", "script exhausted after ${steps.size} steps")
        )
      )
      return@flow
    }
    runStep(step)
  }

  private suspend fun FlowCollector<ModelEvent>.runStep(step: ScriptedStep) {
    when (step) {
      is ScriptedStep.Respond -> {
        step.deltas.forEach { emit(ModelEvent.TextDelta(it)) }
        emit(ModelEvent.Complete(step.response))
      }
      is ScriptedStep.Fail -> {
        step.afterDeltas.forEach { emit(ModelEvent.TextDelta(it)) }
        emit(ModelEvent.Failed(step.failure))
      }
      is ScriptedStep.Malformed -> step.deltas.forEach { emit(ModelEvent.TextDelta(it)) }
      is ScriptedStep.Hang -> awaitCancellation()
    }
  }

  companion object {
    /** A turn that answers with [text] and requests [calls]; no calls means a final answer. */
    fun respond(
      text: String,
      calls: List<ActionRequest> = emptyList(),
      deltas: List<String> = emptyList(),
    ): ScriptedStep =
      ScriptedStep.Respond(
        ModelResponse(
          text = text,
          actions = calls,
          finishReason = if (calls.isEmpty()) FinishReason.STOP else FinishReason.TOOL_CALLS,
        ),
        deltas = deltas,
      )

    fun fail(code: String, message: String, retryable: Boolean = false): ScriptedStep =
      ScriptedStep.Fail(ModelFailure(code, message, retryable))

    fun malformed(): ScriptedStep = ScriptedStep.Malformed()

    fun hang(): ScriptedStep = ScriptedStep.Hang

    /** Deterministic `add_item` call; the caller supplies both ids, so nothing is random. */
    fun addItem(
      name: String,
      quantity: Int,
      requestId: String,
      actionId: String = "action-$requestId",
      argumentOrder: List<String> = listOf("name", "quantity", "request_id"),
    ): ActionRequest =
      ActionRequest(
        ActionId(actionId),
        "add_item",
        buildJsonObject {
          argumentOrder.forEach { key ->
            when (key) {
              "name" -> put("name", JsonPrimitive(name))
              "quantity" -> put("quantity", JsonPrimitive(quantity))
              "request_id" -> put("request_id", JsonPrimitive(requestId))
              else -> error("unknown add_item argument $key")
            }
          }
        },
      )

    fun listItems(actionId: String = "action-list"): ActionRequest =
      ActionRequest(ActionId(actionId), "list_items", buildJsonObject {})
  }
}
