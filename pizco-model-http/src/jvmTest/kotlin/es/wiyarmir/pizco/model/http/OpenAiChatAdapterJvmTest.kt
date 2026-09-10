package es.wiyarmir.pizco.model.http

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest

/**
 * JVM-only boundary rows: `InterruptedException` exists on this target alone, and it is the case
 * Arrow's non-fatal filter catches that a hand-written `catch (e: CancellationException)` guard
 * does not.
 */
class OpenAiChatAdapterJvmTest {

  @Test
  fun injectedEngineThrowingInterruptedExceptionPropagates() = runTest {
    val events = mutableListOf<ModelEvent>()
    assertFailsWith<InterruptedException> {
      OpenAiChatAdapter(
          HttpClient(MockEngine { throw InterruptedException() }),
          OpenAiChatConfig(baseUrl = "https://api.test/v1/", model = "m-1"),
        )
        .generate(
          ModelRequest(
            instructions = "be brief",
            messages = listOf(Message.User("hi")),
            tools = emptyList(),
            limits = GenerationLimits(),
          )
        )
        .toList(events)
    }
    assertTrue(events.isEmpty(), "a fatal throwable is never reported as a Failed: $events")
  }
}
