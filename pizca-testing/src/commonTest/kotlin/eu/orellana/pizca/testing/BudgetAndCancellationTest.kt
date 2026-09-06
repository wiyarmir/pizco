package eu.orellana.pizca.testing

import eu.orellana.pizca.Message
import eu.orellana.pizca.SessionId
import eu.orellana.pizca.budget.BudgetLimit
import eu.orellana.pizca.budget.Budgets
import eu.orellana.pizca.policy.AllowAllPolicy
import eu.orellana.pizca.runtime.FailureCodes
import eu.orellana.pizca.runtime.RunResult
import eu.orellana.pizca.runtime.Session
import eu.orellana.pizca.runtime.SessionConfig
import eu.orellana.pizca.session.ActionStatus
import eu.orellana.pizca.session.InMemorySessionStore
import eu.orellana.pizca.session.RunPhase
import eu.orellana.pizca.tool.ToolKind
import eu.orellana.pizca.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

/**
 * Budgets, busy conflict and cancellation at every boundary: turn/tool-call/wall-deadline
 * exhaustion, concurrent-send rejection, and cancellation during generation and during
 * READ/WRITE tool execution never gets silently converted into feedback for the model.
 */
class BudgetAndCancellationTest {

    // ---- turn / tool-call / wall-deadline budgets ------------------------------------------

    @Test
    fun turnLimitExhaustsAfterEightTurnsWithEightToolCalls() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val steps = (1..9).map { ScriptedModelAdapter.call("echo", echoArgs("x")) } + ScriptedModelAdapter.text("done")
        val adapter = ScriptedModelAdapter(steps)
        val sessionId = SessionId("turns")
        val store = InMemorySessionStore()
        val session =
            Session(
                sessionId,
                SessionConfig(
                    adapter = adapter,
                    tools = registry,
                    instructions = "be nice",
                    policy = AllowAllPolicy,
                    store = store,
                    budgets = Budgets(maxTurns = 8),
                ),
            )

        val result = session.send("hi")

        val exhausted = assertIs<RunResult.Exhausted>(result)
        assertEquals(BudgetLimit.TURNS, exhausted.limit)
        assertEquals(8, exhausted.usage.turns)
        assertEquals(8, exhausted.usage.toolCalls)
        assertEquals(8, adapter.requests.size)
        assertEquals(8, tool.invocationCount)

