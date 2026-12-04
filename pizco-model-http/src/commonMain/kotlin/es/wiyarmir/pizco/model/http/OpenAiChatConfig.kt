package es.wiyarmir.pizco.model.http

import es.wiyarmir.pizco.model.ImageInput
import kotlin.time.Duration

/**
 * Configuration for the OpenAI-compatible chat-completions adapter.
 *
 * @property baseUrl endpoint root, e.g. `https://api.openai.com/v1`.
 * @property model model identifier sent in the request body.
 * @property apiKey sent as `Authorization: Bearer` when present; never placed in the body or logs.
 * @property extraHeaders additional headers added to every request.
 * @property temperature sampling temperature, omitted when null.
 * @property seed sampling seed, omitted when null. Not a determinism guarantee: see
 *   [ResponseMetadata].
 * @property askUserToolName name of the synthetic tool the adapter advertises for questions.
 * @property requestTimeout adapter-level bound; `GenerationLimits.deadline` still applies.
 * @property maxEventBytes size bound for a single SSE event.
 * @property maxToolArgumentBytes size bound for the accumulated arguments of one tool call.
 * @property imageInput the image input the host knows the configured model accepts, reported as the
 *   adapter's [es.wiyarmir.pizco.model.ModelCapabilities.imageInput]. The adapter cannot discover
 *   it from an OpenAI-compatible server, so it is declared here; null (the default) means a message
 *   with an image is rejected at send.
 */
public data class OpenAiChatConfig(
  val baseUrl: String,
  val model: String,
  val apiKey: String? = null,
  val extraHeaders: Map<String, String> = emptyMap(),
  val temperature: Double? = null,
  val seed: Int? = null,
  val askUserToolName: String = "ask_user",
  val requestTimeout: Duration? = null,
  val maxEventBytes: Int = 1_048_576,
  val maxToolArgumentBytes: Int = 262_144,
  val imageInput: ImageInput? = null,
) {
  init {
    require(baseUrl.isNotBlank()) { "baseUrl must not be blank" }
    require(model.isNotBlank()) { "model must not be blank" }
    require(askUserToolName.matches(TOOL_NAME)) {
      "askUserToolName must match ${TOOL_NAME.pattern}, was '$askUserToolName'"
    }
    require(maxEventBytes > 0) { "maxEventBytes must be positive, was $maxEventBytes" }
    require(maxToolArgumentBytes > 0) {
      "maxToolArgumentBytes must be positive, was $maxToolArgumentBytes"
    }
  }

  private companion object {
    val TOOL_NAME = Regex("[a-zA-Z0-9_-]{1,64}")
  }
}
