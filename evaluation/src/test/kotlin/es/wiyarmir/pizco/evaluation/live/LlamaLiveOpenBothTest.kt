package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.llama.LlamaAdapter
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue

/**
 * [LlamaLive.openBoth] over the real engine: `LlamaEngine`'s constructor is internal to its module,
 * so the one engine two instances share cannot be faked from here.
 *
 * Model-gated on `PIZCO_LLAMA_MODEL`; unset, both tests are reported as skipped. `runBlocking`, not
 * `runTest`: generation is real work on `Dispatchers.IO`.
 */
class LlamaLiveOpenBothTest {

  private fun model(): Path {
    val path = System.getenv("PIZCO_LLAMA_MODEL")?.takeIf { it.isNotBlank() }
    assumeTrue(path != null, "PIZCO_LLAMA_MODEL is not set: the model-gated test is skipped")
    return Path.of(path!!)
  }

  private val request =
    ModelRequest(
      instructions = "Reply with one word.",
      messages = listOf(Message.User("ready?")),
      tools = emptyList(),
      limits = GenerationLimits(maxOutputTokens = 32),
    )

  private fun LlamaLive.adapter(path: Path): LlamaAdapter =
    modelUnderTest(path).adapterFactory(AttemptSpec("open-both", 0, 7)) {} as LlamaAdapter

  private fun mode(servingConfig: String): String =
    Json.parseToJsonElement(servingConfig).jsonObject.getValue("mode").jsonPrimitive.content

  @Test
  fun openBothYieldsOppositeModesOverOneEngine() = runBlocking {
    val path = model()
    val both = LlamaLive.openBoth(path, seedBase = 1)
    try {
      val constrained = both.getValue(LlamaMode.CONSTRAINED)
      val unconstrained = both.getValue(LlamaMode.UNCONSTRAINED)
      assertTrue(constrained.mode.constrained)
      assertFalse(unconstrained.mode.constrained)
      assertEquals(constrained.identity.sha256, unconstrained.identity.sha256)
      assertNotEquals(mode(constrained.servingConfig), mode(unconstrained.servingConfig))

      for (live in both.values) {
        val adapter = live.adapter(path)
        val events = adapter.generate(request).toList()
        assertIs<ModelEvent.Complete>(events.last(), "events: $events")
        val generation = assertNotNull(adapter.diagnostics.lastGeneration)
        assertEquals(live.mode.constrained, generation.constrained, "${live.mode}: $generation")
        println(
          "${live.mode.label}: constrained=${generation.constrained} " +
            "promptTokens=${generation.promptTokens} tokensGenerated=${generation.tokensGenerated}"
        )
      }
    } finally {
      both.getValue(LlamaMode.CONSTRAINED).close()
    }
  }

  @Test
  fun closingOneClosesTheSharedEngineOnce() = runBlocking {
    val path = model()
    val both = LlamaLive.openBoth(path, seedBase = 1)
    val constrained = both.getValue(LlamaMode.CONSTRAINED)
    val unconstrained = both.getValue(LlamaMode.UNCONSTRAINED)

    constrained.close()

    val failed =
      assertIs<ModelEvent.Failed>(unconstrained.adapter(path).generate(request).toList().last())
    assertContains(failed.failure.message, "closed", message = "the shared engine is closed")
    unconstrained.close()
    constrained.close()
    println("second and third close returned without touching the engine")
  }
}
