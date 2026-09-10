package es.wiyarmir.pizco.model.http

import arrow.core.getOrElse
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.tool.ToolRegistry
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/**
 * Compiles and runs the "Remote model adapter" snippet in the README. The only difference from the
 * published snippet is the engine: the README uses `CIO`, which is a JVM engine, while this test
 * runs on every target and therefore serves one canned SSE reply through `MockEngine`. Keep the two
 * in sync when either changes.
 */
class ReadmeHttpExampleTest {

  // Real dispatcher, real clock: the session enforces its wall deadline with `withTimeoutOrNull`,
  // and on virtual time the scheduler jumps straight to that deadline while the Ktor engine is
  // answering on its own dispatcher.
  @Test
  fun readmeHttpExampleCompletes() = runTest {
    withContext(Dispatchers.Default) { readmeExample() }
  }

  private suspend fun readmeExample() {
    val client = HttpClient(engine)

    val adapter =
      OpenAiChatAdapter(
        client,
        OpenAiChatConfig(
          baseUrl = "https://api.openai.com/v1",
          model = "gpt-4o-mini",
          apiKey = "sk-test",
        ),
      )

    val session =
      Session(
        SessionId("dinner"),
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build {},
          instructions = "You help plan dinners.",
        ),
      )
    session.open().getOrElse { failure -> error("could not open session: $failure") }

    val result = session.send("What should I cook tonight?")

    assertEquals("Pasta.", (result as RunResult.Completed).text)
    client.close()
  }

  private val engine = MockEngine { _ ->
    respond(
      ByteReadChannel(
        """
        data: {"choices":[{"index":0,"delta":{"content":"Pasta."}}]}

        data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

        data: [DONE]

        """
          .trimIndent()
      ),
      HttpStatusCode.OK,
      headersOf(HttpHeaders.ContentType, "text/event-stream"),
    )
  }
}
