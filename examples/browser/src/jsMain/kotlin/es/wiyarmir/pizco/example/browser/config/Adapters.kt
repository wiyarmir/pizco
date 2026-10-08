package es.wiyarmir.pizco.example.browser.config

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelIdentity
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private fun text(s: String, deltas: List<String> = listOf(s)) =
  ScriptedStep.Respond(ModelResponse(s, emptyList(), FinishReason.STOP), deltas = deltas)

private fun saveCall(baseRevision: Int) =
  ActionRequest(
    ActionId("call-${baseRevision + 1}"),
    DinnerToolNames.SAVE_PLAN,
    buildJsonObject {
      put("planId", JsonPrimitive("week-1"))
      put("baseRevision", JsonPrimitive(baseRevision))
      put("servings", JsonPrimitive(2 + baseRevision))
      put("recipeIds", JsonArray(listOf(JsonPrimitive("veg-chickpea-curry"))))
    },
  )

private fun Message.isSaveResult(): Boolean =
  this is Message.ToolResult && toolName == DinnerToolNames.SAVE_PLAN

private fun Message.isSuccessfulSave(): Boolean =
  isSaveResult() && (this as Message.ToolResult).outcome is ToolOutcome.Success

/**
 * Request-aware save: a request whose last message is the save tool's result is answered with text
 * — "Saved." for a success, "Save failed." for a failure; any other request asks for the next save
 * from the revision the transcript proves, counted from the *successful* save results already in
 * it, so a failed save never advances the base revision. A reload builds a fresh adapter, so the
 * script cannot rely on a step counter: it reads the transcript core sends (spec §5.2 reload
 * recovery, recreation).
 */
private val saveStep = ScriptedStep.Dynamic { request ->
  val last = request.messages.lastOrNull()
  when {
    last != null && last.isSuccessfulSave() -> text("Saved.", listOf("Sav", "ed."))
    last != null && last.isSaveResult() -> text("Save failed.")
    else -> {
      val saves = request.messages.count { it.isSuccessfulSave() }
      ScriptedStep.Respond(ModelResponse("", listOf(saveCall(saves)), FinishReason.TOOL_CALLS))
    }
  }
}

/** Deterministic scripts selected by `?script=`. Unknown names fall back to `text`. */
fun scriptedAdapter(name: String): ModelAdapter {
  val steps =
    when (name) {
      "save" -> List(16) { saveStep }
      "hang" -> listOf(ScriptedStep.Hang)
      "save-then-hang" -> listOf(saveStep, ScriptedStep.Hang)
      else -> listOf(text("Hello", listOf("Hel", "lo")), text("Hello again"))
    }
  return ScriptedModelAdapter(steps)
}

/**
 * Builds the real HTTP adapter on first use, so the API key is read from the password field at
 * runtime and never from the bundle, a query parameter or a build property (spec §4.3).
 *
 * The identity is [OpenAiChatAdapter]'s own, computed from the same base URL and model, because the
 * session's `modelId` is taken from it before any request is made. Without both there is no
 * identity to report, so construction fails rather than inventing one.
 */
class LazyHttpAdapter(config: Config, private val apiKey: () -> String?) : ModelAdapter {
  private val baseUrl: String =
    requireNotNull(config.baseUrl?.takeIf { it.isNotBlank() }) {
      "the baseUrl query parameter is required for adapter=http"
    }
  private val model: String =
    requireNotNull(config.model?.takeIf { it.isNotBlank() }) {
      "the model query parameter is required for adapter=http"
    }

  override val identity: ModelIdentity = ModelIdentity("openai-chat:$model@$baseUrl")
  override val capabilities: ModelCapabilities =
    ModelCapabilities(structuredActions = true, streaming = true)
  private var delegate: OpenAiChatAdapter? = null
  private var client: HttpClient? = null
  private var delegateKey: String? = null

  /** How many times a delegate was built; a test seam. */
  internal var builds: Int = 0
    private set

  /**
   * Builds the delegate on first use and rebuilds it whenever the key in the field differs from the
   * one it was built with (blank and absent are the same), so a key typed or corrected after the
   * first request is used by the next one. Runs are admitted one at a time, so the replaced client
   * is idle when it is closed.
   */
  override fun generate(request: ModelRequest): Flow<ModelEvent> {
    val key = apiKey()?.takeIf { it.isNotBlank() }
    val current = delegate
    val adapter =
      if (current != null && key == delegateKey) {
        current
      } else {
        client?.close()
        val fresh = HttpClient(Js)
        OpenAiChatAdapter(fresh, OpenAiChatConfig(baseUrl = baseUrl, model = model, apiKey = key))
          .also {
            client = fresh
            delegate = it
            delegateKey = key
            builds++
          }
      }
    return adapter.generate(request)
  }
}
