package eu.orellana.pizca.testing

import eu.orellana.pizca.schema.Schema
import eu.orellana.pizca.tool.Tool
import eu.orellana.pizca.tool.ToolContext
import eu.orellana.pizca.tool.ToolKind
import eu.orellana.pizca.tool.ToolResult
import eu.orellana.pizca.tool.ValidationResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Records every execute() call; behaviour is set per instance. */
public class RecordingTool<I, O>(
    override val name: String,
    override val inputSerializer: KSerializer<I>,
    override val outputSerializer: KSerializer<O>,
    override val inputSchema: Schema.Obj,
    override val kind: ToolKind = ToolKind.READ,
    override val version: Int = 1,
    override val description: String = name,
    private val validator: (I) -> ValidationResult = { ValidationResult.Valid },
    private val behaviour: suspend (I, ToolContext) -> ToolResult<O>,
) : Tool<I, O> {
    private val mutex = Mutex()
    private val _invocations = mutableListOf<Pair<I, ToolContext>>()

    public val invocations: List<Pair<I, ToolContext>> get() = _invocations
    public val invocationCount: Int get() = _invocations.size

    override fun validate(input: I): ValidationResult = validator(input)

    override suspend fun execute(input: I, context: ToolContext): ToolResult<O> {
        mutex.withLock { _invocations.add(input to context) }
        return behaviour(input, context)
    }
}

/** Ready-made tools used throughout the loop suite. */
@Serializable
public data class EchoInput(val text: String)

@Serializable
public data class EchoOutput(val echoed: String)

public val ECHO_SCHEMA: Schema.Obj = Schema.Obj(mapOf("text" to Schema.Str(maxLength = 100)))

public fun echoTool(
    kind: ToolKind = ToolKind.READ,
    behaviour: suspend (EchoInput, ToolContext) -> ToolResult<EchoOutput> = { i, _ -> ToolResult.Success(EchoOutput(i.text)) },
): RecordingTool<EchoInput, EchoOutput> =
    RecordingTool(
        name = "echo",
        inputSerializer = EchoInput.serializer(),
        outputSerializer = EchoOutput.serializer(),
        inputSchema = ECHO_SCHEMA,
        kind = kind,
        behaviour = behaviour,
    )

public fun echoArgs(text: String): JsonObject = buildJsonObject { put("text", text) }
