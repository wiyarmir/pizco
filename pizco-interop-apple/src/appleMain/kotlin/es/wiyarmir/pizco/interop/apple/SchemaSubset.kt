package es.wiyarmir.pizco.interop.apple

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.catch
import arrow.core.raise.context.raise
import arrow.core.raise.either
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.schema.Schema
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Where in the submitted JSON Schema the rejected construct sits, as a JSON pointer. */
internal class SchemaError(val path: String, val message: String)

/**
 * Parses the JSON Schema subset a Swift-authored tool may declare (spec §2.4): exactly the shapes
 * core's `Schema.toJsonSchema()` emits, and nothing else. `parse(s.toJsonSchema().toString()) == s`
 * for every core [Schema], and every other construct — `$ref`, `oneOf`, `allOf`, another `anyOf`
 * shape, `pattern`, `format`, `const`, a type array, `additionalProperties` that is not `false`,
 * any unknown keyword — is a [SchemaError] naming its path.
 *
 * The subset is deliberately closed rather than lenient: what a host declares is what core will
 * validate arguments against, so a keyword the parser silently dropped would be a schema the model
 * was told about and core never enforced.
 */
internal object SchemaSubset {
  fun parse(json: String): Either<SchemaError, Schema.Obj> = either {
    val root =
      catch({ PizcoJson.parseToJsonElement(json) }) { e ->
        raise(SchemaError("", "malformed JSON: ${e.message ?: e.toString()}"))
      }
    when (val schema = parseSchema(root, "")) {
      is Schema.Obj -> schema
      else -> raise(SchemaError("", "the top-level schema must be an object schema"))
    }
  }

  private val NULL_SCHEMA = JsonObject(mapOf("type" to JsonPrimitive("null")))

  private val STRING_KEYS = setOf("type", "description", "enum", "minLength", "maxLength")
  private val BOOLEAN_KEYS = setOf("type", "description")
  private val NUMERIC_KEYS = setOf("type", "description", "minimum", "maximum")
  private val ARRAY_KEYS = setOf("type", "description", "items", "minItems", "maxItems")
  private val OBJECT_KEYS =
    setOf("type", "description", "properties", "required", "additionalProperties")
  private val NULLABLE_KEYS = setOf("anyOf", "description")

