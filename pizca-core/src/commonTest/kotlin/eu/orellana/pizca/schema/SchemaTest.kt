package eu.orellana.pizca.schema

import eu.orellana.pizca.PizcaJson
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class SchemaTest {
    @Test
    fun objSchemaRendersRequiredAndAdditionalPropertiesFalse() {
        val schema =
            Schema.Obj(
                properties = mapOf("id" to Schema.Str(), "qty" to Schema.Int(minimum = 1)),
                required = setOf("id"),
            )

        val expected =
            buildJsonObject {
                put("type", JsonPrimitive("object"))
                putJsonObject("properties") {
                    putJsonObject("id") { put("type", JsonPrimitive("string")) }
                    putJsonObject("qty") {
                        put("type", JsonPrimitive("integer"))
                        put("minimum", JsonPrimitive(1L))
                    }
                }
                putJsonArray("required") { add(JsonPrimitive("id")) }
                put("additionalProperties", JsonPrimitive(false))
            }

        assertEquals(expected, schema.toJsonSchema())
    }

    @Test
    fun nullableRendersAsAnyOfWithNullType() {
        val schema = Schema.Nullable(inner = Schema.Str())

        val expected =
            buildJsonObject {
                putJsonArray("anyOf") {
                    add(
                        buildJsonObject { put("type", JsonPrimitive("string")) },
                    )
                    add(
                        buildJsonObject { put("type", JsonPrimitive("null")) },
                    )
                }
            }

        assertEquals(expected, schema.toJsonSchema())
    }

    @Test
    fun enumRendersAsEnumArray() {
        val schema = Schema.Str(enum = listOf("a", "b"))

        val expected =
            buildJsonObject {
                put("type", JsonPrimitive("string"))
                putJsonArray("enum") {
                    add(JsonPrimitive("a"))
                    add(JsonPrimitive("b"))
                }
            }

        assertEquals(expected, schema.toJsonSchema())
    }

    @Test
    fun schemaRoundTripsThroughPizcaJson() {
        val schema: Schema =
            Schema.Obj(
                properties =
                    mapOf(
                        "id" to Schema.Str(description = "identifier"),
                        "tags" to Schema.Arr(items = Schema.Str(), minItems = 0, maxItems = 5),
                        "nickname" to Schema.Nullable(inner = Schema.Str()),
                    ),
            )

        val encoded = PizcaJson.encodeToString(schema)
        val decoded = PizcaJson.decodeFromString<Schema>(encoded)

        assertEquals(schema, decoded)
    }
}
