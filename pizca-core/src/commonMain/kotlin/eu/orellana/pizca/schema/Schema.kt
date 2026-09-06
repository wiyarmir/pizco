package eu.orellana.pizca.schema

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.putJsonArray

@Serializable
public sealed interface Schema {
    public val description: String?

    @Serializable
    @SerialName("string")
    public data class Str(
        override val description: String? = null,
        val enum: List<String>? = null,
        val minLength: kotlin.Int? = null,
        val maxLength: kotlin.Int? = null,
    ) : Schema

    @Serializable
    @SerialName("boolean")
    public data class Bool(override val description: String? = null) : Schema

    @Serializable
    @SerialName("number")
    public data class Num(
        override val description: String? = null,
        val minimum: Double? = null,
        val maximum: Double? = null,
    ) : Schema

    @Serializable
    @SerialName("integer")
    public data class Int(
        override val description: String? = null,
        val minimum: Long? = null,
        val maximum: Long? = null,
    ) : Schema

    @Serializable
    @SerialName("array")
    public data class Arr(
        val items: Schema,
        override val description: String? = null,
        val minItems: kotlin.Int? = null,
        val maxItems: kotlin.Int? = null,
    ) : Schema

    @Serializable
    @SerialName("object")
    public data class Obj(
        val properties: Map<String, Schema>,
        val required: Set<String> = properties.keys,
        override val description: String? = null,
    ) : Schema

    @Serializable
    @SerialName("nullable")
    public data class Nullable(val inner: Schema, override val description: String? = null) : Schema
}

/**
 * JSON Schema (draft 2020-12 compatible subset) rendering.
 * Objects always emit "additionalProperties": false. Nullable renders as {"anyOf":[inner,{"type":"null"}]}.
 */
public fun Schema.toJsonSchema(): JsonObject =
    when (this) {
        is Schema.Str ->
            buildJsonObject {
                put("type", JsonPrimitive("string"))
                description?.let { put("description", JsonPrimitive(it)) }
                enum?.let { values -> putJsonArray("enum") { values.forEach { add(JsonPrimitive(it)) } } }
                minLength?.let { put("minLength", JsonPrimitive(it)) }
                maxLength?.let { put("maxLength", JsonPrimitive(it)) }
            }
        is Schema.Bool ->
            buildJsonObject {
                put("type", JsonPrimitive("boolean"))
                description?.let { put("description", JsonPrimitive(it)) }
            }
        is Schema.Num ->
            buildJsonObject {
                put("type", JsonPrimitive("number"))
                description?.let { put("description", JsonPrimitive(it)) }
                minimum?.let { put("minimum", JsonPrimitive(it)) }
                maximum?.let { put("maximum", JsonPrimitive(it)) }
            }
        is Schema.Int ->
            buildJsonObject {
                put("type", JsonPrimitive("integer"))
                description?.let { put("description", JsonPrimitive(it)) }
                minimum?.let { put("minimum", JsonPrimitive(it)) }
                maximum?.let { put("maximum", JsonPrimitive(it)) }
            }
        is Schema.Arr ->
            buildJsonObject {
                put("type", JsonPrimitive("array"))
                put("items", items.toJsonSchema())
                description?.let { put("description", JsonPrimitive(it)) }
                minItems?.let { put("minItems", JsonPrimitive(it)) }
                maxItems?.let { put("maxItems", JsonPrimitive(it)) }
            }
        is Schema.Obj ->
            buildJsonObject {
                put("type", JsonPrimitive("object"))
                put("properties", buildJsonObject { properties.forEach { (key, value) -> put(key, value.toJsonSchema()) } })
                description?.let { put("description", JsonPrimitive(it)) }
                putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
                put("additionalProperties", JsonPrimitive(false))
            }
        is Schema.Nullable ->
            buildJsonObject {
                putJsonArray("anyOf") {
                    add(inner.toJsonSchema())
                    add(buildJsonObject { put("type", JsonPrimitive("null")) })
                }
                description?.let { put("description", JsonPrimitive(it)) }
            }
    }
