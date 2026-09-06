package es.wiyarmir.pizca.testing

import es.wiyarmir.pizca.SessionId
import es.wiyarmir.pizca.policy.AllowAllPolicy
import es.wiyarmir.pizca.policy.ExecutionPolicy
import es.wiyarmir.pizca.policy.PolicyContext
import es.wiyarmir.pizca.policy.PolicyDecision
import es.wiyarmir.pizca.policy.ValidatedAction
import es.wiyarmir.pizca.runtime.ConfirmationDecision
import es.wiyarmir.pizca.runtime.EventSink
import es.wiyarmir.pizca.runtime.FailureCodes
import es.wiyarmir.pizca.runtime.RecoveryResolution
import es.wiyarmir.pizca.model.FinishReason
import es.wiyarmir.pizca.model.ModelResponse
import es.wiyarmir.pizca.runtime.RunEvent
import es.wiyarmir.pizca.runtime.RunResult
import es.wiyarmir.pizca.runtime.Session
import es.wiyarmir.pizca.runtime.SessionConfig
import es.wiyarmir.pizca.session.ContextSelector
import es.wiyarmir.pizca.session.InMemorySessionStore
import es.wiyarmir.pizca.session.RunPhase
import es.wiyarmir.pizca.tool.ToolKind
import es.wiyarmir.pizca.tool.ToolRegistry
import arrow.core.raise.context.raise
import arrow.core.raise.either
import es.wiyarmir.pizca.tool.ToolFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject

/**
 * An unexpected exception from a host-supplied callback (`ExecutionPolicy`, `EventSink`,
 * `ContextSelector`) must never escape [Session.send] as an uncaught exception: it is caught and
 * reported as `RunResult.Failed(FailureCodes.HOST_ERROR, ...)`, the run is folded out of
 * `activeRun`, and the session remains usable for a subsequent call.
 */
class HostFailureTest {

    @Test
    fun policyDecideThrowingBecomesHostErrorWithoutInvokingTheTool() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val throwingPolicy =
            object : ExecutionPolicy {
                override suspend fun decide(action: ValidatedAction, context: PolicyContext): PolicyDecision =
                    throw IllegalStateException("policy exploded")
            }
        val adapter =
            ScriptedModelAdapter(
                listOf(
                    ScriptedModelAdapter.call("echo", echoArgs("x")),
                    ScriptedModelAdapter.text("recovered"),
                ),
            )
        val sessionId = SessionId("host-error-policy")
        val store = InMemorySessionStore()
        val session =
            Session(
                sessionId,
                SessionConfig(
                    adapter = adapter,
                    tools = registry,
                    instructions = "be nice",
                    policy = throwingPolicy,
                    store = store,
                ),
            )

        val result = session.send("hi")

        val failed = assertIs<RunResult.Failed>(result)
        assertEquals(FailureCodes.HOST_ERROR, failed.failure.code)
        assertEquals(0, tool.invocationCount)
        assertNull(either { store.load(sessionId) }.getOrNull()!!.value.activeRun)

