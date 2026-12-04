package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.ImageReader
import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.ImageSource
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ImageInput
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.Usage
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.tool.ToolRegistry
import es.wiyarmir.pizco.tool.ToolSpec
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/**
 * The whole `LlamaAdapter` contract over a fake native layer: admission, the §2.1 output mapping,
 * engine failures, cancellation in each of its three windows, and the UTF-8 reassembly of R-157.
 *
 * Nothing here waits on time. A test that needs the fake to be inside a native call waits on the
 * latch the fake counts down when it enters it.
 */
class LlamaAdapterContractTest {

  private val addItem =
    ToolSpec(
      name = "add_item",
      version = 1,
      description = "add an item",
      inputSchema =
        Schema.Obj(properties = mapOf("name" to Schema.Str()), required = setOf("name")),
    )

  private fun request(text: String = "hi", limits: GenerationLimits = GenerationLimits()) =
    ModelRequest(
      instructions = "be nice",
      messages = listOf(Message.User(text)),
      tools = listOf(addItem),
      limits = limits,
    )

  private suspend fun engine(fake: FakeNative) =
    LlamaEngine.open(fake, LlamaConfig(modelPath = "/models/pinned.gguf"), DIGEST)

  // ---- the output mapping (spec §2.1) ------------------------------------------------------

  @Test
  fun validRespondEnvelopeCompletesWithTheDecodedResponseAndStreamsItsText() = runTest {
    val fake =
      FakeNative(listOf(scriptOf("""{"action":"respond","text":"hello there"}""", chunkBytes = 5)))
    val adapter = engine(fake).adapter(constrained = true)

    val events = adapter.generate(request()).toList()

    val complete = assertIs<ModelEvent.Complete>(events.last())
    assertEquals("hello there", complete.response.text)
    assertEquals(FinishReason.STOP, complete.response.finishReason)
    val streamed = events.filterIsInstance<ModelEvent.TextDelta>().joinToString("") { it.text }
    assertEquals("hello there", streamed)
    assertTrue(adapter.diagnostics.rejections().isEmpty())
  }

  @Test
  fun callEnvelopeCompletesWithOneActionAndStreamsNothing() = runTest {
    val fake =
      FakeNative(
        listOf(scriptOf("""{"action":"call","tool":"add_item","arguments":{"name":"milk"}}"""))
      )
    val adapter = engine(fake).adapter(constrained = true)

    val events = adapter.generate(request()).toList()

    val complete = assertIs<ModelEvent.Complete>(events.single())
    assertEquals(FinishReason.TOOL_CALLS, complete.response.finishReason)
    assertEquals("add_item", complete.response.actions.single().toolName)
  }

  @Test
  fun stoppingOnTheOutputTokenLimitCompletesWithLength() = runTest {
    val fake =
      FakeNative(listOf(scriptOf("""{"action":"respond","text":"half""", PlCodes.STOP_LENGTH)))
    val adapter = engine(fake).adapter(constrained = true)

    val complete = assertIs<ModelEvent.Complete>(adapter.generate(request()).toList().last())
    assertEquals(FinishReason.LENGTH, complete.response.finishReason)
    assertEquals("", complete.response.text)
    assertEquals(LlamaCodes.INCOMPLETE_ENVELOPE, adapter.diagnostics.rejections().single().reason)
  }

  @Test
  fun outputThatIsNotOneEnvelopeCompletesWithErrorAndRecordsTheDecodeReason() = runTest {
    val fake = FakeNative(listOf(scriptOf("""Sure! {"action":"respond","text":"hi"}""")))
    val adapter = engine(fake).adapter(constrained = false)

    val complete = assertIs<ModelEvent.Complete>(adapter.generate(request()).toList().last())
    assertEquals(FinishReason.ERROR, complete.response.finishReason)
    assertEquals("", complete.response.text)
    val rejection = adapter.diagnostics.rejections().single()
    assertEquals(LlamaCodes.NO_LEADING_OBJECT, rejection.reason)
    assertContains(rejection.output, "Sure!")
  }

