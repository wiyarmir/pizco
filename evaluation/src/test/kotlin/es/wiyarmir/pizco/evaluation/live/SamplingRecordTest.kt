package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.evaluation.ConversationEntry
import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.ExpectedOutcome
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import es.wiyarmir.pizco.model.http.replay.FixtureRecorder
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * `runBlocking`, not `runTest`: the HTTP adapter bounds its request with `withTimeoutOrNull`, which
 * a virtual clock trips before the mock engine ever answers.
 *
 * The recorded `sampling.requested.seed` is the seed that actually left the process: the outbound
 * body is read back from the fixture recorder rather than from the runner's own copy of the number.
 */
class SamplingRecordTest {

  private val sse =
    "data: {\"model\":\"m-1\",\"system_fingerprint\":\"fp_test\"," +
      "\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Nothing to plan.\"}}]}\n\n" +
      "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
      "data: [DONE]\n\n"

  @Test
  fun recordedSeedEqualsTheSeedOnTheWire() = runBlocking {
    val config = OpenAiChatConfig(baseUrl = "https://api.test/v1", model = "m-1")
    val recorder =
      FixtureRecorder(
        MockEngine {
          respond(
            ByteReadChannel(sse),
            HttpStatusCode.OK,
            headersOf(HttpHeaders.ContentType, "text/event-stream"),
          )
        },
        config,
      )
    val client = HttpClient(recorder)

    val set =
      LiveRunner(
          tasks =
            listOf(
              Scenario(
                id = "t-sampling",
                version = 1,
                catalogue = RecipeCatalogues.V1_ID,
                conversation = listOf(ConversationEntry("plan dinner")),
                expected = Expectation(ExpectedOutcome.completed),
              )
            ),
          model =
            ModelUnderTest(
              name = "m-1",
              adapterFactory = { attemptIndex, metadataSink ->
                OpenAiChatAdapter(
                  client,
                  config.copy(temperature = 0.0, seed = 41 + attemptIndex),
                  metadataSink,
                )
              },
            ),
          variant = Variant.ALL_TOOLS,
          repeats = 2,
          seedBase = 41,
        )
        .run()

    recorder.awaitCaptures()
    val sentSeeds =
      recorder.interactions.map {
        checkNotNull(it.request.body).jsonObject["seed"]?.jsonPrimitive?.int
      }
    assertEquals(listOf(41, 42), set.attempts.map { it.sampling.requested.seed })
    assertEquals(set.attempts.map { it.sampling.requested.seed }, sentSeeds)
    for (attempt in set.attempts) {
      assertEquals(
        mapOf(
          "temperature" to "unavailable",
          "seed" to "unavailable",
          "maxTokens" to "unavailable",
        ),
        attempt.sampling.confirmed,
        "this server echoes no sampling parameter",
      )
      assertEquals(
        "fp_test",
        attempt.responseMetadata.systemFingerprint,
        "backend identity is recorded, and is never confirmation",
      )
      assertEquals("m-1", attempt.responseMetadata.model)
    }
    client.close()
  }
}