        // The session remains usable: a second send that never reaches the throwing policy path completes.
        val second = session.send("again")
        assertIs<RunResult.Completed>(second)
        assertEquals("recovered", second.text)
    }

    @Test
    fun eventSinkThrowingOnTurnStartedBecomesHostErrorWithNoUncaughtException() = runTest {
        val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("hi")))
        val throwingSink =
            object : EventSink {
                override suspend fun emit(event: RunEvent) {
                    if (event is RunEvent.TurnStarted) throw IllegalStateException("sink exploded")
                }
            }
        val sessionId = SessionId("host-error-sink")
        val store = InMemorySessionStore()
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

        val result = session.send("hi", throwingSink)

        val failed = assertIs<RunResult.Failed>(result)
        assertEquals(FailureCodes.HOST_ERROR, failed.failure.code)
        assertNull(either { store.load(sessionId) }.getOrNull()!!.value.activeRun)
    }

    @Test
    fun contextSelectorThrowingBecomesHostError() = runTest {
        val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("hi")))
        val throwingSelector =
            ContextSelector { _, _ -> throw IllegalStateException("selector exploded") }
        val sessionId = SessionId("host-error-selector")
        val store = InMemorySessionStore()
        val session =
            Session(
                sessionId,
                SessionConfig(
                    adapter = adapter,
                    tools = ToolRegistry.build {},
                    instructions = "be nice",
                    policy = AllowAllPolicy,
                    store = store,
                    contextSelector = throwingSelector,
                ),
            )

        val result = session.send("hi")

        val failed = assertIs<RunResult.Failed>(result)
        assertEquals(FailureCodes.HOST_ERROR, failed.failure.code)
        assertNull(either { store.load(sessionId) }.getOrNull()!!.value.activeRun)
    }

    // ---- a sink that throws on a text delta must not be mislabelled as a model failure --------

    @Test
    fun sinkThrowingOnTextDeltaYieldsHostError() = runTest {
        val adapter =
            ScriptedModelAdapter(
                listOf(ScriptedStep.Respond(ModelResponse("hi", finishReason = FinishReason.STOP), deltas = listOf("h", "i"))),
            )
        val throwingSink =
            object : EventSink {
                override suspend fun emit(event: RunEvent) {
                    if (event is RunEvent.TextDelta) throw IllegalStateException("sink exploded on delta")
                }
            }
        val sessionId = SessionId("host-error-text-delta")
        val store = InMemorySessionStore()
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

        val result = session.send("hi", throwingSink)

        val failed = assertIs<RunResult.Failed>(result)
        assertEquals(FailureCodes.HOST_ERROR, failed.failure.code)
        assertNull(either { store.load(sessionId) }.getOrNull()!!.value.activeRun)
    }

    // ---- a sink that only throws on RunFinished must not destroy an already-persisted pause ---

    @Test
    fun sinkThrowingOnRunFinishedPreservesAnAwaitingConfirmationPauseAndResumeStillWorks() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val confirmingPolicy =
            object : ExecutionPolicy {
                override suspend fun decide(action: ValidatedAction, context: PolicyContext): PolicyDecision =
                    PolicyDecision.RequireConfirmation("confirm?")
            }
        val throwingOnFinishedSink =
            object : EventSink {
                override suspend fun emit(event: RunEvent) {
                    if (event is RunEvent.RunFinished) throw IllegalStateException("sink exploded on finish")
                }
            }
        val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"), ScriptedModelAdapter.text("done")))
        val sessionId = SessionId("host-error-preserves-confirmation")
        val store = InMemorySessionStore()
        val session =
            Session(
                sessionId,
                SessionConfig(
                    adapter = adapter,
                    tools = registry,
                    instructions = "be nice",
                    policy = confirmingPolicy,
                    store = store,
                ),
            )

        val result = session.send("hi", throwingOnFinishedSink)

        val failed = assertIs<RunResult.Failed>(result)
        assertEquals(FailureCodes.HOST_ERROR, failed.failure.code)

        val persisted = either { store.load(sessionId) }.getOrNull()!!.value
        val run = persisted.activeRun
        assertEquals(RunPhase.AWAITING_CONFIRMATION, run?.phase)
        assertEquals("a1", run?.pendingConfirmation?.actionId?.value)

        val resumed = session.resume(ConfirmationDecision.Approve)
        assertIs<RunResult.Completed>(resumed)
        assertEquals(1, tool.invocationCount)
    }

    @Test
    fun sinkThrowingOnRunFinishedPreservesRecoveryRequiredAndRecoverStillWorks() = runTest {
        val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> raise(ToolFailure.Uncertain("network timeout")) }
        val registry = ToolRegistry.build { add(tool) }
        val throwingOnFinishedSink =
            object : EventSink {
                override suspend fun emit(event: RunEvent) {
                    if (event is RunEvent.RunFinished) throw IllegalStateException("sink exploded on finish")
                }
            }
        val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"), ScriptedModelAdapter.text("done")))
        val sessionId = SessionId("host-error-preserves-recovery")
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
                ),
            )

        val result = session.send("hi", throwingOnFinishedSink)

        val failed = assertIs<RunResult.Failed>(result)
        assertEquals(FailureCodes.HOST_ERROR, failed.failure.code)

        val persisted = either { store.load(sessionId) }.getOrNull()!!.value
        val run = persisted.activeRun
        assertEquals(RunPhase.RECOVERY_REQUIRED, run?.phase)
        assertEquals("w1", run?.recoveryActionId?.value)

        val recovered = session.recover(RecoveryResolution.Succeeded(buildJsonObject {}))
        assertIs<RunResult.Completed>(recovered)
    }
}