  @Test
  fun aTokenWhosePieceIsEmptyDoesNotEndTheGeneration() = runTest {
    // llama_token_to_piece renders a sampled non-EOG special token as zero bytes. That is a
    // produced token, not the end of the stream: a loop that stopped here would cut the envelope
    // short and report the stop as a clean end of turn.
    val envelope = """{"action":"respond","text":"hello there"}"""
    val half = envelope.length / 2
    val fake =
      FakeNative(
        listOf(
          FakeNative.Script(
            pieces =
              listOf(
                envelope.substring(0, half).encodeToByteArray(),
                ByteArray(0),
                envelope.substring(half).encodeToByteArray(),
              )
          )
        )
      )
    val adapter = engine(fake).adapter(constrained = false)

    val events = adapter.generate(request()).toList()

    val complete = assertIs<ModelEvent.Complete>(events.last(), "events: $events")
    assertEquals("hello there", complete.response.text)
    assertEquals(FinishReason.STOP, complete.response.finishReason)
    assertEquals(
      "hello there",
      events.filterIsInstance<ModelEvent.TextDelta>().joinToString("") { it.text },
    )
    assertTrue(adapter.diagnostics.rejections().isEmpty())
  }

  // ---- generation statistics (design §6.4) ----------------------------------------------------

  /**
   * The three device measurements §6.4 requires are knowable only inside the decode loop: one
   * `pl_gen_step` is one sampled token, the first of them also processes the prompt, and
   * `pl_gen_prompt_tokens` states what the rendered prompt tokenised to.
   */
  @Test
  fun aFinishedGenerationRecordsItsPromptTokensItsTokenCountAndItsTimings() = runTest {
    val envelope = """{"action":"respond","text":"hi"}"""
    val fake =
      FakeNative(
        listOf(
          FakeNative.Script(
            pieces = envelope.encodeToByteArray().map { byteArrayOf(it) },
            promptTokens = 37,
          )
        )
      )
    val adapter = engine(fake).adapter(constrained = false)

    adapter.generate(request()).toList()

    val stats = assertNotNull(adapter.diagnostics.lastGeneration)
    assertEquals(37, stats.promptTokens)
    assertEquals(envelope.length, stats.tokensGenerated, "one step is one token")
    assertFalse(stats.cancelled)
    assertTrue(assertNotNull(stats.firstTokenNanos) > 0, "first token is after generate start")
    assertTrue(assertNotNull(stats.decodeNanos) >= 0, "decode wall time excludes the prompt")
    assertEquals(listOf(stats), adapter.diagnostics.generations())
  }

  @Test
  fun aCompletedGenerationReportsPromptAndGeneratedTokensAsUsage() = runTest {
    val pieces =
      listOf("""{"action":"respond",""", """"text":"hi"""", "}").map { it.encodeToByteArray() }
    val fake = FakeNative(listOf(FakeNative.Script(pieces = pieces, promptTokens = 17)))
    val adapter = engine(fake).adapter(constrained = true)

    val events = adapter.generate(request()).toList()

    val complete = assertIs<ModelEvent.Complete>(events.last())
    assertEquals("hi", complete.response.text)
    assertEquals(Usage(inputTokens = 17, outputTokens = 3), complete.response.usage)
  }

  @Test
  fun aGenerationRecordsWhetherItWasConstrained() = runTest {
    val envelope = """{"action":"respond","text":"hi"}""".encodeToByteArray()
    for (constrained in listOf(true, false)) {
      val fake = FakeNative(listOf(FakeNative.Script(pieces = listOf(envelope))))
      val adapter = engine(fake).adapter(constrained = constrained)

      adapter.generate(request()).toList()

      assertEquals(constrained, assertNotNull(adapter.diagnostics.lastGeneration).constrained)
    }
  }

  @Test
  fun aGenerationThatProducedNoTokenRecordsNoTimings() = runTest {
    val fake = FakeNative(listOf(FakeNative.Script(pieces = emptyList(), promptTokens = 5)))
    val adapter = engine(fake).adapter(constrained = false)

    adapter.generate(request()).toList()

    val stats = assertNotNull(adapter.diagnostics.lastGeneration)
    assertEquals(5, stats.promptTokens)
    assertEquals(0, stats.tokensGenerated)
    assertNull(stats.firstTokenNanos)
    assertNull(stats.decodeNanos)
  }

