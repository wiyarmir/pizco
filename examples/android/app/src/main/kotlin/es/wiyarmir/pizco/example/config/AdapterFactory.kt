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
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * An adapter together with the resources it owns. `OpenAiChatAdapter`'s `HttpClient` is
 * caller-owned — the adapter never closes it — so whoever created the client must close it, and
 * this handle is how that responsibility travels to the ViewModel that owns both.
 */
class AdapterHandle(val adapter: ModelAdapter, val close: () -> Unit)

fun interface AdapterFactory {
  fun create(config: HttpConfig): AdapterHandle
}

/**
 * HTTP when a base URL and a model are configured, [NoModelAdapter] otherwise, so the app runs with
 * no configuration at all.
 */
object DefaultAdapterFactory : AdapterFactory {
  override fun create(config: HttpConfig): AdapterHandle {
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