        val persisted = store.load(sessionId)!!.value
        assertEquals(8, persisted.cumulativeUsage.turns)
    }

    @Test
    fun toolCallLimitExhaustsAfterTwoInvocations() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val steps = (1..3).map { ScriptedModelAdapter.call("echo", echoArgs("x")) }
        val adapter = ScriptedModelAdapter(steps)
        val session =
            Session(
                SessionId("tool-calls"),
                SessionConfig(
                    adapter = adapter,
                    tools = registry,
                    instructions = "be nice",
                    policy = AllowAllPolicy,
                    store = InMemorySessionStore(),
                    budgets = Budgets(maxToolCalls = 2),
                ),
            )

        val result = session.send("hi")

        val exhausted = assertIs<RunResult.Exhausted>(result)
        assertEquals(BudgetLimit.TOOL_CALLS, exhausted.limit)
        assertEquals(2, tool.invocationCount)
    }

    @OptIn(ExperimentalTime::class)
    @Test
    fun wallDeadlineExhaustsWithNoFurtherAdapterRequest() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val timeSource = TestTimeSource()
        val adapter =
            ScriptedModelAdapter(
                listOf(
                    ScriptedStep.Dynamic { _ ->
                        timeSource += 61.seconds
                        ScriptedModelAdapter.call("echo", echoArgs("x"))
                    },
                ),
            )
        val session =
            Session(
                SessionId("wall"),
                SessionConfig(
                    adapter = adapter,
                    tools = registry,
                    instructions = "be nice",
                    policy = AllowAllPolicy,
                    store = InMemorySessionStore(),
                    timeSource = timeSource,
                ),
            )

        val result = session.send("hi")

        val exhausted = assertIs<RunResult.Exhausted>(result)
        assertEquals(BudgetLimit.WALL_DEADLINE, exhausted.limit)
        assertEquals(1, adapter.requests.size)
        assertEquals(0, tool.invocationCount)
    }

    // ---- busy conflict ----------------------------------------------------------------------

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun concurrentSendWhileBusyReturnsBusyWithFirstRunId() = runTest {
        val adapter = ScriptedModelAdapter(listOf(ScriptedStep.Hang))
        val session =
            Session(
                SessionId("busy"),
                SessionConfig(
                    adapter = adapter,
                    tools = ToolRegistry.build {},
                    instructions = "be nice",
                    policy = AllowAllPolicy,
                    store = InMemorySessionStore(),
                ),
            )

        val job = launch { session.send("hi") }
        advanceUntilIdle()

        val firstRunId = session.snapshots.value?.state?.activeRun?.runId
        val busy = assertIs<RunResult.Busy>(session.send("again"))
        assertEquals(firstRunId, busy.runId)

        job.cancelAndJoin()
    }

    // ---- cancellation during generation -------------------------------------------------------

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancellationDuringGenerationStopsTheRunAndCancelsTheAdapter() = runTest {
        val cancelled = CompletableDeferred<Unit>()
        val adapter =
            ScriptedModelAdapter(
                listOf(
                    ScriptedStep.Dynamic {
                        try {
                            awaitCancellation()
                        } finally {
                            cancelled.complete(Unit)
                        }
                    },
                ),
            )
        val sessionId = SessionId("gen-cancel")
        val store = FaultInjectingSessionStore()
        val session =
            Session(
                sessionId,
                SessionConfig(
                    adapter = adapter,
                    tools = ToolRegistry.build {},
                    instructions = "be nice",
                    policy = AllowAllPolicy,
                    store = store,
                ),
            )

        var caught: Throwable? = null
        val job =
            launch {
                try {
                    session.send("hi")
                } catch (e: CancellationException) {
                    caught = e
                    throw e
                }
            }
        advanceUntilIdle()
        job.cancelAndJoin()

        assertIs<CancellationException>(caught)
        assertTrue(cancelled.isCompleted)

        val persisted = store.load(sessionId)!!.value
        assertNull(persisted.activeRun)
        assertTrue(store.history.size >= 2)
        val beforeClearing = store.history[store.history.size - 2]
        assertEquals(RunPhase.STOPPED, beforeClearing.activeRun?.phase)
        assertNull(store.history.last().activeRun)
    }

    // ---- cancellation during a READ tool: never becomes feedback -----------------------------

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancellationDuringReadToolNeverProducesFeedbackOrRecovery() = runTest {
        val tool = echoTool(kind = ToolKind.READ) { _, _ -> awaitCancellation() }
        val registry = ToolRegistry.build { add(tool) }
        val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "action-1")))
        val session =
            Session(
                SessionId("read-cancel-feedback"),
                SessionConfig(
                    adapter = adapter,
                    tools = registry,
                    instructions = "be nice",
                    policy = AllowAllPolicy,
                    store = InMemorySessionStore(),
                ),
            )

        val job = launch { session.send("hi") }
        advanceUntilIdle()
        job.cancelAndJoin()

        val snapshot = session.snapshots.value!!.state
        assertNull(snapshot.activeRun)
        val record = snapshot.completedActions.single { it.actionId.value == "action-1" }
        assertIs<ActionStatus.Cancelled>(record.status)
        assertTrue(snapshot.transcript.filterIsInstance<Message.ToolResult>().none { it.actionId.value == "action-1" })
        assertEquals(1, adapter.requests.size)
    }

    // ---- cancellation during a WRITE tool: recovery checkpoint, subsequent send blocked -------

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancellationDuringWriteToolLeavesRecoveryRequiredAndBlocksSend() = runTest {
        val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> awaitCancellation() }
        val registry = ToolRegistry.build { add(tool) }
        val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "action-1")))
        val session =
            Session(
                SessionId("write-cancel-resume"),
                SessionConfig(
                    adapter = adapter,
                    tools = registry,
                    instructions = "be nice",
                    policy = AllowAllPolicy,
                    store = InMemorySessionStore(),
                ),
            )

        val job = launch { session.send("hi") }
        advanceUntilIdle()
        job.cancelAndJoin()

        val snapshot = session.snapshots.value!!.state
        val run = snapshot.activeRun!!
        assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
        assertEquals("action-1", run.recoveryActionId?.value)
        assertIs<ActionStatus.Uncertain>(run.actions.single { it.actionId.value == "action-1" }.status)

        val result = session.send("again")
        val failed = assertIs<RunResult.Failed>(result)
        assertEquals(FailureCodes.INVALID_RESUME, failed.failure.code)
    }
}
