package eu.orellana.pizca.testing

import eu.orellana.pizca.SessionId
import eu.orellana.pizca.policy.AllowAllPolicy
import eu.orellana.pizca.policy.ExecutionPolicy
import eu.orellana.pizca.policy.PolicyContext
import eu.orellana.pizca.policy.PolicyDecision
import eu.orellana.pizca.policy.ValidatedAction
import eu.orellana.pizca.runtime.EventSink
import eu.orellana.pizca.runtime.FailureCodes
import eu.orellana.pizca.runtime.RunEvent
import eu.orellana.pizca.runtime.RunResult
import eu.orellana.pizca.runtime.Session
import eu.orellana.pizca.runtime.SessionConfig
import eu.orellana.pizca.session.ContextSelector
import eu.orellana.pizca.session.InMemorySessionStore
import eu.orellana.pizca.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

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
        assertNull(store.load(sessionId)!!.value.activeRun)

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
        assertNull(store.load(sessionId)!!.value.activeRun)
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
        assertNull(store.load(sessionId)!!.value.activeRun)
    }
}
