package es.wiyarmir.pizca.testing

import arrow.core.raise.Raise
import es.wiyarmir.pizca.schema.Schema
import es.wiyarmir.pizca.tool.Tool
import es.wiyarmir.pizca.tool.ToolContext
import es.wiyarmir.pizca.tool.ToolFailure
import es.wiyarmir.pizca.tool.ToolKind
import es.wiyarmir.pizca.tool.ValidationResult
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
    private val behaviour: suspend Raise<ToolFailure>.(I, ToolContext) -> O,
) : Tool<I, O> {
    private val mutex = Mutex()
    private val _invocations = mutableListOf<Pair<I, ToolContext>>()

    public val invocations: List<Pair<I, ToolContext>> get() = _invocations
    public val invocationCount: Int get() = _invocations.size

    override fun validate(input: I): ValidationResult = validator(input)

    context(raise: Raise<ToolFailure>)
    override suspend fun execute(input: I, context: ToolContext): O {
        mutex.withLock { _invocations.add(input to context) }
        return raise.behaviour(input, context)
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
    behaviour: suspend Raise<ToolFailure>.(EchoInput, ToolContext) -> EchoOutput = { i, _ -> EchoOutput(i.text) },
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
