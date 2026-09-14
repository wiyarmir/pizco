package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private val ONE = buildJsonObject { put("a", JsonPrimitive(1)) }
private val NINE = buildJsonObject { put("a", JsonPrimitive(9)) }

/** A response that streams [count] deltas before finishing; more than the 64-slot buffer holds. */
private fun manyDeltas(count: Int): ScriptedStep =
  ScriptedStep.Respond(
    ModelResponse("done", finishReason = FinishReason.STOP),
    deltas = List(count) { "d$it" },
  )

/**
 * Asserts the run reported a stall of the given shape and that the duration it names is real: a
 * note of "0 ms" would mean the deadline was gone before the first send, not that anyone waited.
 */
private fun assertStalled(note: String?, prefix: String = "consumer stalled for "): Long {
  val text = assertNotNull(note)
  assertTrue(text.startsWith(prefix), "got $text")
  val millis = text.removePrefix(prefix).removeSuffix(" ms").toLong()
  assertTrue(millis > 0, "got $text")
  return millis
}

private suspend fun RunHandle.drainEvents(): List<Event> = buildList {
  while (true) add(nextEvent() ?: break)
}

/**
 * Real elapsed time: `runTest` skips `delay` on its own scheduler, and these tests are about what
 * the run's coroutines do on a real dispatcher while the test does not read events.
 */
private suspend fun sleep(millis: Long) = withContext(Dispatchers.Default) { delay(millis) }

/**
 * `runTest`'s own `withTimeout` counts virtual time, which never advances while the session's
 * coroutines work on a real dispatcher; this one bounds real time.
 */
private suspend fun <T> withRealTimeout(millis: Long, block: suspend () -> T): T =
  withContext(Dispatchers.Default) { withTimeout(millis) { block() } }

/** Waits, in real time, until core has assigned this run an id. */
private suspend fun RunHandle.awaitStarted() {
  withContext(Dispatchers.Default) { withTimeout(10_000) { while (runId == null) delay(5) } }
}

/**
 * Event delivery through the session handle (spec §2.3): core order, the synthesised terminal
 * event, the bounded buffer, the stalled and the abandoning consumer, and the push form.
 */
class EventDeliveryTest {

  @Test
  fun everyKindIsMappedAndCoreOrderIsPreserved() = runTest {
    val tool =
      EchoToolHandler(key = "k") { input ->
        if (input.contains("\"a\":9")) ValidationOutcome(false, "nine is not allowed")
        else ValidationOutcome(true, null)
      }
    val (adapter, _) =
      scriptedAdapter(
        // A truncated response is a protocol violation: core asks for a repair and retries.
        ScriptedModelAdapter.truncated("cut off"),
        ScriptedModelAdapter.call("note", ONE, id = "a1"),
        // Same operation key, so the second call is folded into the first.
        ScriptedModelAdapter.call("note", ONE, id = "a2"),
        // Business validation refuses this one.
        ScriptedModelAdapter.call("note", NINE, id = "a3"),
        ScriptedStep.Respond(
          ModelResponse("all done", finishReason = FinishReason.STOP),
          deltas = listOf("all ", "done"),
        ),
      )
    val session = handleOf(adapter, registryOfBindings(toolBinding("note", ToolKind.WRITE, tool)))

    val run = session.startRun("go", null)
    val outcome = run.await()
    val events = run.drainEvents()
    session.close()

    assertEquals(RunOutcomeKind.COMPLETED, outcome.kind, "outcome was ${outcome.failure?.message}")
    val kinds = events.map { it.kind }
    assertEquals(EventKind.RUN_STARTED, kinds.first())
    assertEquals(EventKind.RUN_FINISHED, kinds.last())
    listOf(
        EventKind.TURN_STARTED,
        EventKind.REPAIR_REQUESTED,
        EventKind.ASSISTANT_MESSAGE,
        EventKind.ACTION_VALIDATED,
        EventKind.ACTION_STARTED,
        EventKind.ACTION_COMPLETED,
        EventKind.ACTION_DEDUPLICATED,
        EventKind.ACTION_REJECTED,
        EventKind.TEXT_DELTA,
      )
      .forEach { assertContains(kinds, it, "missing $it in $kinds") }
    // Core order, not merely core content.
    assertTrue(
      kinds.indexOf(EventKind.ACTION_VALIDATED) < kinds.indexOf(EventKind.ACTION_STARTED),
      "got $kinds",
    )
    assertTrue(
      kinds.indexOf(EventKind.ACTION_STARTED) < kinds.indexOf(EventKind.ACTION_COMPLETED),
      "got $kinds",
    )
    assertTrue(
      kinds.indexOf(EventKind.ACTION_COMPLETED) < kinds.indexOf(EventKind.ACTION_DEDUPLICATED),
      "got $kinds",
    )
    assertTrue(
      kinds.indexOf(EventKind.ACTION_DEDUPLICATED) < kinds.indexOf(EventKind.ACTION_REJECTED),
      "got $kinds",
    )

    // The fields each kind carries.
    val turn = events.first { it.kind == EventKind.TURN_STARTED }
    assertEquals("note", turn.reason, "the allowed tools travel as a comma-separated list")
    assertEquals(
      "all done",
      events.filter { it.kind == EventKind.TEXT_DELTA }.joinToString("") { it.text.orEmpty() },
    )
    val validated = events.first { it.kind == EventKind.ACTION_VALIDATED }
    assertEquals("note", validated.toolName)
    assertEquals("""{"a":1}""", validated.argumentsJson)
    val completed = events.first { it.kind == EventKind.ACTION_COMPLETED }
    assertContains(assertNotNull(completed.resultJson), "\"ok\":true")
    val rejected = events.first { it.kind == EventKind.ACTION_REJECTED }
    assertContains(assertNotNull(rejected.reason), "nine is not allowed")
    assertContains(
      assertNotNull(events.first { it.kind == EventKind.ACTION_DEDUPLICATED }.reason),
      "duplicate of action a1",
    )
    assertEquals(1, tool.starts, "the deduplicated and the rejected call never ran")
    // Every event core emitted names the run; only the synthesised terminal may not.
    assertTrue(events.dropLast(1).all { it.runId == outcome.runId }, "got $events")
  }

