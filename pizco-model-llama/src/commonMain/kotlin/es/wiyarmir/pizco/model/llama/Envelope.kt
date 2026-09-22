package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.model.ModelResponse
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** One rendered chat message. `role` is one of system, user, assistant, tool. */
@Serializable public data class ChatMessage(val role: String, val content: String)

/** What [LlamaProtocol.decode] made of one complete engine output. */
public sealed interface DecodeResult {
  /** Exactly one valid envelope. */
  public data class Response(val response: ModelResponse) : DecodeResult

  /** The output was complete but is not one valid envelope; [reason] is one of [LlamaCodes]. */
  public data class Invalid(val reason: String) : DecodeResult

  /** Generation stopped on the output-token limit before the envelope was complete. */
  public data class Truncated(val reason: String) : DecodeResult
}

/**
 * The action envelope: the one JSON object a model turn is allowed to be, and the JSON shapes the
 * history renders around it.
 */
internal object Envelope {
  const val ACTION = "action"
  const val RESPOND = "respond"
  const val CALL = "call"
  const val ASK_USER = "ask_user"
  const val TEXT = "text"
  const val TOOL = "tool"
  const val ARGUMENTS = "arguments"
  const val QUESTION = "question"
  const val CALL_ID = "call_id"
  const val RESULT = "result"
  const val ERROR = "error"

  /** Compact, key order as written: the prompt is a diff a maintainer reads. */
  val json: Json = Json {
    prettyPrint = false
    encodeDefaults = false
    explicitNulls = false
  }

  val RULES: String =
    """
    Reply with exactly one JSON object and nothing else: no prose, no code fences, no second object.
    Choose one action per turn:
    {"action":"respond","text":"<your reply to the user>"}
    {"action":"call","tool":"<tool name>","arguments":{<arguments for that tool>}}
    {"action":"ask_user","question":"<what you need to know>"}
    Use "call" only with a tool listed under Tools, and give its arguments exactly as that tool's schema describes.
    Use "ask_user" only when information only the end user can provide is missing.
    A tool result comes back as a JSON object with "tool", "call_id" and either "result" or "error"; its "call_id" names the call it answers. You never write a "call_id" yourself.
    Your earlier questions appear in this conversation as "respond" messages: that is how they are recorded, and it does not mean they were answered.
    """
      .trimIndent()

  fun respond(text: String): String =
    render(
      buildJsonObject {
        put(ACTION, JsonPrimitive(RESPOND))
        put(TEXT, JsonPrimitive(text))
      }
    )

  fun call(action: ActionRequest): String =
    render(
      buildJsonObject {
        put(ACTION, JsonPrimitive(CALL))
        put(TOOL, JsonPrimitive(action.toolName))
        put(ARGUMENTS, action.arguments)
      }
    )

  fun toolResult(callId: String, toolName: String, outcome: ToolOutcome): String =
    render(
      buildJsonObject {
        put(TOOL, JsonPrimitive(toolName))
        put(CALL_ID, JsonPrimitive(callId))
        when (outcome) {
          is ToolOutcome.Success -> put(RESULT, outcome.output)
          is ToolOutcome.Failure ->
            put(
              ERROR,
              buildJsonObject {
                put("code", JsonPrimitive(outcome.code))
                put("message", JsonPrimitive(outcome.message))
                put("retry", JsonPrimitive(outcome.retry.name))
              },
            )
        }
      }
    )

  private fun render(element: JsonElement): String =
    json.encodeToString(JsonElement.serializer(), element)

  /**
   * The index just past the JSON object that starts at [from], or null if the text ends before the
   * object closes. Scans rather than parses, so an incomplete object is distinguishable from a
   * complete but malformed one, and trailing text is distinguishable from a parse error.
   */
  fun objectEnd(text: String, from: Int): Int? {
    var depth = 0
    var inString = false
    var escaped = false
    for (i in from until text.length) {
      val c = text[i]
      if (inString) {
        when {
          escaped -> escaped = false
          c == '\\' -> escaped = true
          c == '"' -> inString = false
        }
      } else {
        when (c) {
          '"' -> inString = true
          '{',
          '[' -> depth++
          '}',
          ']' -> {
            depth--
            if (depth == 0) return i + 1
          }
        }
      }
    }
    return null
  }

  fun parse(text: String): JsonObject? {
    val element = runCatching { json.parseToJsonElement(text) }.getOrNull()
    return element as? JsonObject
  }
}
