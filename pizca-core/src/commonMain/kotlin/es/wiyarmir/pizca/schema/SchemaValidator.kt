package es.wiyarmir.pizca.schema

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

public data class SchemaViolation(val path: String, val message: String)

public object SchemaValidator {
    /**
     * Returns an empty list when valid. Numeric bounds are inclusive. Unknown object properties are violations.
     * Missing required properties are violations. A JSON null is only valid against Nullable. Integers reject
     * non-integral numbers and numbers outside Long range.
     */
    public fun validate(schema: Schema, value: JsonElement, path: String = "$"): List<SchemaViolation> {
        if (value is JsonNull) {
            return if (schema is Schema.Nullable) {
                emptyList()
            } else {
                listOf(SchemaViolation(path, "expected non-null value"))
            }
        }

        return when (schema) {
            is Schema.Nullable -> validate(schema.inner, value, path)
            is Schema.Str -> validateStr(schema, value, path)
            is Schema.Bool -> validateBool(value, path)
            is Schema.Num -> validateNum(schema, value, path)
            is Schema.Int -> validateInt(schema, value, path)
            is Schema.Arr -> validateArr(schema, value, path)
            is Schema.Obj -> validateObj(schema, value, path)
        }
    }

    private fun validateStr(schema: Schema.Str, value: JsonElement, path: String): List<SchemaViolation> {
        val primitive = value as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            return listOf(SchemaViolation(path, "expected a string"))
        }
        val text = primitive.content
        val violations = mutableListOf<SchemaViolation>()
        if (schema.enum != null && text !in schema.enum) {
            violations += SchemaViolation(path, "expected one of ${schema.enum} but was \"$text\"")
        }
        if (schema.minLength != null && text.length < schema.minLength) {
            violations += SchemaViolation(path, "expected length >= ${schema.minLength} but was ${text.length}")
        }
        if (schema.maxLength != null && text.length > schema.maxLength) {
            violations += SchemaViolation(path, "expected length <= ${schema.maxLength} but was ${text.length}")
        }
        return violations
    }

    private fun validateBool(value: JsonElement, path: String): List<SchemaViolation> {
        val primitive = value as? JsonPrimitive
        return if (primitive == null || primitive.isString || primitive.booleanOrNull == null) {
            listOf(SchemaViolation(path, "expected a boolean"))
        } else {
            emptyList()
        }
    }

    private fun validateNum(schema: Schema.Num, value: JsonElement, path: String): List<SchemaViolation> {
        val primitive = value as? JsonPrimitive
        val number = if (primitive == null || primitive.isString) null else primitive.doubleOrNull
        if (number == null) {
            return listOf(SchemaViolation(path, "expected a number"))
        }
        val violations = mutableListOf<SchemaViolation>()
        if (schema.minimum != null && number < schema.minimum) {
            violations += SchemaViolation(path, "expected >= ${schema.minimum} but was $number")
        }
        if (schema.maximum != null && number > schema.maximum) {
            violations += SchemaViolation(path, "expected <= ${schema.maximum} but was $number")
        }
        return violations
    }

    private fun validateInt(schema: Schema.Int, value: JsonElement, path: String): List<SchemaViolation> {
        val primitive = value as? JsonPrimitive
        val longValue = if (primitive == null || primitive.isString) null else primitive.content.toLongOrNull()
        if (longValue == null) {
            return listOf(SchemaViolation(path, "expected an integer"))
        }
        val violations = mutableListOf<SchemaViolation>()
        if (schema.minimum != null && longValue < schema.minimum) {
            violations += SchemaViolation(path, "expected >= ${schema.minimum} but was $longValue")
        }
        if (schema.maximum != null && longValue > schema.maximum) {
            violations += SchemaViolation(path, "expected <= ${schema.maximum} but was $longValue")
        }
        return violations
    }

    private fun validateArr(schema: Schema.Arr, value: JsonElement, path: String): List<SchemaViolation> {
        val array = value as? JsonArray
        if (array == null) {
            return listOf(SchemaViolation(path, "expected an array"))
        }
        val violations = mutableListOf<SchemaViolation>()
        if (schema.minItems != null && array.size < schema.minItems) {
            violations += SchemaViolation(path, "expected at least ${schema.minItems} items but was ${array.size}")
        }
        if (schema.maxItems != null && array.size > schema.maxItems) {
            violations += SchemaViolation(path, "expected at most ${schema.maxItems} items but was ${array.size}")
        }
        array.forEachIndexed { index, item ->
            violations += validate(schema.items, item, "$path[$index]")
        }
        return violations
    }

    private fun validateObj(schema: Schema.Obj, value: JsonElement, path: String): List<SchemaViolation> {
        val obj = value as? JsonObject
        if (obj == null) {
            return listOf(SchemaViolation(path, "expected an object"))
        }
        val violations = mutableListOf<SchemaViolation>()
        for (key in obj.keys) {
            if (key !in schema.properties) {
                violations += SchemaViolation("$path.$key", "unknown property")
            }
        }
        for (key in schema.required) {
            if (key !in obj) {
                violations += SchemaViolation("$path.$key", "missing required property")
            }
        }
        for ((key, propertySchema) in schema.properties) {
            val propertyValue = obj[key] ?: continue
            violations += validate(propertySchema, propertyValue, "$path.$key")
        }
        return violations
    }
}
