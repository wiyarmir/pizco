package es.wiyarmir.pizco.tool

import arrow.core.raise.Raise
import arrow.core.raise.catch
import arrow.core.raise.context.raise
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.RetryHint
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.schema.SchemaValidator
import es.wiyarmir.pizco.schema.SchemaViolation
import kotlin.time.Duration
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

@Serializable
public enum class ToolKind {
  READ,
  WRITE,
}

public sealed interface ValidationResult {
  public data object Valid : ValidationResult

  public data class Invalid(val message: String) : ValidationResult
}

public sealed interface ToolFailure {
  public data class Failure(
    val code: String,
    val message: String,
    val retry: RetryHint = RetryHint.NEVER,
  ) : ToolFailure

  /** The tool cannot tell whether its side effect committed. Only meaningful for WRITE tools. */
  public data class Uncertain(val message: String) : ToolFailure
}

public sealed interface DecodeFailure {
  public data class Malformed(val message: String) : DecodeFailure // serializer threw

  public data class Invalid(val message: String) : DecodeFailure // Tool.validate said Invalid
}

public class BudgetSnapshot(
  public val remainingTurns: Int,
  public val remainingToolCalls: Int,
  public val remainingWall: Duration,
)

public class ToolContext(
  public val sessionId: SessionId,
  public val runId: RunId,
  public val actionId: ActionId,
  /**
   * Stable across retries and across later model turns requesting the same logical action:
   * "$toolName@$version:${key}", where `key` is the tool's own [Tool.operationKey] for this input
   * when it supplies one, else the canonical arguments JSON.
   */
  public val idempotencyKey: String,
  public val budget: BudgetSnapshot,
)

public interface Tool<I, O> {
  public val name: String
  public val version: Int
  public val description: String
  public val kind: ToolKind
    get() = ToolKind.READ

  public val inputSerializer: KSerializer<I>
  public val outputSerializer: KSerializer<O>
  public val inputSchema: Schema.Obj

  /** Typed business validation after decoding. Default Valid. */
  public fun validate(input: I): ValidationResult = ValidationResult.Valid

  /**
   * The application-level operation this call identifies, for idempotency: two calls with the same
   * non-null [operationKey] are the same logical operation regardless of their arguments. Returning
   * `null` (the default) falls back to the canonical arguments JSON as the key.
   */
  public fun operationKey(input: I): String? = null

  context(_: Raise<ToolFailure>)
  public suspend fun execute(input: I, context: ToolContext): O
}

@Serializable
public data class ToolSpec(
  val name: String,
  val version: Int,
  val description: String,
  val inputSchema: Schema.Obj,
)

/** Runtime-facing erased view. */
public interface RegisteredTool {
  public val spec: ToolSpec
  public val kind: ToolKind

  /** Step 1: wire validity. */
  public fun validateSchema(arguments: JsonObject): List<SchemaViolation>

  /** Step 2: decode + typed validation. */
  context(_: Raise<DecodeFailure>)
  public fun decode(arguments: JsonObject): Any?

  /** The tool's [Tool.operationKey] for an already-decoded input. */
  public fun operationKey(decoded: Any?): String?

  /**
   * Step 3: execute an already-decoded input and encode the output. Exceptions other than
   * CancellationException are caught and become Failure(TOOL_ERROR) for READ tools and Uncertain
   * for WRITE tools (Arrow catch); output encoding happens inside the same catch.
   */
  context(_: Raise<ToolFailure>)
  public suspend fun execute(decoded: Any?, context: ToolContext): JsonElement
}

internal class RegisteredToolImpl<I, O>(private val tool: Tool<I, O>) : RegisteredTool {
  override val spec: ToolSpec =
    ToolSpec(
      name = tool.name,
      version = tool.version,
      description = tool.description,
      inputSchema = tool.inputSchema,
    )
  override val kind: ToolKind
    get() = tool.kind

  override fun validateSchema(arguments: JsonObject): List<SchemaViolation> =
    SchemaValidator.validate(tool.inputSchema, arguments)

  context(_: Raise<DecodeFailure>)
  override fun decode(arguments: JsonObject): Any? {
    val input =
      catch({ PizcoJson.decodeFromJsonElement(tool.inputSerializer, arguments) }) { e ->
        raise(DecodeFailure.Malformed(e.message ?: "decode failed"))
      }
    return when (val validation = tool.validate(input)) {
      is ValidationResult.Valid -> input
      is ValidationResult.Invalid -> raise(DecodeFailure.Invalid(validation.message))
    }
  }

  override fun operationKey(decoded: Any?): String? {
    @Suppress("UNCHECKED_CAST") val input = decoded as I
    return tool.operationKey(input)
  }

  context(_: Raise<ToolFailure>)
  override suspend fun execute(decoded: Any?, context: ToolContext): JsonElement {
    @Suppress("UNCHECKED_CAST") val input = decoded as I
    return catch({
      PizcoJson.encodeToJsonElement(tool.outputSerializer, tool.execute(input, context))
    }) { e ->
      val message = e.message ?: e.toString()
      raise(
        if (tool.kind == ToolKind.WRITE) {
          ToolFailure.Uncertain(message)
        } else {
          ToolFailure.Failure(
            code = ErrorCodes.TOOL_ERROR,
            message = message,
            retry = RetryHint.NEVER,
          )
        }
      )
    }
  }
}