  /** A cancelled loop still describes what it did, and says that is what it was. */
  @Test
  fun aCancelledGenerationRecordsThePartialCountAndMarksItselfCancelled() = runTest {
    val blocked =
      FakeNative.Script(
        pieces = listOf("""{"action":"respond","text":"str""".encodeToByteArray()),
        blockAtStep = 1,
        promptTokens = 21,
      )
    val fake = FakeNative(listOf(blocked))
    val engine = engine(fake)
    val adapter = engine.adapter(constrained = true)

    val deltas = Channel<String>(Channel.UNLIMITED)
    val collecting = launch {
      adapter.generate(request()).collect { if (it is ModelEvent.TextDelta) deltas.send(it.text) }
    }
    assertEquals("str", deltas.receive())
    withContext(Dispatchers.IO) { blocked.stepEntered.await() }
    collecting.cancel()
    collecting.join()

    val stats = assertNotNull(adapter.diagnostics.lastGeneration)
    assertEquals(21, stats.promptTokens)
    assertEquals(1, stats.tokensGenerated, "the one step that returned a piece")
    assertEquals(LlamaDiagnostics.StopCause.CANCELLED_BY_HOST, stats.stop)
    assertTrue(stats.cancelled)
    engine.close()
  }

  /**
   * The other half of R-225's distinction: the **same** coroutine cancellation, over a generation
   * whose own wall deadline had already passed when the shim next polled, is a budget and not a
   * cancellation anybody asked for.
   *
   * This is the shape core produces on every wall-deadline exhaustion — `withTimeoutOrNull` cancels
   * the collector, the adapter's `finally` raises the shim's cancel flag — and the flag alone
   * cannot tell it from a host's `cancel()`. The shim's deadline-first test can, and the statistics
   * carry its verdict rather than the flag's.
   */
  @Test
  fun aGenerationStoppedByItsOwnDeadlineIsNotRecordedAsCancelled() = runTest {
    val blocked =
      FakeNative.Script(
        pieces = listOf("""{"action":"respond","text":"str""".encodeToByteArray()),
        blockAtStep = 1,
        // The cancel arrives *after* the deadline passed, so the shim stops on the deadline.
        stopReasonWhenCancelled = PlCodes.STOP_DEADLINE,
        promptTokens = 21,
      )
    val fake = FakeNative(listOf(blocked))
    val engine = engine(fake)
    val adapter = engine.adapter(constrained = true)

    val deltas = Channel<String>(Channel.UNLIMITED)
    val collecting = launch {
      adapter.generate(request()).collect { if (it is ModelEvent.TextDelta) deltas.send(it.text) }
    }
    assertEquals("str", deltas.receive())
    withContext(Dispatchers.IO) { blocked.stepEntered.await() }
    collecting.cancel()
    collecting.join()

    val stats = assertNotNull(adapter.diagnostics.lastGeneration)
    assertEquals(1, stats.tokensGenerated, "the generation decoded before its budget ran out")
    assertEquals(LlamaDiagnostics.StopCause.DEADLINE, stats.stop)
    assertFalse(
      stats.cancelled,
      "a generation stopped by its own deadline must not be recorded as cancelled",
    )
    engine.close()
  }

