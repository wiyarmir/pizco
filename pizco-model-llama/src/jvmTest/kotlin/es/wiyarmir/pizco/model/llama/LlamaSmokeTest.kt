package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue

/**
 * The real engine, the pinned model, one round trip: the only test here that loads weights.
 *
 * Model-gated on `PIZCO_LLAMA_MODEL`; unset, every test is reported as skipped with the reason
 * printed. `runBlocking`, not `runTest`: generation is real work on `Dispatchers.IO` and core's own
 * wall-deadline handling must see a real clock.
 */
class LlamaSmokeTest {

  private val add =
    ToolSpec(
      name = "add",
      version = 1,
      description = "Add two whole numbers and return the sum.",
      inputSchema =
        Schema.Obj(
          properties = mapOf("a" to Schema.Int(), "b" to Schema.Int()),
          required = setOf("a", "b"),
        ),
    )

  @Test
  fun aConstrainedRoundTripCallsTheToolWithTheArgumentsTheUserGave() = withEngine { engine ->
    val request =
      ModelRequest(
        instructions = "You are a calculator. Use the add tool for any sum.",
        messages = listOf(Message.User("What is 2 plus 3?")),
        tools = listOf(add),
        limits = GenerationLimits(maxOutputTokens = 128),
      )

    val events = engine.adapter(constrained = true).generate(request).toList()

    val complete = assertIs<ModelEvent.Complete>(events.last(), "events: $events")
    assertEquals(FinishReason.TOOL_CALLS, complete.response.finishReason)
    val action = complete.response.actions.single()
    assertEquals("add", action.toolName)
    assertEquals(2, action.arguments.getValue("a").jsonPrimitive.int)
    assertEquals(3, action.arguments.getValue("b").jsonPrimitive.int)
  }

  @Test
  fun cancellingMidDecodeStopsTheNativeLoopAndReleasesTheSlot() = withEngine { engine ->
    val adapter = engine.adapter(constrained = true)
    val request =
      ModelRequest(
        instructions = "You are a storyteller.",
        messages = listOf(Message.User("Tell me a long story about a lighthouse.")),
        tools = emptyList(),
        limits = GenerationLimits(maxOutputTokens = 512),
      )

    val firstDelta = CompletableDeferred<String>()
    val collecting =
      CoroutineScope(Dispatchers.Default).launch {
        adapter.generate(request).collect { event ->
          if (event is ModelEvent.TextDelta) firstDelta.complete(event.text)
        }
      }
    assertTrue(firstDelta.await().isNotEmpty(), "the engine streamed nothing to cancel")
    collecting.cancel()
    collecting.join()

    val cancelled = assertNotNull(adapter.diagnostics.lastGeneration, "no generation was recorded")
    assertTrue(cancelled.cancelled, "the cancelled generation recorded itself as cancelled")

    // The slot is free: a second generation is admitted rather than refused as llama_busy.
    val events =
      adapter
        .generate(
          ModelRequest(
            instructions = "Answer in one word.",
            messages = listOf(Message.User("Say hello.")),
            tools = emptyList(),
            limits = GenerationLimits(maxOutputTokens = 64),
          )
        )
        .toList()
    assertIs<ModelEvent.Complete>(events.last(), "events: $events")

    // What the device subset's cancellation contract reads as "the engine answered again" (R-216):
    // a further generation the engine counted, which decoded tokens and was not cancelled. The
    // device harness graded this on the *run* completing instead, and so recorded a working engine
    // as unusable; this is the same claim, at the layer that can actually make it.
    assertEquals(2, adapter.diagnostics.generations().size, "the engine ran a second generation")
    val second = assertNotNull(adapter.diagnostics.lastGeneration)
    assertFalse(second.cancelled, "the generation after a cancelled one is not itself cancelled")
    assertTrue(second.tokensGenerated > 0, "the generation after a cancelled one decoded tokens")
  }

  @Test
  fun closingReleasesWhatTheGenerationHeld() = runBlocking {
    val path = model() ?: return@runBlocking
    val engine = LlamaEngine.load(LlamaConfig(modelPath = path))
    engine
      .adapter(constrained = true)
      .generate(
        ModelRequest(
          instructions = "Answer in one word.",
          messages = listOf(Message.User("Say hello.")),
          tools = emptyList(),
          limits = GenerationLimits(maxOutputTokens = 32),
        )
      )
      .toList()

    val peak = engine.footprint().rssHighWaterBytes
    engine.close()
    val afterClose = engine.footprint().rssCurrentBytes
    println(
      "footprint: peak=${peak / 1_048_576} MiB, after close=${afterClose / 1_048_576} MiB " +
        "(whole process; on Apple hosts phys_footprint excludes the mmapped weights)"
    )
    assertTrue(peak > 0, "the shim reported no high-water mark")
    assertTrue(afterClose < peak, "the process held its peak after close: $afterClose >= $peak")
  }

  @Test
  fun theIdentityNamesTheModelFileThatAnswered() = withEngine { engine ->
    val identity = engine.adapter(constrained = true).identity.id
    assertTrue(identity.startsWith("llama:"), identity)
    assertTrue(identity.endsWith(":constrained"), identity)
    assertEquals(12, identity.removePrefix("llama:").substringBefore(':').length, identity)
  }

  private fun model(): String? {
    val path = System.getenv(NativeGrammarTest.MODEL_ENVIRONMENT_VARIABLE)
    if (path == null) {
      println(NativeGrammarTest.SKIP_REASON)
      assumeTrue(NativeGrammarTest.SKIP_REASON, false)
    }
    return path
  }

  private fun withEngine(body: suspend (LlamaEngine) -> Unit) = runBlocking {
    val path = model() ?: return@runBlocking
    val engine = LlamaEngine.load(LlamaConfig(modelPath = path))
    try {
      body(engine)
    } finally {
      engine.close()
    }
  }
}
