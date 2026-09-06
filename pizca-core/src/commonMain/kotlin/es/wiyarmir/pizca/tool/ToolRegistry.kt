package es.wiyarmir.pizca.tool

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

public class ToolRegistry private constructor(private val tools: Map<String, RegisteredTool>) {
    public val names: Set<String> get() = tools.keys

    public operator fun get(name: String): RegisteredTool? = tools[name]

    public fun specs(names: Set<String>): List<ToolSpec> =
        tools.values.filter { it.spec.name in names }.map { it.spec }

    public class Builder {
        private val tools = LinkedHashMap<String, RegisteredTool>()

        public fun <I, O> add(tool: Tool<I, O>): Builder {
            require(tool.name !in tools) { "Tool with name '${tool.name}' is already registered" }
            tools[tool.name] = RegisteredToolImpl(tool)
            return this
        }

        public fun build(): ToolRegistry = ToolRegistry(tools.toMap())
    }

    public companion object {
        public fun build(block: Builder.() -> Unit): ToolRegistry = Builder().apply(block).build()
    }
}

/**
 * Canonical JSON: object keys sorted recursively, arrays in order, no whitespace.
 *
 * Note: numbers are not normalized - `1e3` and `1000` canonicalize to different strings even
 * though they are numerically equal.
 */
public fun JsonElement.canonicalString(): String =
    when (this) {
        is JsonNull -> "null"
        is JsonPrimitive -> toString()
        is JsonArray -> joinToString(prefix = "[", postfix = "]", separator = ",") { it.canonicalString() }
        is JsonObject ->
            entries
                .sortedBy { it.key }
                .joinToString(prefix = "{", postfix = "}", separator = ",") { (key, value) ->
                    "${JsonPrimitive(key)}:${value.canonicalString()}"
                }
    }
