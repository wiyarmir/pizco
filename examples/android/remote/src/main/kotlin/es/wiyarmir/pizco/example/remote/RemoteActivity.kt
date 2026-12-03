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
import kotlin.coroutines.cancellation.CancellationException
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
 * session saved, or the exception that ended the run. Without both extras it shows how to launch
 * it. The platform's default network security applies: the server must be reachable over HTTPS.
 *
 * The request is sent once per launch: an activity recreated after a configuration change restores
 * its status from the saved state and never sends again. A run still in flight when the activity is
 * destroyed is cancelled and reported as interrupted.
 */
class RemoteActivity : Activity() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val client = HttpClient(OkHttp)
  private lateinit var status: TextView
  private var finished = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    status = TextView(this).apply { setPadding(32, 32, 32, 32) }
    setContentView(status)

    if (savedInstanceState != null) {
      val saved = savedInstanceState.getString(STATE_STATUS).orEmpty()
      finished = true
      status.text =
        if (savedInstanceState.getBoolean(STATE_FINISHED)) saved
        else "$saved\nInterrupted by a configuration change; not sent again."
      return
    }

    val baseUrl = intent.getStringExtra(EXTRA_BASE_URL)
    val model = intent.getStringExtra(EXTRA_MODEL)
    if (baseUrl.isNullOrBlank() || model.isNullOrBlank()) {
      finished = true
      status.text = "Launch with --es $EXTRA_BASE_URL <url> --es $EXTRA_MODEL <model>."
      return
    }
    status.text = "Planning dinner with $model…"
    scope.launch {
      val repository = InMemoryPlanRepository()
      val text = runCatching {
        RemoteDinner.session(
            OpenAiChatAdapter(client, OpenAiChatConfig(baseUrl = baseUrl, model = model)),
            DinnerService(RecipeCatalogues.V1, repository),
          )
          .send(RemoteDinner.USER_MESSAGE)
      }
        .fold(
          onSuccess = { result ->
            when (result) {
              is RunResult.Completed ->
                "saved ${repository.list().joinToString { it.planId }}, " +
                  "ledger ${repository.ledger().size}"
              else -> "run ended without completing: $result"
            }
          },
          onFailure = { error ->
            if (error is CancellationException) throw error
            "run failed: $error"
          },
        )
      runOnUiThread {
        finished = true
        status.text = text
      }
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString(STATE_STATUS, status.text.toString())
    outState.putBoolean(STATE_FINISHED, finished)
  }

  override fun onDestroy() {
    scope.cancel()
    client.close()
    super.onDestroy()
  }

  private companion object {
    const val EXTRA_BASE_URL = "pizcoBaseUrl"
    const val EXTRA_MODEL = "pizcoModel"
    const val STATE_STATUS = "status"
    const val STATE_FINISHED = "finished"
  }
}