  context(_: Raise<SchemaError>)
  private fun parseSchema(element: JsonElement, path: String): Schema {
    val obj = element as? JsonObject ?: raise(SchemaError(path, "a schema must be a JSON object"))
    if ("anyOf" in obj) return parseNullable(obj, path)
    val typeElement =
      obj["type"]
        ?: raise(
          SchemaError(
            path,
            "unsupported schema: no \"type\" (the subset is exactly what Schema.toJsonSchema() emits)",
          )
        )
    val type =
      (typeElement as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: raise(SchemaError("$path/type", "\"type\" must be a single type name"))
    return when (type) {
      "string" -> {
        rejectUnknownKeywords(obj, path, STRING_KEYS)
        Schema.Str(
          description = description(obj, path),
          enum = enumValues(obj, path),
          minLength = intAt(obj, path, "minLength"),
          maxLength = intAt(obj, path, "maxLength"),
        )
      }
      "boolean" -> {
        rejectUnknownKeywords(obj, path, BOOLEAN_KEYS)
        Schema.Bool(description = description(obj, path))
      }
      "number" -> {
        rejectUnknownKeywords(obj, path, NUMERIC_KEYS)
        Schema.Num(
          description = description(obj, path),
          minimum = doubleAt(obj, path, "minimum"),
          maximum = doubleAt(obj, path, "maximum"),
        )
      }
      "integer" -> {
        rejectUnknownKeywords(obj, path, NUMERIC_KEYS)
        Schema.Int(
          description = description(obj, path),
          minimum = longAt(obj, path, "minimum"),
          maximum = longAt(obj, path, "maximum"),
        )
      }
      "array" -> {
        rejectUnknownKeywords(obj, path, ARRAY_KEYS)
        val items = obj["items"] ?: raise(SchemaError(path, "an array schema needs \"items\""))
        Schema.Arr(
          items = parseSchema(items, "$path/items"),
          description = description(obj, path),
          minItems = intAt(obj, path, "minItems"),
          maxItems = intAt(obj, path, "maxItems"),
        )
      }
      "object" -> parseObject(obj, path)
      else -> raise(SchemaError("$path/type", "unsupported type \"$type\""))
    }
  }

  context(_: Raise<SchemaError>)
  private fun parseObject(obj: JsonObject, path: String): Schema.Obj {
    rejectUnknownKeywords(obj, path, OBJECT_KEYS)
    obj["additionalProperties"]?.let {
      if (it != JsonPrimitive(false)) {
        raise(
          SchemaError(
            "$path/additionalProperties",
            "\"additionalProperties\" must be false; the subset has no open or schema-valued form",
          )
        )
      }
    }
    val propertiesElement =
      obj["properties"] ?: raise(SchemaError(path, "an object schema needs \"properties\""))
    val propertiesObject =
      propertiesElement as? JsonObject
        ?: raise(SchemaError("$path/properties", "\"properties\" must be a JSON object"))
    val properties = propertiesObject.mapValues { (key, value) ->
      parseSchema(value, "$path/properties/$key")
    }
    val requiredElement = obj["required"]
    // Absent "required" means every property, mirroring `Schema.Obj.required`'s own default.
    val required =
      if (requiredElement == null) {
        properties.keys
      } else {
        val array =
          requiredElement as? JsonArray
            ?: raise(SchemaError("$path/required", "\"required\" must be an array of strings"))
        array
          .map {
            (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
              ?: raise(SchemaError("$path/required", "\"required\" must be an array of strings"))
          }
          .toSet()
      }
    return Schema.Obj(
      properties = properties,
      required = required,
      description = description(obj, path),
    )
  }

  context(_: Raise<SchemaError>)
  private fun parseNullable(obj: JsonObject, path: String): Schema.Nullable {
    rejectUnknownKeywords(obj, path, NULLABLE_KEYS)
    val array =
      obj["anyOf"] as? JsonArray ?: raise(SchemaError("$path/anyOf", "\"anyOf\" must be an array"))
    if (array.size != 2 || array[1] != NULL_SCHEMA) {
      raise(
        SchemaError(
          "$path/anyOf",
          "the only supported \"anyOf\" is nullability: [inner, {\"type\":\"null\"}]",
        )
      )
    }
    return Schema.Nullable(
      inner = parseSchema(array[0], "$path/anyOf/0"),
      description = description(obj, path),
    )
  }

  context(_: Raise<SchemaError>)
  private fun rejectUnknownKeywords(obj: JsonObject, path: String, allowed: Set<String>) {
    obj.keys
      .firstOrNull { it !in allowed }
      ?.let { raise(SchemaError("$path/$it", "unsupported keyword \"$it\"")) }
  }

  context(_: Raise<SchemaError>)
  private fun description(obj: JsonObject, path: String): String? =
    obj["description"]?.let {
      (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
        ?: raise(SchemaError("$path/description", "\"description\" must be a string"))
    }

  context(_: Raise<SchemaError>)
  private fun enumValues(obj: JsonObject, path: String): List<String>? =
    obj["enum"]?.let { element ->
      val array =
        element as? JsonArray
          ?: raise(SchemaError("$path/enum", "\"enum\" must be an array of strings"))
      array.map {
        (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
          ?: raise(SchemaError("$path/enum", "\"enum\" must be an array of strings"))
      }
    }

  context(_: Raise<SchemaError>)
  private fun intAt(obj: JsonObject, path: String, key: String): Int? =
    numberAt(obj, path, key) { it.toIntOrNull() }

  context(_: Raise<SchemaError>)
  private fun longAt(obj: JsonObject, path: String, key: String): Long? =
    numberAt(obj, path, key) { it.toLongOrNull() }

  context(_: Raise<SchemaError>)
  private fun doubleAt(obj: JsonObject, path: String, key: String): Double? =
    numberAt(obj, path, key) { it.toDoubleOrNull() }

  context(_: Raise<SchemaError>)
  private fun <T> numberAt(
    obj: JsonObject,
    path: String,
    key: String,
    convert: (String) -> T?,
  ): T? =
    obj[key]?.let { element ->
      val primitive =
        (element as? JsonPrimitive)?.takeIf { !it.isString }
          ?: raise(SchemaError("$path/$key", "\"$key\" must be a number"))
      convert(primitive.content) ?: raise(SchemaError("$path/$key", "\"$key\" must be a number"))
    }
}
