package eu.orellana.pizca.model

import eu.orellana.pizca.ActionRequest
import eu.orellana.pizca.Message
import eu.orellana.pizca.tool.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

public data class ModelIdentity(val id: String)

public data class ModelCapabilities(val structuredActions: Boolean, val streaming: Boolean)

public data class GenerationLimits(val maxOutputTokens: Int? = null)

public data class ModelRequest(
    val instructions: String,
    val messages: List<Message>,
    val tools: List<ToolSpec>,
    val limits: GenerationLimits,
    /** set on a repair turn; not persisted */
    val repairHint: String? = null,
)

@Serializable
public enum class FinishReason { STOP, TOOL_CALLS, LENGTH, ASK_USER, ERROR }

@Serializable
public data class Usage(val inputTokens: Int?, val outputTokens: Int?)

@Serializable
public data class ModelResponse(
    val text: String,
    val actions: List<ActionRequest> = emptyList(),
    val finishReason: FinishReason,
    val usage: Usage? = null,
)

public sealed interface ModelEvent {
    public data class TextDelta(val text: String) : ModelEvent

    public data class Complete(val response: ModelResponse) : ModelEvent
}

public class ModelException(
    public val code: String,
    message: String,
    public val retryable: Boolean = false,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

public interface ModelAdapter {
    public val identity: ModelIdentity
    public val capabilities: ModelCapabilities

    /** Emits zero or more TextDelta then exactly one Complete, then completes. Throws ModelException on failure. Must honour coroutine cancellation. */
    public fun generate(request: ModelRequest): Flow<ModelEvent>
}
