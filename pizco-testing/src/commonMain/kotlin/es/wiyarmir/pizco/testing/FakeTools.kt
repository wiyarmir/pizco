package es.wiyarmir.pizco.testing

import arrow.core.raise.Raise
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ValidationResult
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
  private val operationKeyFn: (I) -> String? = { null },
  private val behaviour: suspend Raise<ToolFailure>.(I, ToolContext) -> O,
) : Tool<I, O> {
  private val mutex = Mutex()
  private val _invocations = mutableListOf<Pair<I, ToolContext>>()

  public val invocations: List<Pair<I, ToolContext>>
    get() = _invocations

  public val invocationCount: Int
    get() = _invocations.size

  override fun validate(input: I): ValidationResult = validator(input)

  override fun operationKey(input: I): String? = operationKeyFn(input)

  context(raise: Raise<ToolFailure>)
  override suspend fun execute(input: I, context: ToolContext): O {
    mutex.withLock { _invocations.add(input to context) }
    return raise.behaviour(input, context)
  }
}

/** Ready-made tools used throughout the loop suite. */
@Serializable public data class EchoInput(val text: String)

@Serializable public data class EchoOutput(val echoed: String)

public val ECHO_SCHEMA: Schema.Obj = Schema.Obj(mapOf("text" to Schema.Str(maxLength = 100)))

public fun echoTool(
  kind: ToolKind = ToolKind.READ,
  behaviour: suspend Raise<ToolFailure>.(EchoInput, ToolContext) -> EchoOutput = { i, _ ->
    EchoOutput(i.text)
  },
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

/**
 * A WRITE tool whose input carries a schema-allowed `attempt` field the model can vary
 * independently of `text`, and whose [Tool.operationKey] is derived from [attemptKeyOf] - used to
 * exercise a tool-supplied [Tool.operationKey] (rather than the canonical-arguments default) in
 * both directions: grouping different arguments into one operation, and keeping identical-looking
 * arguments distinct.
 */
@Serializable public data class AttemptInput(val text: String, val attempt: Int)

public val ATTEMPT_SCHEMA: Schema.Obj =
  Schema.Obj(mapOf("text" to Schema.Str(maxLength = 100), "attempt" to Schema.Int()))

public fun attemptArgs(text: String, attempt: Int): JsonObject = buildJsonObject {
  put("text", text)
  put("attempt", attempt)
}

public fun attemptTool(
  operationKeyFn: (AttemptInput) -> String?,
  behaviour: suspend Raise<ToolFailure>.(AttemptInput, ToolContext) -> EchoOutput = { i, _ ->
    EchoOutput(i.text)
  },
): RecordingTool<AttemptInput, EchoOutput> =
  RecordingTool(
    name = "attempt",
    inputSerializer = AttemptInput.serializer(),
    outputSerializer = EchoOutput.serializer(),
    inputSchema = ATTEMPT_SCHEMA,
    kind = ToolKind.WRITE,
    operationKeyFn = operationKeyFn,
    behaviour = behaviour,
  )
