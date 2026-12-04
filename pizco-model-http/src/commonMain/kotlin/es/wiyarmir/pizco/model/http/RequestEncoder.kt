package es.wiyarmir.pizco.model.http

import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.schema.toJsonSchema
import es.wiyarmir.pizco.tool.ToolSpec
import es.wiyarmir.pizco.tool.canonicalString
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Encodes a [ModelRequest] as an OpenAI-compatible chat-completions body.
 *
 * The body is hand-built rather than serialized from a request model: the wire format is a foreign
 * contract with nullable content, canonical argument strings and provider flags, and building it
 * explicitly keeps the mapping visible next to the spec it implements. Credentials are never part
 * of the body; they travel in headers only.
 */
internal object RequestEncoder {

  private const val REPAIR_PREFIX = "Your previous response was invalid: "
  private const val REPAIR_SUFFIX = ". Respond again."

  /** The request body for one turn. */
  fun body(request: ModelRequest, config: OpenAiChatConfig): JsonObject = buildJsonObject {
    put("model", config.model)
    putJsonArray("messages") {
      addJsonObject {
        put("role", "system")
        put("content", request.instructions)
      }
      request.messages.forEach { add(message(it, request.images)) }
      request.repairHint?.let { hint ->
        addJsonObject {
          put("role", "system")
          put("content", REPAIR_PREFIX + hint + REPAIR_SUFFIX)
        }
      }
    }
    putJsonArray("tools") {
      request.tools.forEach { add(toolSpec(it)) }
      add(askUserToolSpec(config.askUserToolName))
    }
    put("tool_choice", "auto")
    put("parallel_tool_calls", false)
    put("stream", true)
    putJsonObject("stream_options") { put("include_usage", true) }
    request.limits.maxOutputTokens?.let { put("max_tokens", it) }
    config.temperature?.let { put("temperature", it) }
    config.seed?.let { put("seed", it) }
  }

  /** The adapter-owned synthetic tool the model calls to ask the user a question. */
  fun askUserToolSpec(name: String): JsonObject = buildJsonObject {
    put("type", "function")
    putJsonObject("function") {
      put("name", name)
      put(
        "description",
        "Ask the end user a question when information only they can provide is missing. " +
          "Call it alone, never together with another tool.",
      )
      put("parameters", ASK_USER_PARAMETERS)
    }
  }

  private val ASK_USER_PARAMETERS =
    Schema.Obj(properties = mapOf("question" to Schema.Str())).toJsonSchema()

  private fun toolSpec(spec: ToolSpec): JsonObject = buildJsonObject {
    put("type", "function")
    putJsonObject("function") {
      put("name", spec.name)
      put("description", spec.description)
      put("parameters", spec.inputSchema.toJsonSchema())
    }
  }

  private fun message(message: Message, images: Map<ImageRef, ByteArray>): JsonObject =
    when (message) {
      is Message.User ->
        buildJsonObject {
          put("role", "user")
          if (message.content.none { it is UserPart.Image }) {
            // Text-only stays a plain string, so every text-only body is unchanged on the wire.
            put("content", message.text)
          } else {
            putJsonArray("content") { message.content.forEach { add(userPart(it, images)) } }
          }
        }
      is Message.Assistant ->
        buildJsonObject {
          put("role", "assistant")
          put("content", if (message.text.isEmpty()) JsonNull else JsonPrimitive(message.text))
          if (message.actions.isNotEmpty()) {
            putJsonArray("tool_calls") {
              message.actions.forEach { action ->
                addJsonObject {
                  put("id", action.id.value)
                  put("type", "function")
                  putJsonObject("function") {
                    put("name", action.toolName)
                    put("arguments", action.arguments.canonicalString())
                  }
                }
              }
            }
          }
        }
      is Message.ToolResult ->
        buildJsonObject {
          put("role", "tool")
          put("tool_call_id", message.actionId.value)
          put("content", toolResultContent(message.outcome))
        }
    }

  /** One content part; an image travels inline as a base64 `data:` URL. */
  private fun userPart(part: UserPart, images: Map<ImageRef, ByteArray>): JsonObject =
    when (part) {
      is UserPart.Text ->
        buildJsonObject {
          put("type", "text")
          put("text", part.text)
        }
      is UserPart.Image -> {
        // Core resolves every referenced image before it builds the request.
        val bytes = checkNotNull(images[part.ref]) { "no bytes for image ${part.ref.id}" }
        buildJsonObject {
          put("type", "image_url")
          putJsonObject("image_url") {
            put("url", "data:${part.ref.mediaType};base64,${Base64.encode(bytes)}")
          }
        }
      }
    }

  /** The tool payload the model sees: a compact JSON string, success flag first. */
  private fun toolResultContent(outcome: ToolOutcome): String =
    when (outcome) {
      is ToolOutcome.Success ->
        buildJsonObject {
          put("ok", true)
          put("output", outcome.output)
        }
      is ToolOutcome.Failure ->
        buildJsonObject {
          put("ok", false)
          put("code", outcome.code)
          put("message", outcome.message)
          put("retry", outcome.retry.name)
        }
    }.toString()
}
