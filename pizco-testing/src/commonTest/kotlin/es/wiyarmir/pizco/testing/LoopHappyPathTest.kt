package es.wiyarmir.pizco.testing

import es.wiyarmir.pizco.IdGenerator
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.policy.AllowAllPolicy
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.RunOutcome
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.TestTimeSource
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest

class LoopHappyPathTest {
  private fun session(
    adapter: ModelAdapter,
    tools: ToolRegistry = ToolRegistry.build {},
    idGenerator: IdGenerator = sequentialIdGenerator(),
  ): Session =
    Session(
      SessionId("session-1"),
      SessionConfig(
        adapter = adapter,
        tools = tools,
        instructions = "be nice",
        policy = AllowAllPolicy,
        store = InMemorySessionStore(),
        idGenerator = idGenerator,
      ),
    )

  @Test
  fun textOnlyScriptCompletes() = runTest {
    val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("hi")))
    val recorder = EventRecorder()
    val session = session(adapter)

    val result = session.send("hello", recorder)

    assertIs<RunResult.Completed>(result)
    assertEquals("hi", result.text)

    val snapshot = assertNotNull(session.snapshots.value)
    val transcript = snapshot.state.transcript
    assertEquals(2, transcript.size)
    assertIs<Message.User>(transcript[0])
    val assistant = assertIs<Message.Assistant>(transcript[1])
    assertEquals("hi", assistant.text)

    val lastRun = assertNotNull(snapshot.state.lastRun)
    assertEquals(result.runId, lastRun.runId)
    assertEquals(RunOutcome.COMPLETED, lastRun.outcome)
    // Not a full BudgetUsage equality: result.usage and lastRun.usage are two separate reads of
    // the live (TimeSource.Monotonic) tracker a moment apart, so elapsedMillis may differ.
    assertEquals(result.usage.turns, lastRun.usage.turns)
    assertEquals(result.usage.toolCalls, lastRun.usage.toolCalls)
    assertEquals(result.usage.repairs, lastRun.usage.repairs)

    val eventTypes = recorder.events.map { it::class.simpleName }
    assertEquals(listOf("RunStarted", "TurnStarted", "AssistantMessage", "RunFinished"), eventTypes)
  }

  @Test
  fun toolCallThenTextCompletes() = runTest {
    val tool = echoTool()
    val registry = ToolRegistry.build { add(tool) }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("x"), id = "action-1"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val session = session(adapter, registry)

    val result = session.send("hello")

    assertIs<RunResult.Completed>(result)
    assertEquals("done", result.text)
    assertEquals(1, tool.invocationCount)

    val (input, context) = tool.invocations.single()
    assertEquals("x", input.text)
    assertEquals("echo@1:{\"text\":\"x\"}", context.idempotencyKey)

    val snapshot = session.snapshots.value!!
    val transcript = snapshot.state.transcript
    assertEquals(4, transcript.size)
    assertIs<Message.User>(transcript[0])
    val assistantWithAction = assertIs<Message.Assistant>(transcript[1])
    assertEquals(1, assistantWithAction.actions.size)
    val toolResult = assertIs<Message.ToolResult>(transcript[2])
    assertIs<ToolOutcome.Success>(toolResult.outcome)
    val finalAssistant = assertIs<Message.Assistant>(transcript[3])
    assertEquals("done", finalAssistant.text)

    val completedActions = snapshot.state.completedActions
    assertEquals(1, completedActions.size)
    assertIs<ActionStatus.Completed>(completedActions.single().status)

    assertEquals(2, result.usage.turns)
    assertEquals(1, result.usage.toolCalls)
  }

  @Test
  fun textDeltasEmittedInOrderBeforeAssistantMessage() = runTest {
    val adapter =
      ScriptedModelAdapter(
        listOf(ScriptedStep.Respond(response = completeText("hi"), deltas = listOf("h", "i")))
      )
    val recorder = EventRecorder()
    val session = session(adapter)

    session.send("hello", recorder)

    val deltaAndAssistantEvents =
      recorder.events.filter { it is RunEvent.TextDelta || it is RunEvent.AssistantMessage }
    assertEquals(3, deltaAndAssistantEvents.size)
    assertEquals("h", (deltaAndAssistantEvents[0] as RunEvent.TextDelta).text)
    assertEquals("i", (deltaAndAssistantEvents[1] as RunEvent.TextDelta).text)
    assertIs<RunEvent.AssistantMessage>(deltaAndAssistantEvents[2])
  }

  @Test
  fun askUserYieldsAwaitingInputAndClearsActiveRun() = runTest {
    val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.askUser("what is your name?")))
    val session = session(adapter)

    val result = session.send("hello")

    assertIs<RunResult.AwaitingInput>(result)
    assertEquals("what is your name?", result.question)
    assertNull(session.snapshots.value!!.state.activeRun)
  }

  @Test
  fun secondSendIncludesPriorTranscriptInModelRequest() = runTest {
    val adapter =
      ScriptedModelAdapter(
        listOf(ScriptedModelAdapter.text("first"), ScriptedModelAdapter.text("second"))
      )
    val session = session(adapter)

    session.send("hello")
    session.send("again")

    val secondRequest = adapter.requests[1]
    assertEquals(3, secondRequest.messages.size)
    assertIs<Message.User>(secondRequest.messages[0])
    assertIs<Message.Assistant>(secondRequest.messages[1])
    assertIs<Message.User>(secondRequest.messages[2])
  }

  @Test
  fun collectingSnapshotsBeforeSendYieldsNullAndNoRequests() = runTest {
    val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("hi")))
    val session = session(adapter)

    assertNull(session.snapshots.value)
    assertEquals(0, adapter.requests.size)
  }

  @Test
  fun twoIndependentSessionsRunConcurrently() = runTest {
    val adapter1 = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("one")))
    val adapter2 = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("two")))
    val session1 = session(adapter1)
    val session2 = session(adapter2)

    val result1 = async { session1.send("hello") }
    val result2 = async { session2.send("hello") }

    val r1 = assertIs<RunResult.Completed>(result1.await())
    val r2 = assertIs<RunResult.Completed>(result2.await())
    assertEquals("one", r1.text)
    assertEquals("two", r2.text)
  }

  // ---- archive uses the live tracker usage at the moment the run finished, not the last-
  // persisted RunState.usage (which may lag behind if time advances after the last mid-run
  // persist and before the run's terminal step) ----------------------------------------------

  @OptIn(ExperimentalTime::class)
  @Test
  fun cumulativeUsageAfterCompletionReflectsTheLiveTrackerNotTheLastPersistedRunUsage() = runTest {
    val timeSource = TestTimeSource()
    val tool = echoTool()
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"),
          // Advances the clock *during* the second generation call, i.e. after the turn's own
          // mid-run persist (which captured tracker.usage before this advance) but before the
          // run finishes.
          ScriptedStep.Dynamic { _ ->
            timeSource += 5.seconds
            ScriptedModelAdapter.text("done")
          },
        )
      )
    val session =
      Session(
        SessionId("live-usage"),
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build { add(tool) },
          instructions = "be nice",
          policy = AllowAllPolicy,
          store = InMemorySessionStore(),
          timeSource = timeSource,
        ),
      )

    val result = session.send("hello")

    assertIs<RunResult.Completed>(result)
    val snapshot = session.snapshots.value!!
    assertEquals(result.usage.elapsedMillis, snapshot.state.lastRun!!.usage.elapsedMillis)
    assertEquals(result.usage.elapsedMillis, snapshot.state.cumulativeUsage.elapsedMillis)
    assertTrue(snapshot.state.cumulativeUsage.elapsedMillis >= 5_000)
  }

  private fun completeText(text: String) =
    es.wiyarmir.pizco.model.ModelResponse(
      text = text,
      finishReason = es.wiyarmir.pizco.model.FinishReason.STOP,
    )

  private fun sequentialIdGenerator(): IdGenerator {
    var counter = 0
    return object : IdGenerator {
      override fun next(): String = "id-${counter++}"
    }
  }
}
