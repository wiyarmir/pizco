package es.wiyarmir.pizco.example.config

import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelIdentity
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import es.wiyarmir.pizco.model.llama.LlamaConfig
import es.wiyarmir.pizco.model.llama.LlamaEngine
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * An adapter together with the resources it owns. `OpenAiChatAdapter`'s `HttpClient` is
 * caller-owned — the adapter never closes it — and a [LlamaEngine] owns a loaded model and its
 * native context, so whoever created either must release it. This handle is how that responsibility
 * travels to the ViewModel that owns both.
 *
 * [close] is `suspend` because `LlamaEngine.close()` is: freeing the model is blocking native work
 * and it is refused while a generation is admitted, so it belongs on a dispatcher and inside a
 * coroutine, never behind a `runBlocking` on an app path.
 */
class AdapterHandle(val adapter: ModelAdapter, val close: suspend () -> Unit)

/**
 * Builds the adapter [AdapterConfig] names. `create` is `suspend` because loading a GGUF is real,
 * slow, blocking work that `LlamaEngine.load` performs on `Dispatchers.IO`.
 */
fun interface AdapterFactory {
  suspend fun create(config: AdapterConfig): AdapterHandle
}

/**
 * HTTP against a configured endpoint, an embedded llama.cpp engine for [AdapterConfig.Llama], and
 * [NoModelAdapter] otherwise, so the app runs with no configuration at all.
 */
object DefaultAdapterFactory : AdapterFactory {
  override suspend fun create(config: AdapterConfig): AdapterHandle =
    when (config) {
      is AdapterConfig.None -> AdapterHandle(NoModelAdapter) {}
      is AdapterConfig.Http -> http(config.config)
      is AdapterConfig.Llama -> llama(config)
    }

  private fun http(config: HttpConfig): AdapterHandle {
    if (!config.isConfigured) return AdapterHandle(NoModelAdapter) {}
    val client = HttpClient(OkHttp)
    val adapter =
      OpenAiChatAdapter(
        client,
        OpenAiChatConfig(
          baseUrl = checkNotNull(config.baseUrl),
          model = checkNotNull(config.model),
          apiKey = config.apiKey,
        ),
      )
    // HttpClient.close() is idempotent, so a double close (onCleared after an explicit swap) is
    // harmless.
    return AdapterHandle(adapter) { client.close() }
  }

  /**
   * One engine per handle, and the handle's close is the engine's: the app never holds a second
   * reference to it, so the ownership rule `pizco-model-llama`'s README states — whoever loaded the
   * engine closes it, and only after every generation over it has ended — is the ViewModel's
   * admission slot and nothing else.
   *
   * Everything but the model path and the mode is the pinned default (R-150): the evidence would
   * not describe this app if the app chose its own context size or sampling.
   */
  private suspend fun llama(config: AdapterConfig.Llama): AdapterHandle {
    val engine = LlamaEngine.load(LlamaConfig(modelPath = config.modelPath))
    return AdapterHandle(engine.adapter(config.constrained)) { engine.close() }
  }
}

/** Answers every turn with the same message and no tool calls. */
object NoModelAdapter : ModelAdapter {
  const val MESSAGE: String =
    "No model is configured. Open settings and enter a base URL and a model name."

  override val identity: ModelIdentity = ModelIdentity("no-model")

  /**
   * `structuredActions = true`, although this adapter never returns an action.
   *
   * The capability is about the *request*: core refuses to run a turn whose allowed tool set is
   * non-empty against an adapter that declares it cannot be given tool specs
   * (`RunResult.Failed(adapter_unsupported)`, before the adapter is called at all). The app always
   * registers two tools, so declaring `false` made every send in an unconfigured app fail with that
   * code and the message below never reached the screen — the opposite of spec §3's "the app still
   * runs". Accepting the specs and answering with text alone is a valid structured turn, which is
   * exactly what this adapter does.
   */
  override val capabilities: ModelCapabilities =
    ModelCapabilities(structuredActions = true, streaming = false)

  override fun generate(request: ModelRequest): Flow<ModelEvent> = flow {
    emit(ModelEvent.Complete(ModelResponse(text = MESSAGE, finishReason = FinishReason.STOP)))
  }
}