  /**
   * Design §6.3's cancellation trigger is `after_first_native_token`, and this is the notification
   * that makes it observable.
   *
   * A `call` envelope streams **no** text at all — the extractor only emits `respond.text` — so a
   * host that waited for a `TextDelta` would wait for the whole generation and cancel nothing. The
   * loop announces the first sampled token itself, at the return of the first `pl_gen_step`, before
   * any envelope has been parsed.
   */
  @Test
  fun theFirstNativeTokenIsAnnouncedEvenForAnEnvelopeThatStreamsNoText() = runTest {
    val blocked =
      FakeNative.Script(
        pieces =
          listOf(
            """{"action":"call","tool":"add_item","arguments":{"name":"milk"}}"""
              .encodeToByteArray()
          ),
        blockAtStep = 1,
      )
    val fake = FakeNative(listOf(blocked))
    val engine = engine(fake)
    val adapter = engine.adapter(constrained = true)

    val streamed = AtomicInteger()
    val collecting = launch {
      adapter.generate(request()).collect {
        if (it is ModelEvent.TextDelta) streamed.incrementAndGet()
      }
    }

    // Never returns unless the loop raised it: no sleep, no polling, no timeout of its own.
    adapter.diagnostics.awaitFirstToken()
    assertEquals(1, adapter.diagnostics.firstTokens.value)
    assertEquals(0, streamed.get(), "a call envelope streams nothing, and the signal fired anyway")

    withContext(Dispatchers.IO) { blocked.stepEntered.await() }
    collecting.cancel()
    collecting.join()

    assertTrue(
      assertNotNull(adapter.diagnostics.lastGeneration).cancelled,
      "the native stop reason is what proves the cancel reached the decode loop",
    )
    engine.close()
  }

  /** The signal is generation-scoped: the second generation raises it a second time. */
  @Test
  fun eachGenerationAnnouncesItsOwnFirstNativeToken() = runTest {
    val fake =
      FakeNative(
        listOf(
          FakeNative.Script(
            pieces = listOf("""{"action":"respond","text":"a"}""".encodeToByteArray())
          ),
          FakeNative.Script(
            pieces = listOf("""{"action":"respond","text":"b"}""".encodeToByteArray())
          ),
        )
      )
    val engine = engine(fake)
    val adapter = engine.adapter(constrained = true)

    adapter.generate(request()).toList()
    adapter.diagnostics.awaitFirstToken(ordinal = 1)
    adapter.generate(request()).toList()
    adapter.diagnostics.awaitFirstToken(ordinal = 2)

    assertEquals(2, adapter.diagnostics.firstTokens.value)
    engine.close()
  }

  /** Each generation is recorded, so a record built after a later one cannot report its numbers. */
  @Test
  fun everyGenerationIsRecordedInOrder() = runTest {
    val fake =
      FakeNative(
        listOf(
          FakeNative.Script(
            pieces = listOf("""{"action":"respond","text":"a"}""".encodeToByteArray()),
            promptTokens = 3,
          ),
          FakeNative.Script(
            pieces = listOf("""{"action":"respond","text":"b"}""".encodeToByteArray()),
            promptTokens = 4,
          ),
        )
      )
    val adapter = engine(fake).adapter(constrained = false)

    adapter.generate(request()).toList()
    adapter.generate(request()).toList()

    assertEquals(listOf(3, 4), adapter.diagnostics.generations().map { it.promptTokens })
    assertEquals(4, adapter.diagnostics.lastGeneration?.promptTokens)
  }

  // ---- engine failures ----------------------------------------------------------------------

  @Test
  fun aSecondConcurrentGenerationFailsBusy() = runTest {
    val blocked = FakeNative.Script(blockAtStep = 0)
    val fake = FakeNative(listOf(blocked, scriptOf("""{"action":"respond","text":"x"}""")))
    val adapter = engine(fake).adapter(constrained = true)

    val first = async { adapter.generate(request()).toList() }
    withContext(Dispatchers.IO) { blocked.stepEntered.await() }

    val second = adapter.generate(request()).toList()
    val failed = assertIs<ModelEvent.Failed>(second.single())
    assertEquals(LlamaCodes.BUSY, failed.failure.code)
    assertTrue(failed.failure.retryable)

    blocked.cancelGate.countDown()
    first.await()
  }

  @Test
  fun contextOverflowFromTheShimIsATerminalFailure() = runTest {
    val fake = FakeNative(listOf(FakeNative.Script(startCode = PlCodes.E_CONTEXT_OVERFLOW)))
    val adapter = engine(fake).adapter(constrained = true)

    val failed = assertIs<ModelEvent.Failed>(adapter.generate(request()).toList().single())
    assertEquals(LlamaCodes.CONTEXT_OVERFLOW, failed.failure.code)
    assertFalse(failed.failure.retryable)
  }

