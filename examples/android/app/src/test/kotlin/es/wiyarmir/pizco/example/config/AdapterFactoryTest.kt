package es.wiyarmir.pizco.example.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlinx.coroutines.test.runTest

/**
 * The factory's contract stated as the one thing the app can observe without a model file: which
 * adapter a configuration produces, named by its identity. `AdapterConfig.Llama` is not exercised
 * here — loading it needs the pinned GGUF, which lives on a device (design §4.2) — so this asserts
 * only that it is attempted, and fails, rather than silently falling back to no model.
 */
class AdapterFactoryTest {

  @Test
  fun noConfigurationIsTheNoModelAdapter() = runTest {
    val handle = DefaultAdapterFactory.create(AdapterConfig.None)

    assertSame(NoModelAdapter, handle.adapter)
    // Nothing was opened, so closing is a no-op — and it stays a no-op when repeated.
    handle.close()
    handle.close()
  }

  @Test
  fun anIncompleteHttpConfigurationIsAlsoTheNoModelAdapter() = runTest {
    val handle =
      DefaultAdapterFactory.create(AdapterConfig.Http(HttpConfig("http://host/v1", null, null)))

    assertEquals("no-model", handle.adapter.identity.id)
  }

  @Test
  fun aConfiguredHttpEndpointIsTheOpenAiChatAdapterNamedByModelAndBaseUrl() = runTest {
    val handle =
      DefaultAdapterFactory.create(
        AdapterConfig.Http(HttpConfig("http://10.0.2.2:11434/v1", "qwen3", "secret"))
      )

    assertEquals("openai-chat:qwen3@http://10.0.2.2:11434/v1", handle.adapter.identity.id)
    // No request is ever sent here. Closing the handle closes the client the factory created, and
    // HttpClient.close() is idempotent, so a second close is harmless.
    handle.close()
    handle.close()
  }

  /**
   * A missing model file is a failure, never a fallback: an app that quietly answered with
   * [NoModelAdapter] would produce device evidence about nothing at all.
   */
  @Test
  fun anAbsentGgufFailsRatherThanFallingBack() = runTest {
    assertFailsWith<Throwable> {
      DefaultAdapterFactory.create(AdapterConfig.Llama("/does/not/exist.gguf", constrained = true))
    }
  }
}
