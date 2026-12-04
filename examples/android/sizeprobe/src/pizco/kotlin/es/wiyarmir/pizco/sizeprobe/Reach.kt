package es.wiyarmir.pizco.sizeprobe

import android.content.Intent
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import es.wiyarmir.pizco.model.llama.LlamaConfig
import es.wiyarmir.pizco.model.llama.LlamaEngine
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.tool.ToolRegistry
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * What a host reaches (P-15): a `Session` opened and sent one message over an `OpenAiChatAdapter`,
 * and over a `LlamaAdapter` from a loaded `LlamaEngine`. Each runs only when its intent extras are
 * present, which R8 cannot know, so R8 keeps both paths as a host's build would. No weights are
 * bundled: the model is a path on the device.
 */
internal fun reach(intent: Intent) {
  val baseUrl = intent.getStringExtra("pizco.baseUrl")
  val model = intent.getStringExtra("pizco.model")
  val modelPath = intent.getStringExtra("pizco.modelPath")
  CoroutineScope(Dispatchers.Default).launch {
    if (baseUrl != null && model != null) {
      HttpClient(OkHttp).use { client ->
        send(OpenAiChatAdapter(client, OpenAiChatConfig(baseUrl = baseUrl, model = model)))
      }
    }
    if (modelPath != null) {
      val engine = LlamaEngine.load(LlamaConfig(modelPath = modelPath))
      try {
        send(engine.adapter(constrained = true))
      } finally {
        engine.close()
      }
    }
  }
}

private suspend fun send(adapter: ModelAdapter) {
  val session =
    Session(
      SessionId("size-probe"),
      SessionConfig(adapter = adapter, tools = ToolRegistry.build {}, instructions = "Answer."),
    )
  session.open()
  session.send("Hello.")
}
