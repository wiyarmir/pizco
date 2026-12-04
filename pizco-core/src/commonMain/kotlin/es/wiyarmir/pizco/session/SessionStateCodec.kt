package es.wiyarmir.pizco.session

import arrow.core.raise.Raise
import arrow.core.raise.catch
import arrow.core.raise.context.raise
import es.wiyarmir.pizco.PizcoJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The one encoder and decoder of stored [SessionState]. Every [SessionStore] decodes through it.
 *
 * [encode] always writes `"formatVersion":`[SESSION_FORMAT_VERSION]. [decode] reads a missing
 * `formatVersion` as [LEGACY_FORMAT_VERSION]; a format-1 record is migrated structurally — each
 * transcript entry `{"type":"user","text":t}` becomes `{"type":"user","content":[{"type":"text",
 * "text":t}]}`, with `t` carried over verbatim and every other value untouched — and decodes with
 * `formatVersion ==` [SESSION_FORMAT_VERSION]. Any other version raises
 * [StoreFailure.IncompatibleFormat]; anything unreadable raises [StoreFailure.Io]. Decoding never
 * writes: a migrated record is rewritten only by the store's next `compareAndSet`, at the next
 * revision.
 */
public object SessionStateCodec {
  public const val LEGACY_FORMAT_VERSION: Int = 1

  public fun encode(state: SessionState): JsonObject =
    PizcoJson.encodeToJsonElement(SessionState.serializer(), state).jsonObject

  public fun encodeToString(state: SessionState): String =
    PizcoJson.encodeToString(SessionState.serializer(), state)

  context(_: Raise<StoreFailure>)
  public fun decode(element: JsonObject): SessionState =
    catch({
      val found = element[FORMAT_VERSION]?.jsonPrimitive?.int ?: LEGACY_FORMAT_VERSION
      val current =
        when (found) {
          LEGACY_FORMAT_VERSION -> migrateFromLegacy(element)
          SESSION_FORMAT_VERSION -> element
          else -> raise(StoreFailure.IncompatibleFormat(found, SESSION_FORMAT_VERSION))
        }
      PizcoJson.decodeFromJsonElement(SessionState.serializer(), current)
    }) { e ->
      raise(StoreFailure.Io("corrupt session state", e))
    }

  context(_: Raise<StoreFailure>)
  public fun decodeFromString(json: String): SessionState {
    val element =
      catch({ PizcoJson.parseToJsonElement(json).jsonObject }) { e ->
        raise(StoreFailure.Io("corrupt session state", e))
      }
    return decode(element)
  }

  private const val FORMAT_VERSION = "formatVersion"
  private const val TRANSCRIPT = "transcript"

  private fun migrateFromLegacy(element: JsonObject): JsonObject {
    val migrated = element.toMutableMap()
    migrated[FORMAT_VERSION] = JsonPrimitive(SESSION_FORMAT_VERSION)
    element[TRANSCRIPT]?.let { transcript ->
      migrated[TRANSCRIPT] = JsonArray(transcript.jsonArray.map(::migrateMessage))
    }
    return JsonObject(migrated)
  }

  private fun migrateMessage(message: JsonElement): JsonElement {
    val fields = message as? JsonObject ?: return message
    if (fields["type"] != JsonPrimitive("user")) return message
    val text = fields["text"] ?: return message
    val part = JsonObject(mapOf("type" to JsonPrimitive("text"), "text" to text))
    return JsonObject(
      fields.entries.associate { (key, value) ->
        if (key == "text") "content" to JsonArray(listOf(part)) else key to value
      }
    )
  }
}
