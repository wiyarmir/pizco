package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.policy.AllowAllPolicy
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.InMemorySessionStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private val EMPTY_REQUEST =
  ModelRequest(
    instructions = "be nice",
    messages = emptyList(),
    tools = emptyList(),
    limits = GenerationLimits(),
  )

private val DONE =
  PizcoJson.encodeToString(
    ModelResponse.serializer(),
    ModelResponse("done", finishReason = FinishReason.STOP),
  )

private fun adapterOf(handler: ModelAdapterHandler) =
  HostModelAdapter(handler, "host:test", capabilities())

/** Emits each turn's steps, one at a time, awaiting every acknowledgement. */
private class TurnHandler(private val turns: List<List<Emission>>) : ModelAdapterHandler {
  val requests: MutableList<String> = mutableListOf()

  override fun startGenerate(requestJson: String, emitter: ModelEmitter): HostCancelToken? {
    requests += requestJson
    val steps = turns[requests.size - 1]
    var index = 0
    fun emitNext() {
      if (index >= steps.size) return
      val step = steps[index++]
      step(
        emitter,
        object : EmitAck {
          override fun accepted() = emitNext()

          override fun rejected(reason: String) = Unit
        },
      )
    }
    emitNext()
    return null
  }
}

/**
 * The acknowledged emitter of spec §2.7, driven through `HostModelAdapter.generate` with controlled
 * demand: the flow is consumed as a channel, so nothing is drained until the test asks for it.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class EmitterTest {

  @Test
  fun everyAcknowledgedEventArrivesExactlyOnceAndInOrder() = runTest {
    val steps =
      (0 until HOST_MODEL_BUFFER).map { delta("d$it") } + delta("parked-17") + complete(DONE)
    val handler = ChainHandler(steps)
    val channel = adapterOf(handler).generate(EMPTY_REQUEST).produceIn(this)
    runCurrent()

    // The buffer is full and the uniquely identified 17th delta is parked, unacknowledged.
    assertEquals(HOST_MODEL_BUFFER + 1, handler.emitted)
    assertEquals(List(HOST_MODEL_BUFFER) { "accepted" }, handler.outcomes)

    val collected = mutableListOf<ModelEvent>()
    channel.consumeEach { collected += it }

    assertEquals(
      (0 until HOST_MODEL_BUFFER).map { ModelEvent.TextDelta("d$it") } +
        ModelEvent.TextDelta("parked-17") +
        ModelEvent.Complete(decodeHostResponse(DONE)),
      collected,
    )
    assertEquals(List(steps.size) { "accepted" }, handler.outcomes)
  }

  @Test
  fun aTerminalParkedInThePendingSlotIsDeliveredAfterEveryAcceptedDelta() = runTest {
    val steps = (0 until HOST_MODEL_BUFFER).map { delta("d$it") } + complete(DONE)
    val handler = ChainHandler(steps)
    val channel = adapterOf(handler).generate(EMPTY_REQUEST).produceIn(this)
    runCurrent()

    assertEquals(HOST_MODEL_BUFFER + 1, handler.emitted)
    assertEquals(HOST_MODEL_BUFFER, handler.outcomes.size, "the terminal is the parked pair")

    val collected = mutableListOf<ModelEvent>()
    channel.consumeEach { collected += it }

    assertEquals(HOST_MODEL_BUFFER + 1, collected.size)
    assertEquals(ModelEvent.Complete(decodeHostResponse(DONE)), collected.last())
    assertEquals(List(steps.size) { "accepted" }, handler.outcomes)
  }

  @Test
  fun aSecondEmissionWhileOneIsPendingIsRefusedAsOverrun() = runTest {
    val overrun = RecordingAck()
    val terminal = RecordingAck()
    val handler =
      object : ModelAdapterHandler {
        override fun startGenerate(
          requestJson: String,
          emitter: ModelEmitter,
        ): HostCancelToken? {
          emitter.textDelta(
            "first",
            object : EmitAck {
              override fun accepted() = emitter.complete(DONE, terminal)

              override fun rejected(reason: String) = Unit
            },
          )
          // The producer did not await the first acknowledgement.
          emitter.textDelta("second", overrun)
          assertEquals(listOf("rejected:overrun"), overrun.outcomes, "refused synchronously")
          return null
        }
      }

    val collected = adapterOf(handler).generate(EMPTY_REQUEST).toList()

    assertEquals(
      listOf(ModelEvent.TextDelta("first"), ModelEvent.Complete(decodeHostResponse(DONE))),
      collected,
      "the overrun event is never delivered",
    )
    assertEquals(listOf("accepted"), terminal.outcomes)
  }

  @Test
  fun emissionsAfterAnAcceptedTerminalAreRefusedAndCounted() = runTest {
    val handler = ChainHandler(listOf(complete(DONE), delta("late-1"), delta("late-2")))
    val adapter = adapterOf(handler)

    val collected = adapter.generate(EMPTY_REQUEST).toList()

    assertEquals(listOf(ModelEvent.Complete(decodeHostResponse(DONE))), collected)
    assertEquals(
      listOf("accepted", "rejected:after_terminal", "rejected:after_terminal"),
      handler.outcomes,
    )
    assertEquals(2, adapter.lateEmissions.value)
  }

  @Test
  fun cancellingTheGenerationCancelsTheTokenAndResumesTheParkedAck() = runTest {
    val steps =
      (0 until HOST_MODEL_BUFFER).map { delta("d$it") } + delta("parked") + delta("after-cancel")
    val token = EmissionToken()
    val handler = ChainHandler(steps, token)
    val adapter = adapterOf(handler)
    val channel = adapter.generate(EMPTY_REQUEST).produceIn(backgroundScope)
    runCurrent()

    assertEquals(HOST_MODEL_BUFFER + 1, handler.emitted)
    assertEquals(0, token.cancellations)

    channel.cancel()
    runCurrent()

    assertEquals(1, token.cancellations)
    assertEquals(
      listOf("rejected:cancelled", "rejected:cancelled"),
      handler.outcomes.drop(HOST_MODEL_BUFFER),
      "the parked pair is resumed, and the emission that followed it is refused",
    )
    assertEquals(HOST_MODEL_BUFFER + 2, handler.emitted)
    assertEquals(1, adapter.lateEmissions.value, "only the refused emission is late")
  }

  @Test
  fun anEmissionAfterTheGenerationEndedIsRefusedAsClosed() = runTest {
    val handler = ChainHandler(listOf(delta("a"), complete(DONE)))
    val adapter = adapterOf(handler)
    adapter.generate(EMPTY_REQUEST).toList()

    val late = RecordingAck()
    handler.emitter!!.textDelta("much later", late)

    assertEquals(listOf("rejected:closed"), late.outcomes)
    assertEquals(1, adapter.lateEmissions.value)
  }

  @Test
  fun aHostReportedCancellationIsAModelFailureAndNotARunCancellation() = runTest {
    val handler = ChainHandler(listOf(hostCancelled()))

    val failed =
      assertIs<ModelEvent.Failed>(adapterOf(handler).generate(EMPTY_REQUEST).toList().single())

    assertEquals(HOST_MODEL_CANCELLED, failed.failure.code)
    assertTrue(failed.failure.retryable)
    assertEquals(listOf("accepted"), handler.outcomes)
  }

  @Test
  fun aProducerAwaitingEveryAckIsBoundedByTheCollector() = runTest {
    val total = 40
    val handler = ChainHandler((0 until total).map { delta("d$it") } + complete(DONE))
    val channel = adapterOf(handler).generate(EMPTY_REQUEST).produceIn(this)
    runCurrent()

    var received = 0
    var maxInFlight = handler.emitted - received
    channel.consumeEach {
      received++
      runCurrent()
      maxInFlight = maxOf(maxInFlight, handler.emitted - received)
    }

    assertEquals(total + 1, received)
    assertEquals(
      HOST_MODEL_BUFFER + 1,
      maxInFlight,
      "16 buffered plus the one in the pending slot, never more",
    )
  }

  @Test
  fun aRunOverAHostAdapterCompletes() = runTest {
    val calls = mutableListOf<String>()
    val toolHandler =
      object : ToolHandler {
        override fun validate(inputJson: String) = ValidationOutcome(true, null)

        override fun operationKey(inputJson: String): String? = null

        override fun start(
          inputJson: String,
          context: ToolContext,
          completion: ToolCompletion,
        ): HostCancelToken? {
          calls += inputJson
          completion.succeed("{\"saved\":true}")
          return null
        }
      }
    val registry =
      ToolRegistryHandle.build(
          listOf(
            ToolBinding(
              ToolDefinition(
                "note",
                1,
                "writes a note",
                ToolKind.WRITE,
                """{"type":"object","properties":{"text":{"type":"string"}},""" +
                  """"required":["text"],"additionalProperties":false}""",
              ),
              toolHandler,
            )
          )
        )
        .registry!!

    val callTurn =
      PizcoJson.encodeToString(
        ModelResponse.serializer(),
        ModelResponse(
          text = "",
          actions =
            listOf(
              ActionRequest(
                ActionId("a1"),
                "note",
                buildJsonObject { put("text", JsonPrimitive("hi")) },
              )
            ),
          finishReason = FinishReason.TOOL_CALLS,
        ),
      )
    val handler =
      TurnHandler(
        listOf(
          listOf(delta("thin"), delta("king"), complete(callTurn)),
          listOf(complete(DONE)),
        )
      )
    val handle =
      Adapters.host(
        handler = handler,
        identity = "host:test",
        structuredActions = true,
        streaming = true,
        reservedToolNames = emptyList(),
      )

    val session =
      Session(
        SessionId("s1"),
        SessionConfig(
          adapter = handle.core,
          tools = registry.core,
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = InMemorySessionStore(),
        ),
      )
    val result = session.send("write a note")

    assertIs<RunResult.Completed>(result)
    assertEquals("done", result.text)
    assertEquals(listOf("{\"text\":\"hi\"}"), calls)
    assertEquals(2, handler.requests.size)
    assertTrue(handler.requests.first().contains("\"format\":1"))
    handle.close()
  }
}
