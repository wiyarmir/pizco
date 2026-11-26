package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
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
    assertEquals(
      LlamaDiagnostics.StopCause.CANCELLED_BY_HOST,
      cancelled.stop,
      "a cancellation asked for while the generation still had budget is the host's (R-225)",
    )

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

  /**
   * The engine-layer regression for R-225: a generation cut off by the run's **own wall deadline**
   * does not make the engine look cancelled, and the engine answers the next one.
   *
   * It reproduces core's exact shape — `TurnEngine` passes the same remaining wall time as the
   * generation's deadline (`TurnEngine.kt:786`) and as its own `withTimeoutOrNull`
   * (`TurnEngine.kt:821`), and leaves `maxOutputTokens` null wherever the budgets do — so the
   * generation is stopped by its deadline while the collector is cancelled around it. The device
   * suite's reuse probe read the cancelled flag of exactly this generation and graded a healthy
   * engine unusable in four of the six run3 cancellation attempts.
   */
  @Test
  fun aGenerationStoppedByTheRunsWallDeadlineLeavesTheEngineReusable() = withEngine { engine ->
    val adapter = engine.adapter(constrained = true)
    val deadline = 3.seconds

    val completedInTime =
      withTimeoutOrNull(deadline) {
        adapter
          .generate(
            ModelRequest(
              instructions = "You are a storyteller.",
              messages = listOf(Message.User("Tell me a very long story about a lighthouse.")),
              tools = emptyList(),
              limits = GenerationLimits(maxOutputTokens = null, deadline = deadline),
            )
          )
          .collect {}
      }
    assertNull(completedInTime, "the generation was meant to outlive its deadline")

    val exhausted = assertNotNull(adapter.diagnostics.lastGeneration, "no generation was recorded")
    assertTrue(exhausted.tokensGenerated > 0, "the engine decoded nothing, so this proves nothing")
    assertEquals(
      LlamaDiagnostics.StopCause.DEADLINE,
      exhausted.stop,
      "a generation stopped by its own deadline is a budget, not somebody's cancellation",
    )
    assertFalse(exhausted.cancelled, "the device reuse probe reads exactly this flag")

    // And the engine answers again, which is all the cancellation contract's reuse element asks.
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

    assertEquals(2, adapter.diagnostics.generations().size, "the engine ran a second generation")
    val second = assertNotNull(adapter.diagnostics.lastGeneration)
    assertTrue(second.tokensGenerated > 0, "the generation after a deadline-cut one decoded tokens")
    assertFalse(
      second.cancelled,
      "the generation after a deadline-exhausted one is not itself cancelled",
    )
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

  @Test
  fun anUnconstrainedRoundTripCallsTheToolAndThenAnswersWithoutThinkingContent() =
    withEngine { engine ->
      val answer = roundTrip(engine.adapter(constrained = false))

      assertTrue(answer.text.isNotEmpty(), "the answer after the tool result is empty: $answer")
      assertContains(answer.text, "5", message = "the answer does not state the sum")
      assertNoThinkTags(answer.text)
    }

  @Test
  fun aConstrainedRoundTripAnswersAfterTheToolResult() = withEngine { engine ->
    val answer = roundTrip(engine.adapter(constrained = true))

    assertTrue(answer.text.isNotEmpty(), "the answer after the tool result is empty: $answer")
  }

  /**
   * Design §6.3's cancellation contract, in each grammar mode: cancelled after its first streamed
   * delta, the generation's loop has left within [CANCEL_BOUND_MILLIS], the stop is the host's, and
   * the engine answers a further generation **in the same mode**.
   */
  @Test
  fun cancellingMidDecodeStopsWithinTheBoundAndTheEngineAnswersAgain() = withEngine { engine ->
    for (constrained in listOf(true, false)) {
      val mode = if (constrained) "constrained" else "unconstrained"
      val adapter = engine.adapter(constrained)
      val firstDelta = CompletableDeferred<String>()
      val collecting =
        CoroutineScope(Dispatchers.Default).launch {
          adapter
            .generate(
              ModelRequest(
                instructions = "You are a storyteller.",
                messages = listOf(Message.User("Tell me a long story about a lighthouse.")),
                tools = emptyList(),
                limits = GenerationLimits(maxOutputTokens = 512),
              )
            )
            .collect { event -> if (event is ModelEvent.TextDelta) firstDelta.complete(event.text) }
          firstDelta.completeExceptionally(
            AssertionError("$mode: the generation finished without streaming a delta")
          )
        }
      assertTrue(firstDelta.await().isNotEmpty(), "$mode: the engine streamed nothing to cancel")

      val cancelledAt = TimeSource.Monotonic.markNow()
      collecting.cancel()
      withTimeout(CANCEL_BOUND_MILLIS) { collecting.join() }
      val elapsed = cancelledAt.elapsedNow()
      println("$mode: cancel to join() in $elapsed (bound ${CANCEL_BOUND_MILLIS} ms)")

      val cancelled = assertNotNull(adapter.diagnostics.lastGeneration, "$mode: none recorded")
      assertEquals(LlamaDiagnostics.StopCause.CANCELLED_BY_HOST, cancelled.stop, mode)
      assertEquals(constrained, cancelled.constrained, mode)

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
      val complete = assertIs<ModelEvent.Complete>(events.last(), "$mode: events: $events")
      assertTrue(complete.response.text.isNotEmpty(), "$mode: no answer after the cancel: $events")
      assertEquals(2, adapter.diagnostics.generations().size, "$mode: a second generation ran")
      val second = assertNotNull(adapter.diagnostics.lastGeneration)
      assertEquals(constrained, second.constrained, "$mode: the answer ran in the same mode")
      assertFalse(second.cancelled, "$mode: the generation after a cancelled one is not cancelled")
    }
  }

  @Test
  fun theRenderedPromptEndsWithTheAssistantOpenerAndTheSuppressionPrefix() = withEngine { engine ->
    val prompt =
      engine.renderPrompt(listOf(Message.User("Say hello.")), instructions = "Answer in one word.")

    assertContains(prompt, "Say hello.")
    assertContains(prompt, "Answer in one word.")
    assertTrue(
      prompt.endsWith("<|im_start|>assistant\n" + engine.config.thinkingSuppressionPrefix),
      "the prompt does not end with the assistant opener and the suppression prefix: $prompt",
    )
  }

  @Test
  fun theOutputOfAnUnconstrainedPlainAnswerContainsNoThinkTags() = withEngine { engine ->
    val adapter = engine.adapter(constrained = false)
    val events =
      adapter
        .generate(
          ModelRequest(
            instructions = "Answer in one short sentence.",
            messages = listOf(Message.User("What colour is the sky on a clear day?")),
            tools = emptyList(),
            limits = GenerationLimits(maxOutputTokens = 128),
          )
        )
        .toList()

    val complete = assertIs<ModelEvent.Complete>(events.last(), "events: $events")
    assertEquals(
      FinishReason.STOP,
      complete.response.finishReason,
      "rejections: ${adapter.diagnostics.rejections()}",
    )
    assertTrue(complete.response.text.isNotEmpty(), "events: $events")
    assertNoThinkTags(complete.response.text)
    events.filterIsInstance<ModelEvent.TextDelta>().forEach { assertNoThinkTags(it.text) }
  }

  /**
   * One tool round trip on [adapter]: the user asks for a sum, the first completion must call
   * `add`, the tool result is appended as core appends it, and the answer to that is returned.
   */
  private suspend fun roundTrip(adapter: LlamaAdapter): ModelResponse {
    val asked = listOf<Message>(Message.User("What is 2 plus 3?"))
    fun request(messages: List<Message>) =
      ModelRequest(
        instructions = "You are a calculator. Use the add tool for any sum.",
        messages = messages,
        tools = listOf(add),
        limits = GenerationLimits(maxOutputTokens = 128),
      )

    val first = adapter.generate(request(asked)).toList()
    val call = assertIs<ModelEvent.Complete>(first.last(), "events: $first").response
    assertEquals(
      FinishReason.TOOL_CALLS,
      call.finishReason,
      "rejections: ${adapter.diagnostics.rejections()}",
    )
    val action = call.actions.single()
    assertEquals("add", action.toolName)

    val answered =
      asked +
        Message.Assistant(call.text, call.actions) +
        Message.ToolResult(
          action.id,
          action.toolName,
          ToolOutcome.Success(buildJsonObject { put("sum", JsonPrimitive(5)) }),
        )
    val second = adapter.generate(request(answered)).toList()
    val answer = assertIs<ModelEvent.Complete>(second.last(), "events: $second").response
    assertEquals(
      FinishReason.STOP,
      answer.finishReason,
      "rejections: ${adapter.diagnostics.rejections()}",
    )
    assertEquals(2, adapter.diagnostics.generations().size, "both generations ran")
    return answer
  }

  private fun assertNoThinkTags(text: String) {
    assertFalse(text.contains("<think>"), "thinking content leaked: $text")
    assertFalse(text.contains("</think>"), "thinking content leaked: $text")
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

  private companion object {
    /** How long a cancelled generation may take to leave its native loop. */
    const val CANCEL_BOUND_MILLIS = 5_000L
  }
}
