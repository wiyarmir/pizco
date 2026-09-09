package es.wiyarmir.pizco.evaluation

import arrow.core.raise.either
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.echoArgs
import es.wiyarmir.pizco.testing.echoTool
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class ScenarioFaultStoreTest {
  private fun adapter() =
    ScriptedModelAdapter(
      listOf(
        ScriptedModelAdapter.call("echo", echoArgs("hi"), id = "a1"),
        ScriptedModelAdapter.text("done"),
      )
    )

  private fun session(id: String, store: SessionStore): Session =
    Session(
      SessionId(id),
      SessionConfig(
        adapter = adapter(),
        tools = ToolRegistry.build { add(echoTool(kind = ToolKind.WRITE)) },
        instructions = "test",
        store = store,
      ),
    )

  private suspend fun load(store: SessionStore, id: String): SessionState? = either {
    store.load(SessionId(id))
  }
    .getOrNull()
    ?.value

  @Test
  fun loseResultPersistRaisesBeforeWrite() = runTest {
    val delegate = InMemorySessionStore()
    val store = ScenarioFaultStore(listOf(Fault(FaultKind.lose_result_persist, "echo")), delegate)

    val result = session("fault-1", store).send("go")

    val failed = assertIs<RunResult.Failed>(result)
    assertEquals(FailureCodes.STORE_ERROR, failed.failure.code)
    assertEquals(1, store.fired.size)
    val state = load(delegate, "fault-1")!!
    assertEquals(RunPhase.EXECUTING, state.activeRun!!.phase)
    assertEquals(ActionStatus.Started, state.activeRun!!.actions.single().status)
  }

  @Test
  fun losePersistenceAckRaisesAfterWrite() = runTest {
    val delegate = InMemorySessionStore()
    val store = ScenarioFaultStore(listOf(Fault(FaultKind.lose_persistence_ack, "echo")), delegate)

    val result = session("fault-2", store).send("go")

    val failed = assertIs<RunResult.Failed>(result)
    assertEquals(FailureCodes.STORE_ERROR, failed.failure.code)
    assertEquals(1, store.fired.size)
    val state = load(delegate, "fault-2")!!
    assertIs<ActionStatus.Completed>(state.activeRun!!.actions.single().status)
  }

  @Test
  fun faultFiresOnce() = runTest {
    val delegate = InMemorySessionStore()
    val store = ScenarioFaultStore(listOf(Fault(FaultKind.lose_result_persist, "echo")), delegate)

    assertIs<RunResult.Failed>(session("fires-1", store).send("go"))
    val second = session("fires-2", store).send("go")

    assertIs<RunResult.Completed>(second)
    assertEquals(1, store.fired.size)
    assertEquals(FaultKind.lose_result_persist, store.fired.single().kind)
    val state = load(delegate, "fires-2")!!
    assertNull(state.activeRun)
    assertTrue(state.completedActions.any { it.status is ActionStatus.Completed })
  }
}
