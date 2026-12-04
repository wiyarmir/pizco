package es.wiyarmir.pizco.interop.apple

import arrow.core.Either
import arrow.core.raise.catch
import arrow.core.raise.either
import arrow.core.raise.ensure
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.model.ModelRequest as CoreModelRequest
import es.wiyarmir.pizco.model.ModelResponse as CoreModelResponse
import es.wiyarmir.pizco.schema.toJsonSchema
import kotlin.io.encoding.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * The wire shape of one generation request handed to a Swift-authored model adapter (spec §2.7).
 *
 * Core's `ModelRequest` and `GenerationLimits` are not `@Serializable`, so the facade owns these
 * DTOs. [format] is the versioned contract with the host (P-12): it has no default, so it is always
 * written and a request without it does not decode; [decodeHostRequest] also refuses any value but
 * [HOST_MODEL_FORMAT]. [images] carries the resolved bytes of every image the messages reference,
 * in first-occurrence order; it is left out when empty.
 */
@Serializable
internal data class HostModelRequest(
  val format: Int,
  val instructions: String,
  val messages: List<Message>,
  val tools: List<HostToolSpec>,
  val limits: HostLimits,
  val repairHint: String? = null,
  val images: List<HostImage> = emptyList(),
)

/** One resolved image: its reference and the compressed file bytes as standard base64. */
@Serializable
internal data class HostImage(
  val id: String,
  val mediaType: String,
  val byteCount: Long,
  val sha256: String,
  val data: String,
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

/** The only [HostModelRequest.format] this facade writes or accepts (P-12). */
internal const val HOST_MODEL_FORMAT: Int = 2

/**
 * Failure code for a `complete(responseJson)` the facade could not decode. Core reports every model
 * failure as `model_error` and keeps only the message, so this code is prefixed onto the message
 * rather than being a field the run's owner can read.
 */
internal const val HOST_RESPONSE_MALFORMED: String = "host_response_malformed"

internal fun CoreModelRequest.toHostRequest(): HostModelRequest =
  HostModelRequest(
    format = HOST_MODEL_FORMAT,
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
    images =
      images.map { (ref, bytes) ->
        HostImage(ref.id, ref.mediaType, ref.byteCount, ref.sha256, Base64.encode(bytes))
      },
  )

internal fun encodeHostRequest(request: CoreModelRequest): String =
  PizcoJson.encodeToString(HostModelRequest.serializer(), request.toHostRequest())

/**
 * A host request back from its JSON, or why it is not one this facade reads: text that does not
 * decode, a missing `format`, or a `format` other than [HOST_MODEL_FORMAT].
 */
internal fun decodeHostRequest(json: String): Either<String, HostModelRequest> = either {
  val host =
    catch({ PizcoJson.decodeFromString(HostModelRequest.serializer(), json) }) { failure ->
      raise(
        "the host request is not readable: " +
          (failure.message ?: failure::class.simpleName.orEmpty())
      )
    }
  ensure(host.format == HOST_MODEL_FORMAT) {
    "the host request is not readable: format ${host.format} is not $HOST_MODEL_FORMAT"
  }
  host
}

internal fun decodeHostResponse(json: String): HostModelResponse =
  PizcoJson.decodeFromString(CoreModelResponse.serializer(), json)
