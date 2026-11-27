package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * `renderRequestPrompt` is the prompt a generation sends for a request, tools included: the smoke
 * mode's prompt check (M4.4 §1.10) reads it to see every description reach the model.
 */
class RenderRequestPromptTest {

  private val tools =
    listOf(
      ToolSpec(
        name = "find_things",
        version = 2,
        description = "Finds things by \"kind\".",
        inputSchema =
          Schema.Obj(
            properties =
              mapOf("kind" to Schema.Nullable(Schema.Str(), description = "The kind, or null.")),
            required = emptySet(),
          ),
      ),
      ToolSpec(
        name = "keep_thing",
        version = 1,
        description = "Keeps one thing.",
        inputSchema = Schema.Obj(mapOf("id" to Schema.Str(description = "The thing's id."))),
      ),
    )

  @Test
  fun renderRequestPromptCarriesEveryToolDescription() = runBlocking {
    val fake = FakeNative().apply { renderEchoesContents = true }
    val engine = LlamaEngine.open(fake, LlamaConfig(modelPath = "/models/pinned.gguf"), "digest")
    val request =
      ModelRequest("Be brief.", listOf(Message.User("Find a thing.")), tools, GenerationLimits())

    for (constrained in listOf(true, false)) {
      val prompt = engine.renderRequestPrompt(request, constrained)

      assertContains(prompt, "Be brief.")
      assertContains(prompt, "user: Find a thing.")
      for (tool in tools) assertContains(prompt, "\"name\":\"${tool.name}\"")
      // JSON-escaped, as the template receives it.
      assertContains(prompt, """Finds things by \"kind\".""")
      assertContains(prompt, "Keeps one thing.")
      assertContains(prompt, "The kind, or null.")
      assertContains(prompt, "The thing's id.")
      assertTrue(prompt.endsWith(engine.config.thinkingSuppressionPrefix), prompt)
    }
    // Both grammar paths send the same messages through the template.
    assertEquals(2, fake.rendered.size)
    assertEquals(fake.rendered[0], fake.rendered[1])
    engine.close()
  }
}
