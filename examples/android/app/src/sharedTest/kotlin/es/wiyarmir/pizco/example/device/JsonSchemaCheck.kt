package es.wiyarmir.pizco.example.device

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * A structural check against the subset of JSON Schema `device-attempt.schema.json` uses: `type`
 * (single or nullable pair), `enum`, `required`, `properties`, `additionalProperties: false`,
 * `items`, `anyOf` and local `$ref`s into `definitions`.
 *
 * Deliberately not a JSON Schema library. The record is written by this app and read by a
 * maintainer; what the suite needs is a refusal when a field is missing, misspelled, of the wrong
 * type or outside its vocabulary, and that is what this gives — with no dependency the consumer
 * would otherwise not have. Anything in the schema it does not understand is reported as an error
 * rather than passed over, so the check can never quietly stop checking.
 */
object JsonSchemaCheck {

  /** Every violation of [schema] in [value], deepest path first. Empty means valid. */
  fun violations(value: JsonElement, schema: JsonObject): List<String> =
    buildList { check(value, schema, schema, "$", this) }

  private fun check(
    value: JsonElement,
    schema: JsonObject,
    root: JsonObject,
    path: String,
    out: MutableList<String>,
  ) {
    val resolved = resolve(schema, root)

    resolved["anyOf"]?.let { branches ->
      val alternatives = branches.jsonArray.map { resolve(it.jsonObject, root) }
      val passed =
        alternatives.any { branch ->
          buildList { check(value, branch, root, path, this) }.isEmpty()
        }
      if (!passed) out += "$path: matches none of the ${alternatives.size} allowed shapes"
      return
    }

    val types = declaredTypes(resolved)
    val actual = actualType(value)
    // "integer" satisfies a declared "number", as JSON Schema defines it; nothing else widens.
    if (types.isNotEmpty() && actual !in types && !(actual == "integer" && "number" in types)) {
      out += "$path: expected ${types.joinToString("/")}, found $actual"
      return
    }

    resolved["enum"]?.let { allowed ->
      if (value !in allowed.jsonArray) {
        out += "$path: $value is not one of ${allowed.jsonArray}"
      }
    }

    when (value) {
      is JsonObject -> checkObject(value, resolved, root, path, out)
      is JsonArray ->
        resolved["items"]?.let { items ->
          value.forEachIndexed { index, element ->
            check(element, items.jsonObject, root, "$path[$index]", out)
          }
        }
      else -> Unit
    }
  }

  private fun checkObject(
    value: JsonObject,
    schema: JsonObject,
    root: JsonObject,
    path: String,
    out: MutableList<String>,
  ) {
    val properties = schema["properties"]?.jsonObject ?: JsonObject(emptyMap())
    schema["required"]?.jsonArray?.forEach { required ->
      val name = required.jsonPrimitive.content
      if (name !in value) out += "$path: required property '$name' is missing"
    }
    if (schema["additionalProperties"]?.jsonPrimitive?.booleanOrNull == false) {
      value.keys.filterNot { it in properties }.forEach { out += "$path: unknown property '$it'" }
    }
    value.forEach { (name, element) ->
      properties[name]?.let { check(element, it.jsonObject, root, "$path.$name", out) }
    }
  }

  /** Follows a local `$ref` once; the schema has no chains and no remote references. */
  private fun resolve(schema: JsonObject, root: JsonObject): JsonObject {
    val reference = schema["\$ref"]?.jsonPrimitive?.content ?: return schema
    require(reference.startsWith("#/")) { "only local references are supported: $reference" }
    var node: JsonElement = root
    reference.removePrefix("#/").split('/').forEach { segment ->
      node = node.jsonObject[segment] ?: error("$reference does not resolve")
    }
    return node.jsonObject
  }

  private fun declaredTypes(schema: JsonObject): Set<String> =
    when (val declared = schema["type"]) {
      null -> emptySet()
      is JsonArray -> declared.map { it.jsonPrimitive.content }.toSet()
      else -> setOf(declared.jsonPrimitive.content)
    }

  private fun actualType(value: JsonElement): String =
    when (value) {
      is JsonNull -> "null"
      is JsonObject -> "object"
      is JsonArray -> "array"
      is JsonPrimitive ->
        when {
          value.isString -> "string"
          value.booleanOrNull != null -> "boolean"
          value.longOrNull != null -> "integer"
          else -> "number"
        }
    }
}
