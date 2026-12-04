package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.schema.toJsonSchema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlin.time.Duration
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Everything the engine binding needs for one generation. `remaining` is core's deadline as a
 * duration; the binding turns it into a host monotonic deadline at generate start. The chat
 * template, the generation prefix and thinking suppression are the binding's business, not this
 * module's.
 */
public data class PreparedRequest(
  val messages: List<ChatMessage>,
  /** null in unconstrained mode; nothing else differs between the two modes. */
  val grammar: String?,
  val maxOutputTokens: Int?,
  val remaining: Duration?,
  val unenforced: List<Unenforced>,
)

/** A request carried image input, which no llama binding accepts. */
internal class UnsupportedInputException(val code: String, message: String) :
  RuntimeException(message)

/**
 * The one action protocol the JVM/Android adapter, the Apple bridge and the evaluation harness all
 * speak. Stateless and model-independent: it renders a [ModelRequest] into role/content messages
 * plus an optional GBNF grammar, and decodes one complete engine output back into a
 * [ModelResponse].
 *
 * `LlamaProtocol` is declared here rather than in a file of its own because its three members are
 * one facade over the envelope ([Envelope]), the grammar ([GrammarBuilder]) and the incremental
 * extractor ([RespondTextMachine]), and a Kotlin object cannot be split across files.
 */
public object LlamaProtocol {

  /** @throws UnsupportedInputException when [request] holds an image part or image bytes. */
  public fun prepare(request: ModelRequest, constrained: Boolean): PreparedRequest {
    if (
      request.images.isNotEmpty() ||
        request.messages.any { message ->
          message is Message.User && message.content.any { it is UserPart.Image }
        }
    ) {
      throw UnsupportedInputException(
        LlamaCodes.UNSUPPORTED_INPUT,
        "the llama engine does not accept image input",
      )
    }
    val grammar = GrammarBuilder.build(request.tools)
    return PreparedRequest(
      messages = listOf(systemMessage(request)) + request.messages.map(::render),
      grammar = if (constrained) grammar.text else null,
      maxOutputTokens = request.limits.maxOutputTokens,
      remaining = request.limits.deadline,
      unenforced = grammar.unenforced,
    )
  }

  /**
   * Decodes one complete engine output. [stoppedOnLength] says the engine stopped on the
   * output-token limit rather than on an end-of-turn token; only then is an unfinished object
   * reported as [DecodeResult.Truncated]. [actionIds] mints the `ActionId` for a `call`; it is
   * injected so tests and fixtures are deterministic.
   */
  public fun decode(
    output: String,
    request: ModelRequest,
    stoppedOnLength: Boolean,
    actionIds: () -> ActionId,
  ): DecodeResult {
    val start = output.indexOfFirst { !it.isWhitespace() }
    if (start < 0 || output[start] != '{') {
      return if (stoppedOnLength) {
        DecodeResult.Truncated(LlamaCodes.INCOMPLETE_ENVELOPE)
      } else {
        DecodeResult.Invalid(LlamaCodes.NO_LEADING_OBJECT)
      }
    }
    val end =
      Envelope.objectEnd(output, start)
        ?: return if (stoppedOnLength) {
          DecodeResult.Truncated(LlamaCodes.INCOMPLETE_ENVELOPE)
        } else {
          DecodeResult.Invalid(LlamaCodes.MALFORMED_JSON)
        }
    if (output.substring(end).any { !it.isWhitespace() }) {
      return DecodeResult.Invalid(LlamaCodes.TRAILING_TEXT)
    }
    val envelope =
      Envelope.parse(output.substring(start, end))
        ?: return DecodeResult.Invalid(LlamaCodes.MALFORMED_JSON)

    val action =
      envelope.string(Envelope.ACTION) ?: return DecodeResult.Invalid(LlamaCodes.MISSING_ACTION)
    return when (action) {
      Envelope.RESPOND -> {
        val text =
          envelope.string(Envelope.TEXT)
            ?: return DecodeResult.Invalid(LlamaCodes.MALFORMED_ENVELOPE)
        DecodeResult.Response(ModelResponse(text, finishReason = FinishReason.STOP))
      }
      Envelope.ASK_USER -> {
        val question =
          envelope.string(Envelope.QUESTION)
            ?: return DecodeResult.Invalid(LlamaCodes.MALFORMED_ENVELOPE)
        DecodeResult.Response(ModelResponse(question, finishReason = FinishReason.ASK_USER))
      }
      Envelope.CALL -> {
        val tool =
          envelope.string(Envelope.TOOL)
            ?: return DecodeResult.Invalid(LlamaCodes.MALFORMED_ENVELOPE)
        if (request.tools.none { it.name == tool }) {
          return DecodeResult.Invalid(LlamaCodes.UNKNOWN_TOOL)
        }
        val arguments =
          envelope[Envelope.ARGUMENTS] as? JsonObject
            ?: return DecodeResult.Invalid(LlamaCodes.MALFORMED_ENVELOPE)
        DecodeResult.Response(
          ModelResponse(
            text = "",
            actions = listOf(ActionRequest(actionIds(), tool, arguments)),
            finishReason = FinishReason.TOOL_CALLS,
          )
        )
      }
      else -> DecodeResult.Invalid(LlamaCodes.UNKNOWN_ACTION)
    }
  }