  @Test
  fun anElapsedDeadlineIsATerminalFailure() = runTest {
    val fake = FakeNative(listOf(scriptOf("""{"action":"respond",""", PlCodes.STOP_DEADLINE)))
    val adapter = engine(fake).adapter(constrained = true)

    val events = adapter.generate(request(limits = GenerationLimits(deadline = 5.seconds))).toList()
    val failed = assertIs<ModelEvent.Failed>(events.last())
    assertEquals(LlamaCodes.DEADLINE, failed.failure.code)
  }

  @Test
  fun aNativeStepErrorIsATerminalFailure() = runTest {
    val fake = FakeNative(listOf(FakeNative.Script(stepErrorAt = 0)))
    val adapter = engine(fake).adapter(constrained = true)

    val failed = assertIs<ModelEvent.Failed>(adapter.generate(request()).toList().single())
    assertEquals(LlamaCodes.NATIVE_ERROR, failed.failure.code)
    assertEquals(1, fake.frees.get())
  }

  @Test
  fun aRenderFailureIsATerminalFailure() = runTest {
    val fake = FakeNative()
    fake.renderBytes = null
    val adapter = engine(fake).adapter(constrained = true)

    val failed = assertIs<ModelEvent.Failed>(adapter.generate(request()).toList().single())
    assertEquals(LlamaCodes.NATIVE_ERROR, failed.failure.code)
  }

  @Test
  fun busyFromTheShimIsRetryable() = runTest {
    val fake = FakeNative(listOf(FakeNative.Script(startCode = PlCodes.E_BUSY)))
    val adapter = engine(fake).adapter(constrained = true)

    val failed = assertIs<ModelEvent.Failed>(adapter.generate(request()).toList().single())
    assertEquals(LlamaCodes.BUSY, failed.failure.code)
  }

  // ---- tagged native handles (R-209) ---------------------------------------------------------

  @Test
  fun aGenerationOnANegativeTaggedHandleRunsAndIsFreed() = runTest {
    val fake = FakeNative(listOf(scriptOf("""{"action":"respond","text":"hello"}""")))
    val adapter = engine(fake).adapter(constrained = true)

    val events = adapter.generate(request()).toList()

    assertIs<ModelEvent.Complete>(events.last())
    val freed = fake.freedHandles.toList()
    assertEquals(1, freed.size, "the generation handle must be freed exactly once")
    assertTrue(
      freed.single() < 0L,
      "the fake hands out tagged pointers, so this proves no caller reads a handle's sign",
    )
  }

  @Test
  fun aStartFailureIsReportedByStatusAndFreesNothing() = runTest {
    val fake = FakeNative(listOf(FakeNative.Script(startCode = PlCodes.E_BUSY)))
    val adapter = engine(fake).adapter(constrained = true)

    val failed = assertIs<ModelEvent.Failed>(adapter.generate(request()).toList().single())

    assertEquals(LlamaCodes.BUSY, failed.failure.code)
    assertEquals(0, fake.frees.get(), "no generation was admitted, so nothing may be freed")
    assertEquals(emptyList(), fake.freedHandles.toList())
  }

  // ---- per-adapter sampling ------------------------------------------------------------------

  @Test
  fun eachAdapterGeneratesWithItsOwnSamplingAndTheEngineKeepsItsDefault() = runTest {
    val fake =
      FakeNative(
        listOf(
          scriptOf("""{"action":"respond","text":"a"}"""),
          scriptOf("""{"action":"respond","text":"b"}"""),
        )
      )
    val engine = engine(fake)

    engine
      .adapter(constrained = true, sampling = LlamaSampling(seed = 4242))
      .generate(request())
      .toList()
    engine.adapter(constrained = true).generate(request()).toList()

    assertEquals(
      listOf(4242, LlamaSampling().seed),
      fake.startedSampling.map { it.seed },
      "the adapter's own seed reaches pl_gen_start; the engine default is unchanged",
    )
    assertEquals(
      listOf(LlamaSampling().temperature, LlamaSampling().temperature),
      fake.startedSampling.map { it.temperature },
      "an overridden seed leaves the pinned temperature alone",
    )
  }

