package eu.orellana.pizca.tool

import eu.orellana.pizca.ActionId
import eu.orellana.pizca.ErrorCodes
import eu.orellana.pizca.PizcaJson
import eu.orellana.pizca.RetryHint
import eu.orellana.pizca.RunId
import eu.orellana.pizca.SessionId
import eu.orellana.pizca.schema.Schema
import eu.orellana.pizca.schema.SchemaValidator
import eu.orellana.pizca.schema.SchemaViolation
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

@Serializable
public enum class ToolKind { READ, WRITE }

public sealed interface ValidationResult {
    public data object Valid : ValidationResult
    public data class Invalid(val message: String) : ValidationResult
}

public sealed interface ToolResult<out O> {
    public data class Success<O>(val value: O) : ToolResult<O>
    public data class Failure(val code: String, val message: String, val retry: RetryHint = RetryHint.NEVER) : ToolResult<Nothing>

    /** The tool cannot tell whether its side effect committed. Only meaningful for WRITE tools. */
    public data class Uncertain(val message: String) : ToolResult<Nothing>
}

public class BudgetSnapshot(public val remainingTurns: Int, public val remainingToolCalls: Int, public val remainingWall: Duration)

public class ToolContext(
    public val sessionId: SessionId,
    public val runId: RunId,
    public val actionId: ActionId,
    /** Stable across retries and across later model turns requesting the same logical action: "$toolName@$version:${canonical arguments JSON}". */
    public val idempotencyKey: String,
    public val budget: BudgetSnapshot,
)

public interface Tool<I, O> {
    public val name: String
    public val version: Int
    public val description: String
    public val kind: ToolKind get() = ToolKind.READ
    public val inputSerializer: KSerializer<I>
    public val outputSerializer: KSerializer<O>
    public val inputSchema: Schema.Obj

    /** Typed business validation after decoding. Default Valid. */
    public fun validate(input: I): ValidationResult = ValidationResult.Valid
    public suspend fun execute(input: I, context: ToolContext): ToolResult<O>
}

@Serializable
public data class ToolSpec(val name: String, val version: Int, val description: String, val inputSchema: Schema.Obj)

/** Runtime-facing erased view. */
public interface RegisteredTool {
    public val spec: ToolSpec
    public val kind: ToolKind

    /** Step 1: wire validity. */
    public fun validateSchema(arguments: JsonObject): List<SchemaViolation>

    /** Step 2: decode + typed validation. */
    public fun decode(arguments: JsonObject): DecodeResult

    /**
     * Step 3: execute an already-decoded input and encode the output. Exceptions other than
     * CancellationException are caught and become Failure(TOOL_ERROR) for READ tools and Uncertain
     * for WRITE tools. CancellationException is rethrown.
     */
    public suspend fun execute(decoded: Any?, context: ToolContext): ToolResult<JsonElement>
}

public sealed interface DecodeResult {
    public data class Decoded(val input: Any?) : DecodeResult
    public data class DecodeFailed(val message: String) : DecodeResult // serializer threw
    public data class Invalid(val message: String) : DecodeResult // Tool.validate said Invalid
}

internal class RegisteredToolImpl<I, O>(private val tool: Tool<I, O>) : RegisteredTool {
    override val spec: ToolSpec =
        ToolSpec(name = tool.name, version = tool.version, description = tool.description, inputSchema = tool.inputSchema)
    override val kind: ToolKind get() = tool.kind

    override fun validateSchema(arguments: JsonObject): List<SchemaViolation> =
        SchemaValidator.validate(tool.inputSchema, arguments)

    override fun decode(arguments: JsonObject): DecodeResult {
        val input =
            try {
                PizcaJson.decodeFromJsonElement(tool.inputSerializer, arguments)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return DecodeResult.DecodeFailed(e.message ?: "decode failed")
            }
        return when (val validation = tool.validate(input)) {
            is ValidationResult.Valid -> DecodeResult.Decoded(input)
            is ValidationResult.Invalid -> DecodeResult.Invalid(validation.message)
        }
    }

    override suspend fun execute(decoded: Any?, context: ToolContext): ToolResult<JsonElement> {
        @Suppress("UNCHECKED_CAST")
        val input = decoded as I
        val result =
            try {
                tool.execute(input, context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: e.toString()
                return if (tool.kind == ToolKind.WRITE) {
                    ToolResult.Uncertain(message)
                } else {
                    ToolResult.Failure(code = ErrorCodes.TOOL_ERROR, message = message)
                }
            }
        return when (result) {
            is ToolResult.Success -> ToolResult.Success(PizcaJson.encodeToJsonElement(tool.outputSerializer, result.value))
            is ToolResult.Failure -> result
            is ToolResult.Uncertain -> result
        }
    }
}