  /**
   * Incremental extraction of `respond.text` from the engine's token stream, so a reply can stream
   * to the user without ever showing envelope syntax. Any other envelope yields nothing: no tool is
   * ever dispatched from a partial envelope.
   *
   * One instance per generation; not thread-safe, and the caller feeds it from one place.
   *
   * **The binding owns UTF-8 reassembly.** [feed] takes a Kotlin `String`, so it can only see whole
   * code points; it handles a UTF-16 surrogate pair split across two calls, and nothing below that.
   * llama.cpp's `llama_token_to_piece` does split a multi-byte character across tokens, so a
   * binding that decoded each token's bytes on their own would stream mojibake past this class.
   * Every binding must buffer an incomplete UTF-8 byte sequence and call [feed] only with complete
   * code points (R-157).
   */
  public class Extractor {
    private val machine = RespondTextMachine()

    /** The visible text this chunk added, or null when it added none. */
    public fun feed(text: String): String? = machine.feed(text)

    /**
     * Ends the stream. Returns any withheld text that is still valid, or null: an unterminated
     * escape or an unpaired surrogate at the end of generation is dropped rather than emitted.
     */
    public fun finish(): String? = machine.finish()
  }

  private fun systemMessage(request: ModelRequest): ChatMessage {
    val sections = mutableListOf(request.instructions.trim(), Envelope.RULES, tools(request.tools))
    request.repairHint?.let { sections.add(it) }
    return ChatMessage("system", sections.filter { it.isNotEmpty() }.joinToString("\n\n"))
  }

  private fun tools(tools: List<ToolSpec>): String =
    if (tools.isEmpty()) {
      """No tools are available: never use the "call" action."""
    } else {
      buildString {
        append("Tools:")
        tools.forEach { tool ->
          append('\n')
          append(
            Envelope.json.encodeToString(
              JsonElement.serializer(),
              buildJsonObject {
                put("name", JsonPrimitive(tool.name))
                put("description", JsonPrimitive(tool.description))
                put("parameters", tool.inputSchema.toJsonSchema())
              },
            )
          )
        }
      }
    }

  private fun render(message: Message): ChatMessage =
    when (message) {
      is Message.User -> ChatMessage("user", message.text)
      is Message.Assistant ->
        ChatMessage(
          "assistant",
          // Core cannot tell a persisted question from a plain reply after a reopen, so every
          // actionless assistant message is the canonical respond envelope (design §2.2).
          message.actions.firstOrNull()?.let { Envelope.call(it) }
            ?: Envelope.respond(message.text),
        )
      is Message.ToolResult ->
        ChatMessage(
          "tool",
          Envelope.toolResult(message.actionId.value, message.toolName, message.outcome),
        )
    }

  private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.jsonPrimitive?.content
}
