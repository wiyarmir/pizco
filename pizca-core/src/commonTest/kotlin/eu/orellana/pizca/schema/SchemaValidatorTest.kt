package eu.orellana.pizca.schema

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SchemaValidatorTest {
    private val objSchema =
        Schema.Obj(
            properties = mapOf("id" to Schema.Str(), "qty" to Schema.Int(minimum = 1)),
            required = setOf("id"),
        )

    @Test
    fun validObjectHasNoViolations() {
        val value = buildJsonObject { put("id", JsonPrimitive("a")); put("qty", JsonPrimitive(2L)) }
        assertEquals(emptyList(), SchemaValidator.validate(objSchema, value))
    }

    @Test
    fun unknownPropertyIsViolationAtItsPath() {
        val value = buildJsonObject { put("id", JsonPrimitive("a")); put("extra", JsonPrimitive("x")) }
        val violations = SchemaValidator.validate(objSchema, value)
        assertTrue(violations.any { it.path == "\$.extra" })
    }

    @Test
    fun missingRequiredPropertyIsViolationAtItsPath() {
        val value = buildJsonObject { put("qty", JsonPrimitive(2L)) }
        val violations = SchemaValidator.validate(objSchema, value)
        assertTrue(violations.any { it.path == "\$.id" })
    }

    @Test
    fun wrongTypeIsViolationAtItsPath() {
        val value = buildJsonObject { put("id", JsonPrimitive("a")); put("qty", JsonPrimitive("not a number")) }
        val violations = SchemaValidator.validate(objSchema, value)
        assertTrue(violations.any { it.path == "\$.qty" })
    }

    @Test
    fun integerRejectsNonIntegralNumber() {
        val value = buildJsonObject { put("id", JsonPrimitive("a")); put("qty", JsonPrimitive(1.5)) }
        val violations = SchemaValidator.validate(objSchema, value)
        assertTrue(violations.any { it.path == "\$.qty" })
    }

    @Test
    fun integerBelowMinimumIsViolation() {
        val value = buildJsonObject { put("id", JsonPrimitive("a")); put("qty", JsonPrimitive(0L)) }
        val violations = SchemaValidator.validate(objSchema, value)
        assertTrue(violations.any { it.path == "\$.qty" })
    }

    @Test
    fun stringNotInEnumIsViolation() {
        val schema = Schema.Str(enum = listOf("a", "b"))
        val violations = SchemaValidator.validate(schema, JsonPrimitive("c"))
        assertTrue(violations.any { it.path == "\$" })
    }

    @Test
    fun stringTooLongIsViolation() {
        val schema = Schema.Str(maxLength = 2)
        val violations = SchemaValidator.validate(schema, JsonPrimitive("abc"))
        assertTrue(violations.any { it.path == "\$" })
    }

    @Test
    fun arrayItemInvalidReportsPathWithIndex() {
        val schema = Schema.Arr(items = Schema.Str())
        val value = buildJsonArray { add(JsonPrimitive("ok")); add(JsonPrimitive(1L)) }
        val violations = SchemaValidator.validate(schema, value)
        assertTrue(violations.any { it.path == "\$[1]" })
    }

    @Test
    fun arrayTooManyItemsIsViolation() {
        val schema = Schema.Arr(items = Schema.Str(), maxItems = 1)
        val value = buildJsonArray { add(JsonPrimitive("a")); add(JsonPrimitive("b")) }
        val violations = SchemaValidator.validate(schema, value)
        assertTrue(violations.any { it.path == "\$" })
    }

    @Test
    fun nullAgainstNonNullableIsViolation() {
        val violations = SchemaValidator.validate(Schema.Str(), JsonNull)
        assertTrue(violations.any { it.path == "\$" })
    }

    @Test
    fun nullAgainstNullableIsValid() {
        val schema = Schema.Nullable(inner = Schema.Str())
        assertEquals(emptyList(), SchemaValidator.validate(schema, JsonNull))
    }

    @Test
    fun nestedObjectViolationReportsFullPath() {
        val schema =
            Schema.Obj(
                properties = mapOf("address" to Schema.Obj(properties = mapOf("city" to Schema.Str()))),
            )
        val value = buildJsonObject { put("address", buildJsonObject { put("city", JsonPrimitive(1L)) }) }
        val violations = SchemaValidator.validate(schema, value)
        assertTrue(violations.any { it.path == "\$.address.city" })
    }
}
