package es.wiyarmir.pizco.example.browser.config

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.RetryHint
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

class AdaptersTest {
  private fun saved(id: String) =
    Message.ToolResult(ActionId(id), "save_plan", ToolOutcome.Success(JsonNull))

  private fun failed(id: String) =
    Message.ToolResult(
      ActionId(id),
      "save_plan",
      ToolOutcome.Failure("revision_conflict", "stale", RetryHint.ADJUST_ARGUMENTS),
    )

  private suspend fun respond(vararg messages: Message): ModelResponse =
    scriptedAdapter("save")
      .generate(ModelRequest("", messages.toList(), emptyList(), GenerationLimits()))
      .filterIsInstance<ModelEvent.Complete>()
      .single()
      .response

  @Test
  fun aSuccessfulSaveResultIsAnsweredWithSaved() = runTest {
    assertEquals("Saved.", respond(Message.User("save"), saved("call-1")).text)
  }

  @Test
  fun aFailedSaveResultIsAnsweredWithSaveFailed() = runTest {
    val response = respond(Message.User("save"), failed("call-1"))
    assertEquals("Save failed.", response.text)
    assertEquals(emptyList(), response.actions)
  }

  @Test
  fun theNextSaveCountsOnlySuccessfulResults() = runTest {
    val response =
      respond(
        Message.User("save"),
        saved("call-1"),
        Message.User("again"),
        failed("call-2"),
        Message.User("once more"),
      )
    val call = response.actions.single()
    assertEquals(1, call.arguments.getValue("baseRevision").jsonPrimitive.int)
  }

  @Test
  fun lazyHttpIdentityIsTheHttpAdaptersOwn() {
    val config = Config("http", null, "http://127.0.0.1:9/v1", "m", "s", null, "db")
    val real = OpenAiChatAdapter(HttpClient(Js), OpenAiChatConfig("http://127.0.0.1:9/v1", "m"))
    assertEquals(real.identity, LazyHttpAdapter(config) { null }.identity)
  }

  @Test
  fun lazyHttpWithoutBaseUrlOrModelFailsAtConstruction() {
    assertFailsWith<IllegalArgumentException> {
      LazyHttpAdapter(Config("http", null, null, "m", "s", null, "db")) { null }
    }
    assertFailsWith<IllegalArgumentException> {
      LazyHttpAdapter(Config("http", null, "http://x/v1", null, "s", null, "db")) { null }
    }
  }

  @Test
  fun aChangedKeyRebuildsTheDelegateAndAnUnchangedKeyDoesNot() {
    var key: String? = null
    val adapter =
      LazyHttpAdapter(Config("http", null, "http://127.0.0.1:9/v1", "m", "s", null, "db")) { key }
    val identity = adapter.identity
    val request = ModelRequest("", emptyList(), emptyList(), GenerationLimits())
    // generate() builds the flow only; nothing is sent until it is collected.
    adapter.generate(request)
    assertEquals(1, adapter.builds)
    key = " "
    adapter.generate(request)
    assertEquals(1, adapter.builds, "a blank key is the same as no key")
    key = "k1"
    adapter.generate(request)
    assertEquals(2, adapter.builds)
    adapter.generate(request)
    assertEquals(2, adapter.builds, "an unchanged key reuses the delegate")
    key = "k2"
    adapter.generate(request)
    assertEquals(3, adapter.builds)
    assertEquals(identity, adapter.identity)
  }
}
