package es.wiyarmir.pizco.model.http.replay

import es.wiyarmir.pizco.tool.canonicalString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * Decides whether an outbound request still matches the one a fixture was recorded against.
 *
 * The comparison is deliberately narrower than byte equality: a fixture must survive a provider
 * flag being added or key order changing, but must not survive the conversation itself drifting —
 * "a request mismatch must fail the fixture rather than silently accepting an obsolete
 * conversation". So the body is projected onto the fields that carry the conversation (model,
 * messages with their roles, contents, `tool_call_id` pairing, tool names and canonical arguments;
 * the advertised tool names and their JSON-Schema parameters; `stream`, `tool_choice`,
 * `parallel_tool_calls`) and everything else — `metadata`, `user`, sampling knobs, stream options —
 * is dropped before the two sides are compared.
 */
internal object RequestMatcher {

  /** A human-readable diff when the two requests differ, null when they are equivalent. */
  fun diff(expected: RecordedRequest, actual: RecordedRequest): String? {
    val head = buildList {
      if (expected.method != actual.method) {
        add("method: expected ${expected.method}, actual ${actual.method}")
      }
      if (expected.path != actual.path) {
        add("path: expected ${expected.path}, actual ${actual.path}")
      }
    }
    val expectedBody = normalise(expected.body)
    val actualBody = normalise(actual.body)
    val bodyDiffers = expectedBody.canonicalString() != actualBody.canonicalString()
    if (head.isEmpty() && !bodyDiffers) return null
    return buildString {
      head.forEach { appendLine(it) }
      if (bodyDiffers) {
        appendLine("body (--- expected / +++ actual):")
        append(unifiedDiff(pretty(expectedBody), pretty(actualBody)))
      }
    }
  }

  /** The conversation-carrying projection of a chat-completions body. */
  private fun normalise(body: JsonObject): JsonObject = buildJsonObject {
    put("model", body["model"] ?: JsonNull)
    put("messages", JsonArray(body["messages"]?.jsonArray.orEmpty().map { message(it.jsonObject) }))
    put("tools", JsonArray(body["tools"]?.jsonArray.orEmpty().map { tool(it.jsonObject) }))
    put("stream", body["stream"] ?: JsonNull)
    put("tool_choice", body["tool_choice"] ?: JsonNull)
    put("parallel_tool_calls", body["parallel_tool_calls"] ?: JsonNull)
  }

  private fun message(message: JsonObject): JsonObject = buildJsonObject {
    put("role", message["role"] ?: JsonNull)
    put("content", message["content"] ?: JsonNull)
    message["tool_call_id"]?.let { put("tool_call_id", it) }
    message["tool_calls"]?.jsonArray?.let { calls ->
      put(
        "tool_calls",
        JsonArray(
          calls.map { call ->
            val function = call.jsonObject["function"]?.jsonObject
            buildJsonObject {
              put("id", call.jsonObject["id"] ?: JsonNull)
              put("name", function?.get("name") ?: JsonNull)
              put("arguments", JsonPrimitive(canonicalArguments(function?.get("arguments"))))
            }
          }
        ),
      )
    }
  }

  private fun tool(tool: JsonObject): JsonObject = buildJsonObject {
    val function = tool["function"]?.jsonObject
    put("name", function?.get("name") ?: JsonNull)
    put("parameters", function?.get("parameters") ?: JsonNull)
  }

  /**
   * Tool-call arguments travel as a JSON string, so two equivalent calls differ textually whenever
   * key order or spacing does. Reparsing and canonicalising compares the values; an argument string
   * that is not JSON at all is compared as it stands.
   */
  private fun canonicalArguments(raw: JsonElement?): String {
    val text = (raw as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return "null"
    return try {
      Json.parseToJsonElement(text).canonicalString()
    } catch (_: Exception) {
      text
    }
  }

  private val PRETTY = Json { prettyPrint = true }

  /** Pretty JSON with keys sorted recursively, so the diff never reports a reordering. */
  private fun pretty(body: JsonObject): List<String> =
    PRETTY.encodeToString(JsonElement.serializer(), sorted(body)).lines()

  private fun sorted(element: JsonElement): JsonElement =
    when (element) {
      is JsonObject ->
        buildJsonObject {
          element.entries.sortedBy { it.key }.forEach { put(it.key, sorted(it.value)) }
        }
      is JsonArray -> buildJsonArray { element.forEach { add(sorted(it)) } }
      else -> element
    }

  /**
   * A line diff over the two pretty bodies, computed with a longest-common-subsequence walk and
   * printed whole (no hunking): the bodies are small enough that context is the whole file, and a
   * complete listing shows a reviewer the conversation that was actually sent.
   */
  private fun unifiedDiff(expected: List<String>, actual: List<String>): String {
    val lcs = Array(expected.size + 1) { IntArray(actual.size + 1) }
    for (i in expected.indices.reversed()) {
      for (j in actual.indices.reversed()) {
        lcs[i][j] =
          if (expected[i] == actual[j]) lcs[i + 1][j + 1] + 1
          else maxOf(lcs[i + 1][j], lcs[i][j + 1])
      }
    }
    return buildString {
      var i = 0
      var j = 0
      while (i < expected.size && j < actual.size) {
        when {
          expected[i] == actual[j] -> {
            appendLine("  ${expected[i]}")
            i++
            j++
          }
          lcs[i + 1][j] >= lcs[i][j + 1] -> appendLine("- ${expected[i++]}")
          else -> appendLine("+ ${actual[j++]}")
        }
      }
      while (i < expected.size) appendLine("- ${expected[i++]}")
      while (j < actual.size) appendLine("+ ${actual[j++]}")
    }
  }
}