  // ---- close --------------------------------------------------------------------------------

  @Test
  fun closeIsRefusedWhileAGenerationIsAdmittedAndAllowedAfterwards() = runTest {
    val blocked = FakeNative.Script(blockAtStep = 0)
    val fake = FakeNative(listOf(blocked))
    val engine = engine(fake)
    val adapter = engine.adapter(constrained = true)

    val running = async { adapter.generate(request()).toList() }
    withContext(Dispatchers.IO) { blocked.stepEntered.await() }

    assertFailsWith<IllegalStateException> { engine.close() }
    assertFalse(fake.engineClosed)

    blocked.cancelGate.countDown()
    running.await()

    engine.close()
    assertTrue(fake.engineClosed)
  }

  @Test
  fun closeIsIdempotentAndNoGenerationStartsAfterIt() = runTest {
    val fake = FakeNative(listOf(scriptOf("""{"action":"respond","text":"x"}""")))
    val engine = engine(fake)
    val adapter = engine.adapter(constrained = true)

    engine.close()
    engine.close()

    val failed = assertIs<ModelEvent.Failed>(adapter.generate(request()).toList().single())
    assertEquals(LlamaCodes.NATIVE_ERROR, failed.failure.code)
    assertEquals(0, fake.startedPrompts.size)
  }

  // ---- cancellation ---------------------------------------------------------------------------

  @Test
  fun cancellationWhileStartIsInFlightStillCancelsAndFreesTheNativeGeneration() = runTest {
    val blocked = FakeNative.Script(blockInStart = true)
    val fake = FakeNative(listOf(blocked))
    val engine = engine(fake)
    val adapter = engine.adapter(constrained = true)

    val collecting = launch { adapter.generate(request()).toList() }
    withContext(Dispatchers.IO) { blocked.startEntered.await() }
    collecting.cancel()
    yield()
    blocked.startGate.countDown()
    collecting.join()

    assertTrue(fake.cancels.get() >= 1, "the native cancel flag was never set")
    assertEquals(1, fake.frees.get())
    // The slot is free again: a later generation is admitted rather than refused as busy.
    engine.close()
  }

  @Test
  fun cancellationDuringPromptProcessingWaitsForTheNativeLoopToExit() = runTest {
    val blocked = FakeNative.Script(blockAtStep = 0)
    val fake = FakeNative(listOf(blocked))
    val engine = engine(fake)
    val adapter = engine.adapter(constrained = true)

    val collecting = launch { adapter.generate(request()).toList() }
    withContext(Dispatchers.IO) { blocked.stepEntered.await() }
    collecting.cancel()
    collecting.join()

    assertEquals(1, fake.cancels.get())
    assertEquals(
      1,
      fake.frees.get(),
      "the flow completed before the native loop released the generation",
    )
    engine.close()
  }

  @Test
  fun cancellationDuringDecodingWaitsForTheNativeLoopToExit() = runTest {
    val blocked =
      FakeNative.Script(
        pieces = listOf("""{"action":"respond","text":"str""".encodeToByteArray()),
        blockAtStep = 1,
      )
    val fake = FakeNative(listOf(blocked))
    val engine = engine(fake)
    val adapter = engine.adapter(constrained = true)

    val deltas = Channel<String>(Channel.UNLIMITED)
    val collecting = launch {
      adapter.generate(request()).collect { if (it is ModelEvent.TextDelta) deltas.send(it.text) }
    }
    assertEquals("str", deltas.receive())
    withContext(Dispatchers.IO) { blocked.stepEntered.await() }
    collecting.cancel()
    collecting.join()

    assertEquals(1, fake.cancels.get())
    assertEquals(1, fake.frees.get())
    engine.close()
  }

  // ---- what reaches the shim ------------------------------------------------------------------

