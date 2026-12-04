package es.wiyarmir.pizco

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

@Serializable
public data class ActionRequest(val id: ActionId, val toolName: String, val arguments: JsonObject)

@Serializable
public enum class RetryHint {
  NEVER,
  ADJUST_ARGUMENTS,
  LATER,
}

@Serializable
public sealed interface ToolOutcome {
  @Serializable
  @SerialName("success")
  public data class Success(val output: JsonElement) : ToolOutcome

  @Serializable
  @SerialName("failure")
  public data class Failure(val code: String, val message: String, val retry: RetryHint) :
    ToolOutcome
}

@Serializable
public sealed interface Message {
  /** A user turn: ordered [content] parts, never empty. */
  @Serializable
  @SerialName("user")
  public data class User(val content: List<UserPart>) : Message {
    public constructor(text: String) : this(listOf(UserPart.Text(text)))

    init {
      require(content.isNotEmpty()) { "a user message needs at least one part" }
    }

    /** The [UserPart.Text] parts joined with `"\n"`; images are skipped. Not serialized. */
    public val text: String
      get() = content.filterIsInstance<UserPart.Text>().joinToString("\n") { it.text }
  }

  @Serializable
  @SerialName("assistant")
  public data class Assistant(val text: String, val actions: List<ActionRequest> = emptyList()) :
    Message

  @Serializable
  @SerialName("tool_result")
  public data class ToolResult(
    val actionId: ActionId,
    val toolName: String,
    val outcome: ToolOutcome,
  ) : Message
}

/**
 * Stable, model-facing error codes produced by the runtime itself. Tools may use their own codes.
 */
public object ErrorCodes {
  public const val TOOL_NOT_AVAILABLE: String = "tool_not_available"
  public const val SCHEMA_INVALID: String = "schema_invalid"
  public const val DECODE_FAILED: String = "decode_failed"
  public const val INVALID_ARGUMENTS: String = "invalid_arguments"
  public const val DENIED: String = "denied"
  public const val DENIED_BY_USER: String = "denied_by_user"
  public const val ARGUMENTS_TOO_LARGE: String = "arguments_too_large"
  public const val RESULT_TOO_LARGE: String = "result_too_large"
  public const val TOOL_ERROR: String = "tool_error"

  /**
   * A previous attempt at this WRITE operation has an unknown outcome; the host must reconcile it.
   */
  public const val UNRESOLVED_WRITE: String = "unresolved_write"

  /**
   * The runtime interrupted this action (cancellation, deadline, host failure, or reopen) before it
   * produced a result; the model may retry (`RetryHint.LATER`).
   */
  public const val INTERRUPTED: String = "interrupted"
}

/**
 * The Json instance every core component uses: strict, no defaults encoded, class discriminator
 * "type".
 */
public val PizcoJson: Json = Json {
  classDiscriminator = "type"
  encodeDefaults = false
  ignoreUnknownKeys = false
  explicitNulls = false
}
