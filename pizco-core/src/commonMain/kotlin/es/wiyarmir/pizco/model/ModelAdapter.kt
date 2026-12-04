package es.wiyarmir.pizco.model

import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.tool.ToolSpec
import kotlin.time.Duration
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

public data class ModelIdentity(val id: String)

/**
 * What an adapter accepts as image input. Core intersects it with its own
 * [es.wiyarmir.pizco.ImageLimits]: media types intersected, every other limit the smaller of the
 * two.
 */
public data class ImageInput(
  val mediaTypes: Set<String>,
  val maxImagesPerRequest: Int,
  val maxBytesPerImage: Long,
  val maxBytesPerRequest: Long,
) {
  init {
    require(maxImagesPerRequest >= 0) {
      "maxImagesPerRequest must not be negative, was $maxImagesPerRequest"
    }
    require(maxBytesPerImage >= 0) {
      "maxBytesPerImage must not be negative, was $maxBytesPerImage"
    }
    require(maxBytesPerRequest >= 0) {
      "maxBytesPerRequest must not be negative, was $maxBytesPerRequest"
    }
  }
}

public data class ModelCapabilities(
  val structuredActions: Boolean,
  val streaming: Boolean,
  /** Null when the adapter takes no images: a message with an image is rejected at send. */
  val imageInput: ImageInput? = null,
)

public data class GenerationLimits(
  val maxOutputTokens: Int? = null,
  /** Wall time remaining for the run; adapters may use it as their own request timeout. */
  val deadline: Duration? = null,
)

public data class ModelRequest(
  val instructions: String,
  val messages: List<Message>,
  val tools: List<ToolSpec>,
  val limits: GenerationLimits,
  /** set on a repair turn; not persisted */
  val repairHint: String? = null,
  /** Resolved bytes of every image in [messages]; transient, never persisted or logged. */
  val images: Map<ImageRef, ByteArray> = emptyMap(),
)

@Serializable
public enum class FinishReason {
  STOP,
  TOOL_CALLS,
  LENGTH,
  ASK_USER,
  ERROR,
}

@Serializable public data class Usage(val inputTokens: Int?, val outputTokens: Int?)

@Serializable
public data class ModelResponse(
  val text: String,
  val actions: List<ActionRequest> = emptyList(),
  val finishReason: FinishReason,
  val usage: Usage? = null,
)

public data class ModelFailure(
  val code: String,
  val message: String,
  val retryable: Boolean = false,
  val cause: Throwable? = null,
)

public sealed interface ModelEvent {
  public data class TextDelta(val text: String) : ModelEvent

  public data class Complete(val response: ModelResponse) : ModelEvent

  public data class Failed(val failure: ModelFailure) : ModelEvent
}

public interface ModelAdapter {
  public val identity: ModelIdentity
  public val capabilities: ModelCapabilities

  /**
   * Emits zero or more TextDelta then exactly one terminal event (Complete or Failed), then
   * completes normally. A flow that throws a non-fatal exception is treated by the runtime as
   * Failed(MODEL_ERROR, cause). Must honour coroutine cancellation.
   */
  public fun generate(request: ModelRequest): Flow<ModelEvent>
}