  @Test
  fun constrainedModePassesTheGrammarAndUnconstrainedPassesNone() = runTest {
    val fake = FakeNative(listOf(scriptOf("""{"action":"respond","text":"a"}""")))
    engine(fake).adapter(constrained = true).generate(request()).toList()
    assertContains(fake.startedGrammars.single()!!, "root ::=")

    val plain = FakeNative(listOf(scriptOf("""{"action":"respond","text":"a"}""")))
    engine(plain).adapter(constrained = false).generate(request()).toList()
    assertNull(plain.startedGrammars.single())
  }

  @Test
  fun thePromptIsTheRenderedTemplateFollowedByTheThinkingSuppressionPrefix() = runTest {
    val fake = FakeNative(listOf(scriptOf("""{"action":"respond","text":"a"}""")))
    val config = LlamaConfig(modelPath = "/models/pinned.gguf")
    LlamaEngine.open(fake, config, DIGEST).adapter(constrained = true).generate(request()).toList()

    assertEquals("RENDERED" + config.thinkingSuppressionPrefix, fake.startedPrompts.single())
    assertEquals(listOf("system", "user"), fake.rendered.single().first)
  }

  @Test
  fun theDeadlineIsBuiltInTheShimsOwnClockEpoch() = runTest {
    val fake = FakeNative(listOf(scriptOf("""{"action":"respond","text":"a"}""")))
    val limits = GenerationLimits(maxOutputTokens = 64, deadline = 2.seconds)
    engine(fake).adapter(constrained = true).generate(request(limits = limits)).toList()

    assertEquals(fake.nowNanos() + 2.seconds.inWholeNanoseconds, fake.startedDeadlines.single())
    assertEquals(64, fake.startedMaxTokens.single())
  }

  @Test
  fun noDeadlineAndNoTokenLimitReachTheShimAsZero() = runTest {
    val fake = FakeNative(listOf(scriptOf("""{"action":"respond","text":"a"}""")))
    engine(fake).adapter(constrained = true).generate(request()).toList()

    assertEquals(0L, fake.startedDeadlines.single())
    assertEquals(0, fake.startedMaxTokens.single())
  }

  // ---- R-157: the binding owns UTF-8 reassembly -------------------------------------------------

  @Test
  fun aMultiByteCharacterSplitAcrossStepsIsReassembledBeforeTheExtractorSeesIt() = runTest {
    // "ñ" and "🙂" split at every interior byte boundary: one byte per step.
    val output = """{"action":"respond","text":"señor 🙂"}"""
    val fake = FakeNative(listOf(scriptOf(output, chunkBytes = 1)))
    val adapter = engine(fake).adapter(constrained = true)

    val events = adapter.generate(request()).toList()

    val complete = assertIs<ModelEvent.Complete>(events.last())
    assertEquals("señor 🙂", complete.response.text)
    val streamed = events.filterIsInstance<ModelEvent.TextDelta>().joinToString("") { it.text }
    assertEquals("señor 🙂", streamed)
    assertTrue(streamed.none { it == '�' }, "a replacement character reached the user")
  }

  // ---- identity ---------------------------------------------------------------------------------

  @Test
  fun identityNamesTheModelDigestPrefixAndTheMode() = runTest {
    val engine = engine(FakeNative())
    assertEquals("llama:0123456789ab:constrained", engine.adapter(constrained = true).identity.id)
    assertEquals(
      "llama:0123456789ab:unconstrained",
      engine.adapter(constrained = false).identity.id,
    )
    assertTrue(engine.adapter(constrained = true).capabilities.structuredActions)
    assertTrue(engine.adapter(constrained = true).capabilities.streaming)
  }

  @Test
  fun footprintReportsWhatTheShimReported() = runTest {
    val fake = FakeNative()
    fake.footprintBytes = longArrayOf(1_024, -1)
    val footprint = engine(fake).footprint()
    assertEquals(1_024, footprint.rssCurrentBytes)
    assertEquals(-1, footprint.rssHighWaterBytes)
  }

  // ---- image input is refused (Task 15) ---------------------------------------------------

  private val imageRef =
    ImageRef(
      "img",
      "image/png",
      1,
      "ca358758f6d27e6cf45272937977a748fd88391db679ceda7dc7bf1f005ee879",
    )

  /** Serves one 1-byte image and counts opens. */
  private class OneImageSource : ImageSource {
    var opens = 0

