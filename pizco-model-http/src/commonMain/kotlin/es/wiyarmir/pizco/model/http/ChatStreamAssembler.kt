package es.wiyarmir.pizco.model.http

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.model.Usage
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Turns chat-completions chunk payloads into [ModelEvent]s, applying the binding finish and failure
 * semantics of the M2.1 design.
 *
 * Text deltas are emitted as they arrive; tool-call fragments are buffered per `index` and released
 * only once a finish reason has been seen and the stream has ended, so an executable call is never
 * built from incomplete arguments. Exactly one terminal event ([ModelEvent.Complete] or
 * [ModelEvent.Failed]) is ever produced; after it, every input is ignored and [terminated] is true.
 *
 * The enumeration of malformed input after the first finish reason is closed: a content or tool
 * delta, a second finish reason, a duplicate terminal chunk and a second usage payload are
 * `stream_malformed`, while a no-op choice (index 0, empty delta, no finish reason) is tolerated
 * and ignored, as servers emit one before their usage chunk.
 *
 * @param askUserToolName name of the adapter-owned synthetic tool that maps to
 *   [FinishReason.ASK_USER].
 * @param maxToolArgumentBytes bound on the accumulated UTF-8 argument bytes of a single tool call;
 *   exceeding it is `stream_too_large`.
 */
