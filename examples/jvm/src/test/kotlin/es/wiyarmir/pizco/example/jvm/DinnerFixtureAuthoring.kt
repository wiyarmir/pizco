package es.wiyarmir.pizco.example.jvm

import es.wiyarmir.pizco.examples.dinner.DinnerService
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.InMemoryPlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.model.http.replay.Fixture
import es.wiyarmir.pizco.model.http.replay.FixtureJson
import es.wiyarmir.pizco.model.http.replay.FixtureRecorder
import es.wiyarmir.pizco.runtime.RunResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Regenerates `src/main/resources/fixtures/dinner-save-plan.json` from [DinnerScript].
 *
 * Ignored by default, like the library's `FixtureAuthoringTest`: it writes into the source tree,
 * and a fixture is reviewed as a committed diff, not silently rewritten by every build. Run it
 * deliberately (drop the `@Ignore`), read the diff, restore the `@Ignore`.
 *
 * The session runs for real over the HTTP adapter; only the server is scripted, by [MockEngine]
 * answering with server-sent events. The recorder captures the requests exactly as the adapter
 * encoded them, so the replay in [DinnerReplayTest] matches what this code really sends.
 */
class DinnerFixtureAuthoring {

  @Test
  @Ignore
  fun regenerate(): Unit = runBlocking {
    val responses =
      listOf(
        sse(
          toolCall("call_1", DinnerToolNames.SEARCH, DinnerScript.searchArguments),
          finish("tool_calls"),
        ),
        sse(
          toolCall("call_2", DinnerToolNames.SAVE_PLAN, DinnerScript.saveArguments),
          finish("tool_calls"),
        ),
        sse(content(DinnerScript.REPLY), finish("stop")),
      )
    val served = AtomicInteger()
    val server = MockEngine {
      respond(
        ByteReadChannel(responses[served.getAndIncrement()]),
        HttpStatusCode.OK,
        headersOf("Content-Type", "text/event-stream"),
      )
    }
    val recorder = FixtureRecorder(server, DinnerDemo.config)
    val repository = InMemoryPlanRepository()

    val result =
      HttpClient(recorder).use { client ->
        DinnerDemo.session(
            OpenAiChatAdapter(client, DinnerDemo.config),
            DinnerService(RecipeCatalogues.V1, repository),
          )
          .send(DinnerDemo.USER_MESSAGE)
      }
    recorder.awaitCaptures()

    assertIs<RunResult.Completed>(result, "$result")
    assertEquals(1, repository.ledger().size)
    val fixture: Fixture =
      recorder
        .toFixture(DinnerDemo.FIXTURE_NAME, serverKind = "other", model = DinnerDemo.config.model)
        .copy(recordedAt = RECORDED_AT, synthetic = true)
    File("src/main/resources/${DinnerDemo.FIXTURE_RESOURCE}")
      .writeText(FixtureJson.encodeToString(Fixture.serializer(), fixture) + "\n")
  }

  private fun sse(vararg payloads: JsonObject): String =
    payloads.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n"

  private fun toolCall(id: String, name: String, arguments: JsonObject) = choice {
    putJsonArray("tool_calls") {
      addJsonObject {
        put("index", 0)
        put("id", id)
        put("type", "function")
        putJsonObject("function") {
          put("name", name)
          put("arguments", arguments.toString())
        }
      }
    }
  }

  private fun content(text: String) = choice { put("content", text) }

  private fun finish(reason: String) = buildJsonObject {
    putJsonArray("choices") {
      addJsonObject {
        put("index", 0)
        putJsonObject("delta") {}
        put("finish_reason", reason)
      }
    }
  }

  private fun choice(delta: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) =
    buildJsonObject {
      putJsonArray("choices") {
        addJsonObject {
          put("index", 0)
          putJsonObject("delta", delta)
        }
      }
    }

  private companion object {
    /** Fixed: an authored fixture must not churn on every regeneration. */
    const val RECORDED_AT = "2026-12-03T00:00:00Z"
  }
}
