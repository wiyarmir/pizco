package es.wiyarmir.pizco.example.remote

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.examples.dinner.DinnerInstructions
import es.wiyarmir.pizco.examples.dinner.DinnerPolicy
import es.wiyarmir.pizco.examples.dinner.DinnerService
import es.wiyarmir.pizco.examples.dinner.DinnerTools
import es.wiyarmir.pizco.examples.dinner.InMemoryPlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.SaveMode
import es.wiyarmir.pizco.examples.dinner.ToolDecorator
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.tool.Tool
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** The dinner session this app runs, with whichever model adapter the caller hands it. */
object RemoteDinner {
  const val USER_MESSAGE: String =
    "Plan two quick vegetarian dinners for two and save them as plan-1."

  private val identity =
    object : ToolDecorator {
      override fun <I, O> decorate(tool: Tool<I, O>): Tool<I, O> = tool
    }

  fun session(
    adapter: ModelAdapter,
    service: DinnerService,
    decorator: ToolDecorator = identity,
    deduplicateWrites: Boolean = true,
  ): Session =
    Session(
      SessionId("dinner-1"),
      SessionConfig(
        adapter = adapter,
        tools = DinnerTools.registry(service, EpochClock { 0L }, decorator),
        instructions = DinnerInstructions.SYSTEM,
        policy = DinnerPolicy(SaveMode.ALLOW),
        store = InMemorySessionStore(),
        deduplicateWrites = deduplicateWrites,
      ),
    )
}

/**
 * Sends the dinner request once to the OpenAI-compatible server named by the `pizcoBaseUrl` and
 * `pizcoModel` string extras, through the HTTP adapter on Ktor's OkHttp engine, and shows what the
 * session saved. Without both extras it shows how to launch it. The platform's default network
 * security applies: the server must be reachable over HTTPS.
 */
class RemoteActivity : Activity() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val client = HttpClient(OkHttp)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val status = TextView(this).apply { setPadding(32, 32, 32, 32) }
    setContentView(status)

    val baseUrl = intent.getStringExtra(EXTRA_BASE_URL)
    val model = intent.getStringExtra(EXTRA_MODEL)
    if (baseUrl.isNullOrBlank() || model.isNullOrBlank()) {
      status.text = "Launch with --es $EXTRA_BASE_URL <url> --es $EXTRA_MODEL <model>."
      return
    }
    status.text = "Planning dinner with $model…"
    scope.launch {
      val repository = InMemoryPlanRepository()
      val result =
        RemoteDinner.session(
            OpenAiChatAdapter(client, OpenAiChatConfig(baseUrl = baseUrl, model = model)),
            DinnerService(RecipeCatalogues.V1, repository),
          )
          .send(RemoteDinner.USER_MESSAGE)
      val text =
        when (result) {
          is RunResult.Completed ->
            "saved ${repository.list().joinToString { it.planId }}, " +
              "ledger ${repository.ledger().size}"
          else -> "run ended without completing: $result"
        }
      runOnUiThread { status.text = text }
    }
  }

  override fun onDestroy() {
    scope.cancel()
    client.close()
    super.onDestroy()
  }

  private companion object {
    const val EXTRA_BASE_URL = "pizcoBaseUrl"
    const val EXTRA_MODEL = "pizcoModel"
  }
}
