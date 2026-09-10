package es.wiyarmir.pizco.model.http

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Lenient decoder for streamed chunks. Providers add fields freely (`system_fingerprint`,
 * `logprobs`, vendor extensions) and send explicit nulls, so unknown keys are ignored; the strict
 * `PizcoJson` stays the encoder for anything the runtime owns.
 */
internal val ChunkJson: Json = Json {
  ignoreUnknownKeys = true
  isLenient = false
  explicitNulls = false
}

@Serializable
internal data class ChatChunk(
  val id: String? = null,
  val choices: List<ChunkChoice> = emptyList(),
  val usage: WireUsage? = null,
)

@Serializable
internal data class ChunkChoice(
  val index: Int = 0,
  val delta: ChunkDelta = ChunkDelta(),
  @SerialName("finish_reason") val finishReason: String? = null,
)

@Serializable
internal data class ChunkDelta(
  val content: String? = null,
  @SerialName("tool_calls") val toolCalls: List<ChunkToolCall> = emptyList(),
)

@Serializable
internal data class ChunkToolCall(
  val index: Int,
  val id: String? = null,
  val function: ChunkFunction? = null,
)

@Serializable
internal data class ChunkFunction(val name: String? = null, val arguments: String? = null)

@Serializable
internal data class WireUsage(
  @SerialName("prompt_tokens") val promptTokens: Int? = null,
  @SerialName("completion_tokens") val completionTokens: Int? = null,
)