public class ChatStreamAssembler(
  private val askUserToolName: String,
  private val maxToolArgumentBytes: Int,
) {

  private class ToolBuffer {
    var id: String? = null
    var name: String? = null
    val arguments = StringBuilder()
    var argumentBytes = 0
  }

  private val text = StringBuilder()
  private val tools = mutableMapOf<Int, ToolBuffer>()
  private var finishReason: String? = null
  private var usage: Usage? = null
  private var usageChunks = 0
  private var ordinal = 0
  private var done = false

  /** True once the single terminal event has been produced. */
  public var terminated: Boolean = false
    private set

  /**
   * The `system_fingerprint`/`model` of the most recently decoded chunk, or null before any chunk
   * has decoded successfully. Both fields are null when the chunk carried neither.
   */
  public var lastChunkMetadata: ResponseMetadata? = null
    private set

  /** Feeds one SSE `data:` payload. Returns the events it produces, if any. */
  public fun onData(payload: String): List<ModelEvent> {
    if (terminated) return emptyList()
    ordinal++
    val chunk =
      try {
        ChunkJson.decodeFromString(ChatChunk.serializer(), payload)
      } catch (e: Exception) {
        return malformed("chunk #$ordinal is not a valid completion chunk", e)
      }
    lastChunkMetadata = ResponseMetadata(chunk.systemFingerprint, chunk.model)

    if (chunk.usage != null) {
      usageChunks++
      if (usageChunks > 1) return malformed("chunk #$ordinal carries a second usage payload")
      usage = Usage(chunk.usage.promptTokens, chunk.usage.completionTokens)
    }

    val events = mutableListOf<ModelEvent>()
    for (choice in chunk.choices) {
      if (choice.index != 0) {
        return malformed("chunk #$ordinal has choice index ${choice.index}; only index 0 is used")
      }
      if (finishReason != null) {
        if (choice.isNoOp()) continue
        return malformed("chunk #$ordinal continues the stream after its finish reason")
      }
      choice.delta.content
        ?.takeIf { it.isNotEmpty() }
        ?.let {
          text.append(it)
          events += ModelEvent.TextDelta(it)
        }
      for (call in choice.delta.toolCalls) {
        val buffer = tools.getOrPut(call.index) { ToolBuffer() }
        call.id?.let { buffer.id = it }
        call.function?.name?.let { buffer.name = it }
        val fragment = call.function?.arguments
        if (fragment != null) {
          buffer.argumentBytes += fragment.encodeToByteArray().size
          if (buffer.argumentBytes > maxToolArgumentBytes) {
            return terminal(
              ModelEvent.Failed(
                ModelFailure(
                  code = "stream_too_large",
                  message =
                    "tool call ${call.index} arguments exceed $maxToolArgumentBytes bytes " +
                      "at chunk #$ordinal",
                  retryable = false,
                )
              )
            )
          }
          buffer.arguments.append(fragment)
        }
      }
      choice.finishReason?.let { finishReason = it }
    }
    return events
  }

  /** The `[DONE]` sentinel arrived. */
  public fun onDone(): List<ModelEvent> {
    if (terminated) return emptyList()
    done = true
    val reason =
      finishReason
        ?: return malformed("[DONE] arrived before any finish reason; the stream never finished")
    return terminal(ModelEvent.Complete(complete(reason)))
  }

  /** The response body ended. Same as [onDone] when a finish reason was seen, truncation if not. */
  public fun onEnd(): List<ModelEvent> {
    if (terminated || done) return emptyList()
    val reason = finishReason
    return if (reason == null) {
      terminal(
        ModelEvent.Failed(
          ModelFailure(
            code = "stream_truncated",
            message = "the response body ended before any finish reason",
            retryable = true,
          )
        )
      )
    } else {
      terminal(ModelEvent.Complete(complete(reason)))
    }
  }

  private fun complete(reason: String): ModelResponse {
    val body = text.toString()
    return when (reason) {
      "length" -> response(body, emptyList(), FinishReason.LENGTH)
      "stop",
      "tool_calls" -> completeWithCalls(body, reason)
      else -> response(body, emptyList(), FinishReason.ERROR)
    }
  }

  private fun completeWithCalls(body: String, reason: String): ModelResponse {
    val calls = tools.entries.sortedBy { it.key }.map { it.value }
    if (calls.isEmpty()) {
      return if (reason == "stop") response(body, emptyList(), FinishReason.STOP)
      else response(body, emptyList(), FinishReason.ERROR)
    }
    val parsed = calls.map { call ->
      val id = call.id
      val name = call.name
      if (id.isNullOrEmpty() || name.isNullOrEmpty()) return error(body)
      val arguments = parseArguments(call.arguments.toString()) ?: return error(body)
      Triple(id, name, arguments)
    }
    val askUserCalls = parsed.count { it.second == askUserToolName }
    if (askUserCalls > 0) {
      if (askUserCalls > 1 || parsed.size > 1) return error(body)
      val question = askUserQuestion(parsed.single().third) ?: return error(body)
      return response(question, emptyList(), FinishReason.ASK_USER)
    }
    val actions = parsed.map { (id, name, arguments) ->
      ActionRequest(ActionId(id), name, arguments)
    }
    return response(body, actions, FinishReason.TOOL_CALLS)
  }

  /**
   * Accumulated arguments as an object, or null when they are not one. An empty string is accepted
   * as `{}`: the OpenAI protocol emits `""` for a call to a zero-argument tool. Core schema
   * validation still rejects an object that misses a required property.
   */
  private fun parseArguments(raw: String): JsonObject? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return JsonObject(emptyMap())
    return try {
      ChunkJson.parseToJsonElement(trimmed) as? JsonObject
    } catch (_: Exception) {
      null
    }
  }

  /**
   * The question of a valid `ask_user` call: exactly one non-blank string of at most 2 000 chars.
   */
  private fun askUserQuestion(arguments: JsonObject): String? {
    if (arguments.size != 1) return null
    val value = arguments["question"] as? JsonPrimitive ?: return null
    if (!value.isString) return null
    val question = value.content.trim()
    if (question.isEmpty() || question.length > MAX_QUESTION_CHARS) return null
    return question
  }

  /** A choice that carries nothing: no text, no tool fragment, no finish reason. */
  private fun ChunkChoice.isNoOp() =
    delta.content.isNullOrEmpty() && delta.toolCalls.isEmpty() && finishReason == null

  private fun error(body: String) = response(body, emptyList(), FinishReason.ERROR)

  private fun response(body: String, actions: List<ActionRequest>, reason: FinishReason) =
    ModelResponse(text = body, actions = actions, finishReason = reason, usage = usage)

  private fun malformed(message: String, cause: Throwable? = null) =
    terminal(
      ModelEvent.Failed(
        ModelFailure(code = "stream_malformed", message = message, retryable = false, cause = cause)
      )
    )

  private fun terminal(event: ModelEvent): List<ModelEvent> {
    terminated = true
    return listOf(event)
  }

  private companion object {
    const val MAX_QUESTION_CHARS = 2_000
  }
}
