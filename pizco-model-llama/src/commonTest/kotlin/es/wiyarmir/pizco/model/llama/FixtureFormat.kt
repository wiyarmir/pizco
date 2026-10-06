package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The committed fixture format. Every file is self-describing — a `name`, a `description`, an
 * `input` and an `expected` — and uses nothing Kotlin-only: durations are whole milliseconds, so
 * Task 7's Swift bridge replays the very same files.
 */
val fixtureJson: Json = Json {
  classDiscriminator = "type"
  encodeDefaults = false
  explicitNulls = false
  ignoreUnknownKeys = false
  prettyPrint = true
  prettyPrintIndent = "  "
}

@Serializable
data class FixtureLimits(val maxOutputTokens: Int? = null, val deadlineMillis: Long? = null)

@Serializable
data class FixtureRequest(
  val instructions: String,
  val messages: List<Message> = emptyList(),
  val tools: List<ToolSpec> = emptyList(),
  val limits: FixtureLimits = FixtureLimits(),
  val repairHint: String? = null,
) {
  fun toModelRequest(): ModelRequest =
    ModelRequest(
      instructions = instructions,
      messages = messages,
      tools = tools,
      limits =
        GenerationLimits(
          maxOutputTokens = limits.maxOutputTokens,
          deadline = limits.deadlineMillis?.milliseconds,
        ),
      repairHint = repairHint,
    )

  /**
   * Drops core's deadline, which is live wall time remaining and would make a recorded fixture
   * differ on every run. The deadline is passed straight through by `prepare`; other fixtures cover
   * it with a fixed value.
   */
  fun withoutDeadline(): FixtureRequest = copy(limits = limits.copy(deadlineMillis = null))

  companion object {
    fun of(request: ModelRequest): FixtureRequest =
      FixtureRequest(
        instructions = request.instructions,
        messages = request.messages,
        tools = request.tools,
        limits =
          FixtureLimits(
            maxOutputTokens = request.limits.maxOutputTokens,
            deadlineMillis = request.limits.deadline?.inWholeMilliseconds,
          ),
        repairHint = request.repairHint,
      )
  }
}

@Serializable
data class PrepareFixture(
  val name: String,
  val description: String,
  val input: PrepareInput,
  val expected: PrepareExpected,
)

@Serializable data class PrepareInput(val constrained: Boolean, val request: FixtureRequest)

@Serializable
data class PrepareExpected(
  val messages: List<ChatMessage>,
  val grammar: String? = null,
  val maxOutputTokens: Int? = null,
  val remainingMillis: Long? = null,
  val unenforced: List<Unenforced> = emptyList(),
)

@Serializable
data class DecodeFixture(
  val name: String,
  val description: String,
  val input: DecodeInput,
  val expected: DecodeExpected,
)

@Serializable
data class DecodeInput(
  val output: String,
  val stoppedOnLength: Boolean = false,
  /** Tool names the request offered; only the names matter to decoding. */
  val tools: List<String> = emptyList(),
  /** The ids the injected minter hands out, in order. */
  val actionIds: List<String> = emptyList(),
)

@Serializable
data class DecodeExpected(
  /** response | invalid | truncated */
  val kind: String,
  val reason: String? = null,
  val response: ModelResponse? = null,
)

@Serializable
data class ExtractFixture(
  val name: String,
  val description: String,
  val input: ExtractInput,
  val expected: ExtractExpected,
)

@Serializable data class ExtractInput(val chunks: List<String>)

@Serializable
data class ExtractExpected(
  /** One entry per chunk: the text that chunk emitted, or null. */
  val emissions: List<String?>,
  val finish: String? = null,
)

fun toolSpecNamed(name: String): ToolSpec =
  ToolSpec(
    name = name,
    version = 1,
    description = "the $name tool",
    inputSchema = Schema.Obj(emptyMap()),
  )
