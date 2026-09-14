package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.model.ModelRequest as CoreModelRequest
import es.wiyarmir.pizco.model.ModelResponse as CoreModelResponse
import es.wiyarmir.pizco.schema.toJsonSchema
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * The wire shape of one generation request handed to a Swift-authored model adapter (spec §2.7).
 *
 * Core's `ModelRequest` and `GenerationLimits` are not `@Serializable`, so the facade owns these
 * DTOs. [format] is the versioned contract with the host and is always written, even though
 * `PizcoJson` does not encode defaults: a host that reads it can refuse a shape it does not know.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class HostModelRequest(
  @EncodeDefault(EncodeDefault.Mode.ALWAYS) val format: Int = HOST_MODEL_FORMAT,
  val instructions: String,
  val messages: List<Message>,
  val tools: List<HostToolSpec>,
  val limits: HostLimits,
  val repairHint: String? = null,
)

/**
 * A tool as the model is shown it. [inputSchemaJson] is exactly what `Schema.toJsonSchema()`
 * renders, so a host builds its provider payload from JSON Schema and never from core's own
 * `Schema` encoding.
 */
@Serializable
internal data class HostToolSpec(
  val name: String,
  val version: Int,
  val description: String,
  val inputSchemaJson: String,
)

/** Core's `GenerationLimits`, flattened: the deadline is whole milliseconds. */
@Serializable
internal data class HostLimits(val maxOutputTokens: Int? = null, val deadlineMillis: Long? = null)

/**
 * The wire shape of a finished generation. It *is* core's `ModelResponse`, encoded with core's own
 * serializer through `PizcoJson`: the response is already `@Serializable`, and a parallel DTO would
 * only be a second place for the two to drift.
 */
internal typealias HostModelResponse = CoreModelResponse

/** The only [HostModelRequest.format] this facade writes or accepts. */
internal const val HOST_MODEL_FORMAT: Int = 1

/**
 * Failure code for a `complete(responseJson)` the facade could not decode. Core reports every model
 * failure as `model_error` and keeps only the message, so this code is prefixed onto the message
 * rather than being a field the run's owner can read.
 */
internal const val HOST_RESPONSE_MALFORMED: String = "host_response_malformed"

internal fun CoreModelRequest.toHostRequest(): HostModelRequest =
  HostModelRequest(
    instructions = instructions,
    messages = messages,
    tools =
      tools.map { spec ->
        HostToolSpec(
          name = spec.name,
          version = spec.version,
          description = spec.description,
          inputSchemaJson =
            PizcoJson.encodeToString(JsonObject.serializer(), spec.inputSchema.toJsonSchema()),
        )
      },
    limits = HostLimits(limits.maxOutputTokens, limits.deadline?.inWholeMilliseconds),
    repairHint = repairHint,
  )

internal fun encodeHostRequest(request: CoreModelRequest): String =
  PizcoJson.encodeToString(HostModelRequest.serializer(), request.toHostRequest())

internal fun decodeHostResponse(json: String): HostModelResponse =
  PizcoJson.decodeFromString(CoreModelResponse.serializer(), json)
