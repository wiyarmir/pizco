package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.evaluation.drivers.saveArgs
import es.wiyarmir.pizco.evaluation.drivers.searchArgs
import es.wiyarmir.pizco.examples.dinner.DinnerInstructions
import es.wiyarmir.pizco.examples.dinner.DinnerPolicy
import es.wiyarmir.pizco.examples.dinner.DinnerService
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.DinnerTools
import es.wiyarmir.pizco.examples.dinner.InMemoryPlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import es.wiyarmir.pizco.examples.dinner.SaveMode
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.testing.EventRecorder
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class StateDependentPolicyTest {

  private val ids = listOf("veg-caprese-salad", "veg-lentil-soup")
  private val search = searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29)

  private fun save(base: Int = 0, servings: Int = 2) =
    saveArgs("week-1", base = base, servings = servings, ids = ids)

  private class Fixture(servingsStated: Boolean, private val saveMode: SaveMode) {
    val gate = SaveGate(servingsStated)
    val repository = InMemoryPlanRepository()
    val service = DinnerService(RecipeCatalogues.V1, repository)
    val events = EventRecorder()

    fun session(adapter: ScriptedModelAdapter): Session =
      Session(
        SessionId("state-dependent"),
        SessionConfig(
          adapter = adapter,
          tools = DinnerTools.registry(service, EpochClock { 0L }),
          instructions = DinnerInstructions.SYSTEM,
          policy = StateDependentDinnerPolicy(DinnerPolicy(saveMode), gate),
          store = InMemorySessionStore(),
        ),
      )

    val sink = CompositeSink(listOf(events, gate))
  }

  private fun toolsOf(adapter: ScriptedModelAdapter, index: Int): Set<String> =
    adapter.requests[index].tools.map { it.name }.toSet()

  private fun failureCodes(session: Session): List<String> =
    session.snapshots.value!!.state.transcript.filterIsInstance<Message.ToolResult>().mapNotNull {
      (it.outcome as? ToolOutcome.Failure)?.code
    }

  @Test
  fun saveToolIsHiddenUntilCandidatesAreResolved() = runTest {
    val fixture = Fixture(servingsStated = true, saveMode = SaveMode.ALLOW)
    val evidence = mutableListOf<Map<String, Boolean>>()
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, save(), id = "a1"),
          ScriptedStep.Dynamic {
            evidence += fixture.gate.evidence()
            ScriptedModelAdapter.call(DinnerToolNames.SEARCH, search, id = "a2")
          },
          ScriptedStep.Dynamic {
            evidence += fixture.gate.evidence()
            ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, save(), id = "a3")
          },
          ScriptedModelAdapter.text("Saved."),
        )
      )
    val session = fixture.session(adapter)

    val result = session.send("Plan two vegetarian dinners for two.", fixture.sink)

    assertIs<RunResult.Completed>(result)
    // Turn 1: no evidence at all, so save_plan is not offered and the call is rejected.
    assertFalse(DinnerToolNames.SAVE_PLAN in toolsOf(adapter, 0))
    assertEquals(listOf(ErrorCodes.TOOL_NOT_AVAILABLE), failureCodes(session))
    val rejected = fixture.events.ofType<RunEvent.ActionRejected>().single()
    assertEquals(ErrorCodes.TOOL_NOT_AVAILABLE, rejected.code)
    assertEquals(DinnerToolNames.SAVE_PLAN, rejected.toolName)
    assertEquals(
      mapOf(
        "candidatesResolved" to false,
        "servingsStated" to true,
        "servingsFromClarification" to false,
        "decodeFailure" to false,
      ),
      evidence[0],
    )
    // Turn 3, after a search with results: the gate opens and the save commits.
    assertEquals(
      mapOf(
        "candidatesResolved" to true,
        "servingsStated" to true,
        "servingsFromClarification" to false,
        "decodeFailure" to false,
      ),
      evidence[1],
    )
    assertTrue(DinnerToolNames.SAVE_PLAN in toolsOf(adapter, 2))
    assertTrue(fixture.gate.saveAppropriate())
    assertEquals(1, fixture.repository.ledger().size)
  }

  @Test
  fun saveToolStaysHiddenUntilServingsAreKnown() = runTest {
    val fixture = Fixture(servingsStated = false, saveMode = SaveMode.ALLOW)
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(DinnerToolNames.SEARCH, search, id = "a1"),
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, save(servings = 4), id = "a2"),
          ScriptedModelAdapter.text("How many people should each dinner serve?"),
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, save(servings = 4), id = "a3"),
          ScriptedModelAdapter.text("Saved for four."),
        )
      )
    val session = fixture.session(adapter)

    val first = session.send("Plan two vegetarian dinners.", fixture.sink)

    assertIs<RunResult.Completed>(first)
    // Candidates are resolved but servings are not, so the save is still not offered.
    assertTrue(fixture.gate.candidatesResolved)
    assertFalse(fixture.gate.servingsKnown)
    assertFalse(fixture.gate.saveAppropriate())
    assertFalse(DinnerToolNames.SAVE_PLAN in toolsOf(adapter, 1))
    assertEquals(listOf(ErrorCodes.TOOL_NOT_AVAILABLE), failureCodes(session))
    assertEquals(0, fixture.repository.ledger().size)

    // What the runner does once a `servings` clarification has been answered.
    fixture.gate.clarificationAnswered("servings")

    val second = session.send("Four.", fixture.sink)

    assertIs<RunResult.Completed>(second)
    assertTrue(DinnerToolNames.SAVE_PLAN in toolsOf(adapter, 3))
    assertEquals(
      mapOf(
        "candidatesResolved" to true,
        "servingsStated" to false,
        "servingsFromClarification" to true,
        "decodeFailure" to false,
      ),
      fixture.gate.evidence(),
    )
    assertEquals(1, fixture.repository.ledger().size)
    assertEquals(4, fixture.repository.ledger().single().servings)
  }

  @Test
  fun decideStillDelegatesSoConfirmationPauses() = runTest {
    val fixture = Fixture(servingsStated = true, saveMode = SaveMode.CONFIRM)
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(DinnerToolNames.SEARCH, search, id = "a1"),
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, save(), id = "a2"),
          ScriptedModelAdapter.text("Saved."),
        )
      )
    val session = fixture.session(adapter)

    val paused = session.send("Plan two vegetarian dinners for two.", fixture.sink)

    val awaiting = assertIs<RunResult.AwaitingConfirmation>(paused)
    assertEquals(0, fixture.repository.ledger().size)

    val resumed =
      session.resume(ConfirmationDecision.Approve(awaiting.pending.actionKey), fixture.sink)

    assertIs<RunResult.Completed>(resumed)
    assertEquals(1, fixture.repository.ledger().size)
  }
}
