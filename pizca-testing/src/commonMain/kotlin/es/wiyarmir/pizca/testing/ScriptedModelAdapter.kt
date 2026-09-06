package es.wiyarmir.pizca.testing

import es.wiyarmir.pizca.ActionId
import es.wiyarmir.pizca.ActionRequest
import es.wiyarmir.pizca.model.FinishReason
import es.wiyarmir.pizca.model.ModelAdapter
import es.wiyarmir.pizca.model.ModelCapabilities
import es.wiyarmir.pizca.model.ModelEvent
import es.wiyarmir.pizca.model.ModelFailure
import es.wiyarmir.pizca.model.ModelIdentity
import es.wiyarmir.pizca.model.ModelRequest
import es.wiyarmir.pizca.model.ModelResponse
import kotlin.time.Duration
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

public sealed interface ScriptedStep {
    /** Streams deltas (if given) then completes with the response. */
    public data class Respond(val response: ModelResponse, val deltas: List<String> = emptyList(), val delay: Duration = Duration.ZERO) :
        ScriptedStep

    public data class Fail(val failure: ModelFailure, val afterDeltas: List<String> = emptyList()) : ScriptedStep

    /** Emits deltas then completes the flow WITHOUT a Complete event (protocol violation). */
    public data class Malformed(val deltas: List<String> = listOf("{\"partial")) : ScriptedStep

    /** Suspends until cancelled (awaitCancellation). */
    public data object Hang : ScriptedStep

    /** Dynamic step: decides based on the request. */
    public class Dynamic(public val block: suspend (ModelRequest) -> ScriptedStep) : ScriptedStep
}

/**
 * Not thread-safe beyond the internal Mutex guarding the step index: concurrent calls to [generate]
 * are serialized one at a time as each collector consumes the next step, but nothing beyond that mutex
 * protects [requests]/[exhausted] from concurrent mutation by unrelated code.
 */
public class ScriptedModelAdapter(
    private val steps: List<ScriptedStep>,
    override val identity: ModelIdentity = ModelIdentity("scripted"),
    override val capabilities: ModelCapabilities = ModelCapabilities(structuredActions = true, streaming = true),
) : ModelAdapter {
    private val mutex = Mutex()
    private var index = 0
    private val _requests = mutableListOf<ModelRequest>()
    private var _exhausted = false

    public val requests: List<ModelRequest> get() = _requests
    public val exhausted: Boolean get() = _exhausted

    override fun generate(request: ModelRequest): Flow<ModelEvent> =
        flow {
            mutex.withLock { _requests.add(request) }
            val step =
                mutex.withLock {
                    if (index >= steps.size) {
                        _exhausted = true
                        null
                    } else {
                        steps[index++]
                    }
                }
            if (step == null) {
                emit(ModelEvent.Failed(ModelFailure("script_exhausted", "script exhausted after ${steps.size} steps")))
                return@flow
            }
            runStep(step, request)
        }

    private suspend fun FlowCollector<ModelEvent>.runStep(step: ScriptedStep, request: ModelRequest) {
        when (step) {
            is ScriptedStep.Respond -> {
                if (step.delay != Duration.ZERO) delay(step.delay)
                step.deltas.forEach { emit(ModelEvent.TextDelta(it)) }
                emit(ModelEvent.Complete(step.response))
            }
            is ScriptedStep.Fail -> {
                step.afterDeltas.forEach { emit(ModelEvent.TextDelta(it)) }
                emit(ModelEvent.Failed(step.failure))
            }
            is ScriptedStep.Malformed -> {
                step.deltas.forEach { emit(ModelEvent.TextDelta(it)) }
            }
            is ScriptedStep.Hang -> {
                awaitCancellation()
            }
            is ScriptedStep.Dynamic -> {
                runStep(step.block(request), request)
            }
        }
    }

    public companion object {
        private var counter: Int = 0

        public fun text(text: String): ScriptedStep = ScriptedStep.Respond(ModelResponse(text, finishReason = FinishReason.STOP))

        public fun call(toolName: String, arguments: JsonObject, id: String = "call-${counter++}", text: String = ""): ScriptedStep =
            ScriptedStep.Respond(
                ModelResponse(
                    text = text,
                    actions = listOf(ActionRequest(ActionId(id), toolName, arguments)),
                    finishReason = FinishReason.TOOL_CALLS,
                ),
            )

        public fun calls(vararg actions: ActionRequest): ScriptedStep =
            ScriptedStep.Respond(ModelResponse(text = "", actions = actions.toList(), finishReason = FinishReason.TOOL_CALLS))

        public fun truncated(text: String): ScriptedStep = ScriptedStep.Respond(ModelResponse(text, finishReason = FinishReason.LENGTH))

        public fun askUser(text: String): ScriptedStep = ScriptedStep.Respond(ModelResponse(text, finishReason = FinishReason.ASK_USER))
    }
}