  @Test
  fun runFinishedIsSynthesisedAfterTheDrainAndCarriesTheAwaitedOutcome() = runTest {
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter)

    val run = session.startRun("go", null)
    val outcome = run.await()
    val events = run.drainEvents()
    val finished = events.last()

    assertEquals(EventKind.RUN_FINISHED, finished.kind)
    val carried = assertNotNull(finished.outcome)
    assertEquals(outcome.kind, carried.kind)
    assertEquals(outcome.runId, carried.runId)
    assertEquals(outcome.text, carried.text)
    assertEquals(1, events.count { it.kind == EventKind.RUN_FINISHED })
    assertNull(run.nextEvent(), "the stream is over for good")
    assertNull(run.nextEvent())
    session.close()
  }

  @Test
  fun aConfirmationCarriesItsPromptAndActionKey() = runTest {
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.call("note", ONE, id = "a1"))
    val policy =
      object : PolicyHandler {
        override fun allowedTools(
          sessionId: String,
          runId: String,
          turn: Int,
          registered: List<String>,
        ): List<String> = registered

        override fun startDecide(
          action: ActionToDecide,
          sessionId: String,
          runId: String,
          turn: Int,
          completion: DecisionCompletion,
        ): HostCancelToken? {
          completion.requireConfirmation("may I write?", null)
          return null
        }
      }
    val session =
      handleOf(
        adapter,
        registryOfBindings(toolBinding("note", ToolKind.WRITE, EchoToolHandler())),
        policy = policy,
      )

    val run = session.startRun("go", null)
    val outcome = run.await()
    val events = run.drainEvents()
    session.close()

    assertEquals(RunOutcomeKind.AWAITING_CONFIRMATION, outcome.kind)
    val required = events.first { it.kind == EventKind.CONFIRMATION_REQUIRED }
    assertEquals("may I write?", required.reason)
    assertEquals(assertNotNull(outcome.pendingConfirmation).actionKey, required.actionKey)
  }

  @Test
  fun aFullBufferBlocksNeitherCompletionNorTheBufferedEvents() = runTest {
    val (adapter, _) = scriptedAdapter(manyDeltas(200))
    val session = handleOf(adapter, config = sessionConfig(wallDeadlineMillis = 1_500))

    // Nobody calls nextEvent() while the run streams: the producer fills the 64 slots, waits, and
    // the sink detaches rather than holding the run open.
    val run = session.startRun("go", null)
    val outcome = run.await()

    assertTrue(
      outcome.kind == RunOutcomeKind.COMPLETED || outcome.kind == RunOutcomeKind.EXHAUSTED,
      "the run reached its own end, not a cancellation: ${outcome.kind}",
    )
    assertStalled(outcome.sinkDetached)
    val events = run.drainEvents()
    assertEquals(
      EVENT_BUFFER,
      events.size - 1,
      "exactly the 64 buffered events survive, then the synthesised terminal",
    )
    assertEquals(EventKind.RUN_FINISHED, events.last().kind)
    assertNull(run.nextEvent())
    session.close()
  }

  @Test
  fun aFullBufferBlocksNoCancellationEither() = runTest {
    val (adapter, _) = scriptedAdapter(manyDeltas(200))
    val session = handleOf(adapter, config = sessionConfig(wallDeadlineMillis = 30_000))

    val run = session.startRun("go", null)
    val awaited = async { run.await() }
    // The producer is parked on a full buffer with nobody reading; cancelling still returns.
    run.awaitStarted()
    sleep(100)
    run.cancel()
    val outcome = awaited.await()

    assertEquals(RunOutcomeKind.CANCELLED, outcome.kind)
    assertNotNull(outcome.runId, "core had started this run, so it has an id")
    assertEquals(EventKind.RUN_FINISHED, run.drainEvents().last().kind)
    session.close()
  }

  @Test
  fun aStalledConsumerIsDetachedAndTheRunStillEnds() = runTest {
    val (adapter, _) = scriptedAdapter(manyDeltas(200))
    val session = handleOf(adapter, config = sessionConfig(wallDeadlineMillis = 300))

    val run = session.startRun("go", null)
    val outcome = run.await()

    assertContains(
      assertNotNull(
        outcome.sinkDetached,
        "outcome was ${outcome.kind} limit=${outcome.exhaustedLimit} elapsed=${outcome.usage?.elapsedMillis} turns=${outcome.usage?.turns}",
      ),
      "consumer stalled for",
    )
    assertTrue(
      outcome.kind != RunOutcomeKind.CANCELLED && outcome.kind != RunOutcomeKind.CLOSED,
      "the run ended by itself: ${outcome.kind}",
    )
    session.close()
  }

  @Test
  fun releasingTheStreamDropsTheBufferAndLeavesTheRunAlone() = runTest {
    val (adapter, _) = scriptedAdapter(manyDeltas(200))
    val session = handleOf(adapter, config = sessionConfig(wallDeadlineMillis = 30_000))

    val run = session.startRun("go", null)
    val awaited = async { run.await() }
    run.awaitStarted()
    sleep(100)
    run.releaseEvents()
    val outcome = awaited.await()

    assertEquals(RunOutcomeKind.COMPLETED, outcome.kind, "releasing is not cancelling")
    assertNull(outcome.sinkDetached, "a released stream is not a stalled one")
    val finished = assertNotNull(run.nextEvent())
    assertEquals(EventKind.RUN_FINISHED, finished.kind, "the buffer is gone, the terminal is not")
    assertNull(run.nextEvent())
    session.close()
  }

  @Test
  fun releasingTheStreamEndsAPendingReadWhileTheRunIsStillGoing() = runTest {
    val tool = GatedToolHandler()
    val (adapter, _) =
      scriptedAdapter(
        ScriptedModelAdapter.call("note", ONE, id = "a1"),
        ScriptedModelAdapter.text("done"),
      )
    val session = handleOf(adapter, registryOfBindings(toolBinding("note", ToolKind.WRITE, tool)))

    val run = session.startRun("go", null)
    // The run is held open inside the tool, so the outcome is a long way off and the consumer
    // below ends up parked in `nextEvent()` on an empty channel.
    val completion = withRealTimeout(20_000) { tool.started.await() }
    val seen = mutableListOf<Event>()
    val consumer = async(Dispatchers.Default) { while (true) seen += run.nextEvent() ?: break }
    sleep(200)
    assertTrue(consumer.isActive, "the consumer is parked on an empty channel")

    run.releaseEvents()

    withRealTimeout(2_000) { consumer.await() }
    assertTrue(
      seen.none { it.kind == EventKind.RUN_FINISHED },
      "the outcome was not known at release, so nothing terminal was synthesised: ${seen.map { it.kind }}",
    )
    assertNull(run.nextEvent(), "a released stream stays ended")

    // Releasing left the run alone: it is still gated, and it still reaches its own outcome.
    completion.succeed("""{"ok":true}""")
    assertEquals(RunOutcomeKind.COMPLETED, withRealTimeout(20_000) { run.await() }.kind)
    session.close()
  }

  @Test
  fun aPushSinkSeesEveryEventAndNextEventOnlyTheTerminal() = runTest {
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter)
    val sink = RecordingSink()

    val run = session.startRun("go", sink)
    val outcome = run.await()

    assertEquals(RunOutcomeKind.COMPLETED, outcome.kind)
    assertEquals(EventKind.RUN_STARTED, sink.events.first().kind)
    assertTrue(
      sink.events.none { it.kind == EventKind.RUN_FINISHED },
      "the outcome is not an event",
    )
    assertEquals(EventKind.RUN_FINISHED, assertNotNull(run.nextEvent()).kind)
    assertNull(run.nextEvent())
    session.close()
  }

  @Test
  fun aStalledPushSinkIsDetachedAndNeverHoldsTheOutcome() = runTest {
    val (adapter, _) = scriptedAdapter(manyDeltas(200))
    val session = handleOf(adapter, config = sessionConfig(wallDeadlineMillis = 300))
    // A sink that stops returning: not a throw, just a host that wedges its own thread on the
    // third event. Nothing can cancel that, so the run must publish its outcome without it.
    val sink = BlockingSink(blockFrom = 3)

    val run = session.startRun("go", sink)
    val outcome = withRealTimeout(20_000) { run.await() }

    assertStalled(outcome.sinkDetached)
    assertTrue(
      outcome.kind != RunOutcomeKind.CANCELLED && outcome.kind != RunOutcomeKind.CLOSED,
      "the run ended by itself: ${outcome.kind}",
    )
    val delivered = sink.delivered
    sleep(100)
    assertEquals(delivered, sink.delivered, "a detached sink is fed nothing more")

    sink.release()
    withRealTimeout(20_000) { session.close() }
  }

  @Test
  fun aRunThatRanOutOfWallStillDrainsItsPushSink() = runTest {
    val tool = EchoToolHandler()
    val (adapter, _) =
      scriptedAdapter(
        // Forty deltas and a tool call: more than a slow sink can take while the run lasts, but
        // fewer than the 64 the buffer holds, so nothing stalls mid-run.
        ScriptedStep.Respond(
          ModelResponse(
            "",
            actions = listOf(ActionRequest(ActionId("a1"), "note", ONE)),
            finishReason = FinishReason.TOOL_CALLS,
          ),
          deltas = List(40) { "d$it" },
        ),
        // The second turn outlives the wall deadline, so the run ends EXHAUSTED with events still
        // in the buffer - the case where a wall-derived drain budget would be zero.
        ScriptedStep.Respond(
          ModelResponse("late", finishReason = FinishReason.STOP),
          delay = 2.seconds,
        ),
      )
    val session =
      handleOf(
        adapter,
        registryOfBindings(toolBinding("note", ToolKind.WRITE, tool)),
        config = sessionConfig(wallDeadlineMillis = 300),
      )
    val sink = SlowSink(perEventMillis = 10)

    val run = session.startRun("go", sink)
    val outcome = withRealTimeout(30_000) { run.await() }

    assertEquals(RunOutcomeKind.EXHAUSTED, outcome.kind)
    assertEquals("WALL_DEADLINE", outcome.exhaustedLimit)
    assertNull(outcome.sinkDetached, "a sink that finishes inside the drain budget is not stalled")
    assertEquals(
      List(40) { "d$it" },
      sink.events.filter { it.kind == EventKind.TEXT_DELTA }.map { it.text },
      "every buffered event reached the sink, in order",
    )
    session.close()
  }

  @Test
  fun aSinkThatWedgesDuringTheDrainIsReportedWithItsRealDuration() = runTest {
    val (adapter, _) =
      scriptedAdapter(
        ScriptedStep.Respond(
          ModelResponse("done", finishReason = FinishReason.STOP),
          deltas = List(20) { "d$it" },
        )
      )
    val session = handleOf(adapter, config = sessionConfig(wallDeadlineMillis = 30_000))
    // Twenty-odd events, so the buffer never fills and nothing stalls mid-run; the sink wedges on
    // its second event, which leaves the rest of them for the post-run drain to fail to deliver.
    val sink = BlockingSink(blockFrom = 2)

    val run = session.startRun("go", sink)
    val outcome = withRealTimeout(30_000) { run.await() }

    assertEquals(RunOutcomeKind.COMPLETED, outcome.kind, "a wedged sink never fails a run")
    val stalled = assertStalled(outcome.sinkDetached, "consumer stalled during drain for ")
    assertTrue(stalled >= 1_000, "the drain budget was actually spent: $stalled ms")

    sink.release()
    withRealTimeout(20_000) { session.close() }
  }

  @Test
  fun aThrowingPushSinkIsDetachedAndNamedInTheOutcome() = runTest {
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter)
    val sink = RecordingSink(throwOnFirst = true)

    val run = session.startRun("go", sink)
    val outcome = run.await()

    assertEquals(RunOutcomeKind.COMPLETED, outcome.kind, "a host callback never fails a run")
    assertContains(assertNotNull(outcome.hostCallbackFailure), "sink is on fire")
    assertEquals(1, sink.throws)
    assertTrue(sink.events.isEmpty(), "delivery stopped at the first throw")
    session.close()
  }
}