    override suspend fun open(id: String): ImageReader? {
      opens++
      var done = false
      return object : ImageReader {
        override suspend fun read(buffer: ByteArray, offset: Int, maxBytes: Int): Int {
          if (done) return -1
          done = true
          buffer[offset] = 7
          return 1
        }

        override suspend fun close() = Unit
      }
    }
  }

  private fun llamaSession(
    adapter: es.wiyarmir.pizco.model.ModelAdapter,
    store: InMemorySessionStore,
    source: ImageSource,
  ) =
    Session(
      SessionId("session-image"),
      SessionConfig(
        adapter = adapter,
        tools = ToolRegistry.build {},
        instructions = "be nice",
        store = store,
        imageSource = source,
      ),
    )

  private fun assertNoEngineWork(fake: FakeNative) {
    assertTrue(fake.startedPrompts.isEmpty(), "genStart ran")
    assertTrue(fake.rendered.isEmpty(), "the chat template rendered")
  }

  @Test
  fun imageInputIsNeverDeclared() = runTest {
    val engine = engine(FakeNative())
    assertNull(engine.adapter(constrained = true).capabilities.imageInput)
    assertNull(engine.adapter(constrained = false).capabilities.imageInput)
  }

  @Test
  fun generateFailsWithTheLlamaCodeBeforeAnyEngineWork() = runTest {
    val fake = FakeNative(listOf(scriptOf("""{"action":"respond","text":"x"}""")))
    val adapter = engine(fake).adapter(constrained = true)
    val withImage =
      request().copy(messages = listOf(Message.User(listOf(UserPart.Image(imageRef)))))

    val events = adapter.generate(withImage).toList()

    val failed = assertIs<ModelEvent.Failed>(events.single())
    assertEquals(LlamaCodes.UNSUPPORTED_INPUT, failed.failure.code)
    assertNoEngineWork(fake)
    assertTrue(adapter.diagnostics.generations().isEmpty())
  }

  @Test
  fun aSessionOnLlamaRejectsImagesWithZeroEngineCalls() = runBlocking {
    val fake = FakeNative(listOf(scriptOf("""{"action":"respond","text":"x"}""")))
    val adapter = engine(fake).adapter(constrained = true)
    val source = OneImageSource()
    val store = InMemorySessionStore()

    val result =
      llamaSession(adapter, store, source)
        .send(listOf(UserPart.Text("look"), UserPart.Image(imageRef)))

    val failed = assertIs<RunResult.Failed>(result)
    assertEquals(FailureCodes.UNSUPPORTED_INPUT, failed.failure.code)
    assertNoEngineWork(fake)
    assertEquals(0, source.opens)
    assertTrue(adapter.diagnostics.generations().isEmpty())
  }

  @Test
  fun aSessionOnLlamaWithRestoredImageHistoryFailsWithZeroEngineCalls() = runBlocking {
    val store = InMemorySessionStore()
    val source = OneImageSource()
    // An image-capable session persists a message holding an image.
    val seeding =
      ScriptedModelAdapter(
        listOf(ScriptedModelAdapter.text("seen")),
        capabilities =
          ModelCapabilities(
            structuredActions = true,
            streaming = true,
            imageInput = ImageInput(setOf("image/png"), 8, 5_242_880, 20_971_520),
          ),
      )
    val seeded =
      llamaSession(seeding, store, source)
        .send(listOf(UserPart.Text("earlier"), UserPart.Image(imageRef)))
    assertIs<RunResult.Completed>(seeded)

    val fake = FakeNative(listOf(scriptOf("""{"action":"respond","text":"x"}""")))
    val adapter = engine(fake).adapter(constrained = true)
    val result = llamaSession(adapter, store, source).send("next")

    val failed = assertIs<RunResult.Failed>(result)
    assertEquals(FailureCodes.UNSUPPORTED_INPUT, failed.failure.code)
    assertNoEngineWork(fake)
    assertTrue(adapter.diagnostics.generations().isEmpty())
  }

  private companion object {
    const val DIGEST = "0123456789abcdef"
  }
}
