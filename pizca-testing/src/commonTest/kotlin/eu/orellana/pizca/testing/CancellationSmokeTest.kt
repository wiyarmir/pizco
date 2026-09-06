package eu.orellana.pizca.testing

import eu.orellana.pizca.SessionId
import eu.orellana.pizca.policy.AllowAllPolicy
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

class CancellationSmokeTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancellationDuringWriteToolLeavesRecoveryRequiredCheckpoint() =
        runTest {
            val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> awaitCancellation() }
            val registry = ToolRegistry.build { add(tool) }
            val store = InMemorySessionStore()
            val sessionId = SessionId("write-cancel")
            val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "action-1")))
            val session =
                Session(
                    sessionId,
                    SessionConfig(adapter = adapter, tools = registry, instructions = "be nice", policy = AllowAllPolicy, store = store),
                )

            val job = launch { session.send("hello") }
            advanceUntilIdle()
            job.cancelAndJoin()

            val persisted = store.load(sessionId)!!.value
            val run = persisted.activeRun
            assertEquals(RunPhase.RECOVERY_REQUIRED, run?.phase)
            assertEquals(run?.recoveryActionId?.value, "action-1")
            val record = run?.actions?.single { it.actionId.value == "action-1" }
            assertIs<ActionStatus.Uncertain>(record?.status)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancellationDuringReadToolStopsTheRunWithACancelledRecord() =
        runTest {
            val tool = echoTool(kind = ToolKind.READ) { _, _ -> awaitCancellation() }
            val registry = ToolRegistry.build { add(tool) }
            val store = InMemorySessionStore()
            val sessionId = SessionId("read-cancel")
            val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "action-1")))
            val session =
                Session(
                    sessionId,
                    SessionConfig(adapter = adapter, tools = registry, instructions = "be nice", policy = AllowAllPolicy, store = store),
                )

            val job = launch { session.send("hello") }
            advanceUntilIdle()
            job.cancelAndJoin()

            val persisted = store.load(sessionId)!!.value
            assertNull(persisted.activeRun)
            val record = persisted.completedActions.single { it.actionId.value == "action-1" }
            assertIs<ActionStatus.Cancelled>(record.status)
        }
}
