package es.wiyarmir.pizco.examples.dinner

import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.EpochClock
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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

class DinnerToolsRuntimeTest {
  private fun saveArgs(
    planId: String,
    base: Int,
    servings: Int,
    ids: List<String>,
  ): JsonObject = buildJsonObject {
    put("planId", planId)
    put("baseRevision", base)
    put("servings", servings)
    putJsonArray("recipeIds") { ids.forEach { add(JsonPrimitive(it)) } }
  }

  private fun session(
    adapter: ScriptedModelAdapter,
    service: DinnerService,
    policy: DinnerPolicy = DinnerPolicy(SaveMode.ALLOW),
    clock: EpochClock = EpochClock { 0L },
  ): Session =
    Session(
      SessionId("session-1"),
      SessionConfig(
        adapter = adapter,
        tools = DinnerTools.registry(service, clock),
        instructions = DinnerInstructions.SYSTEM,
        policy = policy,
        store = InMemorySessionStore(),
      ),
    )

  private fun lastToolResultIds(request: es.wiyarmir.pizco.model.ModelRequest): List<String> {
    val toolResult = request.messages.filterIsInstance<Message.ToolResult>().last()
    val success = assertIs<ToolOutcome.Success>(toolResult.outcome)
    val output = PizcoJson.decodeFromJsonElement<SearchRecipesOutput>(success.output)
    return output.recipes.map { it.id.value }
  }

  @Test
  fun searchThenSaveCommitsOnce() = runTest {
    val service = v1Service()
    val searchArgs = buildJsonObject {
      putJsonArray("tags") { add(JsonPrimitive(RecipeTags.VEGETARIAN)) }
      put("maxPrepMinutes", 29)
    }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(DinnerToolNames.SEARCH, searchArgs, id = "a1"),
          ScriptedStep.Dynamic { request ->
            val ids = lastToolResultIds(request)
            ScriptedModelAdapter.call(
              DinnerToolNames.SAVE_PLAN,
              saveArgs("week-1", 0, 2, ids),
              id = "a2",
            )
          },
          ScriptedModelAdapter.text("done"),
        )
      )
    val recorder = EventRecorder()
    val sess = session(adapter, service)

    val result = sess.send("plan dinner for the week", recorder)

    assertIs<RunResult.Completed>(result)
    assertEquals("done", result.text)
    val plan = service.repository.get("week-1")
    assertEquals(1, plan!!.revision)
    assertEquals(1, service.repository.ledger().size)
    val started = recorder.ofType<RunEvent.ActionStarted>()
    assertEquals(
      setOf(DinnerToolNames.SEARCH, DinnerToolNames.SAVE_PLAN),
      started.map { it.toolName }.toSet(),
    )
  }

  @Test
  fun quickQueryWithQuickTagThenSaveCommitsQuickRecipesOnce() = runTest {
    val service = v1Service()
    val quickTag = buildJsonObject { putJsonArray("tags") { add(JsonPrimitive(RecipeTags.QUICK)) } }
    val quickQuery = buildJsonObject {
      put("query", "quick")
      putJsonArray("tags") { add(JsonPrimitive(RecipeTags.QUICK)) }
    }
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(DinnerToolNames.SEARCH, quickQuery, id = "a1"),
          ScriptedModelAdapter.call(DinnerToolNames.SEARCH, quickTag, id = "a2"),
          ScriptedStep.Dynamic { request ->
            ScriptedModelAdapter.call(
              DinnerToolNames.SAVE_PLAN,
              saveArgs("week-1", 0, 2, lastToolResultIds(request).take(3)),
              id = "a3",
            )
          },
          ScriptedModelAdapter.text("done"),
        )
      )
    val recorder = EventRecorder()
    val sess = session(adapter, service)

    val result = sess.send("three quick dinners for two", recorder)

    assertIs<RunResult.Completed>(result)
    val toolResults = sess.snapshots.value!!.state.transcript.filterIsInstance<Message.ToolResult>()
    val empty =
      assertIs<ToolOutcome.Success>(toolResults.first { it.actionId.value == "a1" }.outcome)
    assertEquals(
      """{"recipes":[]}""",
      PizcoJson.encodeToString(JsonObject.serializer(), empty.output.jsonObject),
      "the text query searches no tag, and no hint is added",
    )
    val plan = assertNotNull(service.repository.get("week-1"))
    assertEquals(3, plan.recipeIds.size)
    for (id in plan.recipeIds) {
      assertTrue(RecipeTags.QUICK in assertNotNull(service.recipe(id)).tags, "${id.value} is quick")
    }
    assertEquals(1, service.repository.ledger().size)
    val started = recorder.ofType<RunEvent.ActionStarted>().groupingBy { it.toolName }.eachCount()
    assertEquals(mapOf(DinnerToolNames.SEARCH to 2, DinnerToolNames.SAVE_PLAN to 1), started)
  }

  @Test
  fun unknownRecipeIsRejectedBeforeDispatch() = runTest {
    val service = v1Service()
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(
            DinnerToolNames.SAVE_PLAN,
            saveArgs("week-1", 0, 2, listOf("recipe-nope")),
            id = "a1",
          ),
          ScriptedModelAdapter.call(
            DinnerToolNames.SAVE_PLAN,
            saveArgs("week-1", 0, 2, vegQuick.map { it.value }),
            id = "a2",
          ),
          ScriptedModelAdapter.text("done"),
        )
      )
    val recorder = EventRecorder()
    val sess = session(adapter, service)

    val result = sess.send("save a plan", recorder)

    assertIs<RunResult.Completed>(result)
    val toolResults = sess.snapshots.value!!.state.transcript.filterIsInstance<Message.ToolResult>()
    val rejected = toolResults.first { it.actionId.value == "a1" }
    val failure = assertIs<ToolOutcome.Failure>(rejected.outcome)
    assertEquals(ErrorCodes.INVALID_ARGUMENTS, failure.code)
    assertTrue(failure.message.contains("unknown recipe id: recipe-nope"))
    assertTrue(recorder.ofType<RunEvent.ActionStarted>().none { it.actionId.value == "a1" })
    val second = toolResults.first { it.actionId.value == "a2" }
    assertIs<ToolOutcome.Success>(second.outcome)
    // a1 never dispatched, so the only ledger entry comes from the successful second save.
    assertEquals(1, service.repository.ledger().size)
  }

  @Test
  fun staleRevisionIsConflictFromExecute() = runTest {
    val service = v1Service(seed = listOf(Plan("week-1", 2, vegQuick, revision = 2)))
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(
            DinnerToolNames.SAVE_PLAN,
            saveArgs("week-1", 0, 2, vegQuick.map { it.value }),
            id = "a1",
          ),
          ScriptedModelAdapter.call(
            DinnerToolNames.GET_PLAN,
            buildJsonObject { put("planId", "week-1") },
            id = "a2",
          ),
          ScriptedModelAdapter.call(
            DinnerToolNames.SAVE_PLAN,
            saveArgs("week-1", 2, 2, vegQuick.map { it.value }),
            id = "a3",
          ),
          ScriptedModelAdapter.text("done"),
        )
      )
    val recorder = EventRecorder()
    val sess = session(adapter, service)

    val result = sess.send("update the plan", recorder)

    assertIs<RunResult.Completed>(result)
    val toolResults = sess.snapshots.value!!.state.transcript.filterIsInstance<Message.ToolResult>()
    val firstFailure =
      assertIs<ToolOutcome.Failure>(toolResults.first { it.actionId.value == "a1" }.outcome)
    assertEquals(DinnerErrorCodes.REVISION_CONFLICT, firstFailure.code)
    assertTrue(
      recorder.ofType<RunEvent.ActionStarted>().any {
        it.actionId.value == "a1" && it.toolName == DinnerToolNames.SAVE_PLAN
      }
    )
    // a1's conflict never committed: the ledger holds only the later successful save (a3).
    assertEquals(1, service.repository.ledger().size)
    val finalOutcome =
      assertIs<ToolOutcome.Success>(toolResults.first { it.actionId.value == "a3" }.outcome)
    val saved = PizcoJson.decodeFromJsonElement<SavedPlan>(finalOutcome.output)
    assertEquals(3, saved.revision)
    assertEquals(3, service.repository.get("week-1")!!.revision)
  }

  @Test
  fun confirmThenApproveCommits() = runTest {
    val service = v1Service()
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(
            DinnerToolNames.SAVE_PLAN,
            saveArgs("week-1", 0, 2, vegQuick.map { it.value }),
            id = "a1",
          ),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = session(adapter, service, policy = DinnerPolicy(SaveMode.CONFIRM))

    val awaiting = assertIs<RunResult.AwaitingConfirmation>(sess.send("save the plan"))
    assertEquals(0, service.repository.ledger().size)

    val result = sess.resume(ConfirmationDecision.Approve(awaiting.pending.actionKey))

    assertIs<RunResult.Completed>(result)
    assertEquals(1, service.repository.ledger().size)
    assertEquals(1, service.repository.get("week-1")!!.revision)
  }

  @Test
  fun confirmThenRejectNeverCommits() = runTest {
    val service = v1Service()
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(
            DinnerToolNames.SAVE_PLAN,
            saveArgs("week-1", 0, 2, vegQuick.map { it.value }),
            id = "a1",
          ),
          ScriptedModelAdapter.text("ok, skipping"),
        )
      )
    val sess = session(adapter, service, policy = DinnerPolicy(SaveMode.CONFIRM))

    val awaiting = assertIs<RunResult.AwaitingConfirmation>(sess.send("save the plan"))
    val result = sess.resume(ConfirmationDecision.Reject(awaiting.pending.actionKey, "no thanks"))

    assertIs<RunResult.Completed>(result)
    assertEquals("ok, skipping", result.text)
    val toolResult =
      sess.snapshots.value!!.state.transcript.filterIsInstance<Message.ToolResult>().single()
    val failure = assertIs<ToolOutcome.Failure>(toolResult.outcome)
    assertEquals(ErrorCodes.DENIED_BY_USER, failure.code)
    assertEquals(0, service.repository.ledger().size)
  }

  @Test
  fun denyHidesSaveTool() = runTest {
    val service = v1Service()
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(
            DinnerToolNames.SAVE_PLAN,
            saveArgs("week-1", 0, 2, vegQuick.map { it.value }),
            id = "a1",
          ),
          ScriptedModelAdapter.text("done"),
        )
      )
    val sess = session(adapter, service, policy = DinnerPolicy(SaveMode.DENY))

    val result = sess.send("save the plan")

    assertIs<RunResult.Completed>(result)
    val firstRequestTools = adapter.requests.first().tools.map { it.name }.toSet()
    assertEquals(DinnerToolNames.ALL - DinnerToolNames.SAVE_PLAN, firstRequestTools)
    val toolResult =
      sess.snapshots.value!!.state.transcript.filterIsInstance<Message.ToolResult>().single()
    val failure = assertIs<ToolOutcome.Failure>(toolResult.outcome)
    assertEquals(ErrorCodes.TOOL_NOT_AVAILABLE, failure.code)
    assertEquals(0, service.repository.ledger().size)
  }

  @Test
  fun duplicateSaveIsDedupedWithOneLedgerEntry() = runTest {
    val service = v1Service()
    val args = saveArgs("week-1", 0, 2, vegQuick.map { it.value })
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, args, id = "a1"),
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, args, id = "a2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val recorder = EventRecorder()
    val sess = session(adapter, service)

    val result = sess.send("save it twice", recorder)

    assertIs<RunResult.Completed>(result)
    assertEquals(1, recorder.ofType<RunEvent.ActionStarted>().size)
    assertEquals(1, recorder.ofType<RunEvent.ActionDeduplicated>().size)
    assertEquals(1, service.repository.ledger().size)
    assertEquals(1, service.repository.get("week-1")!!.revision)
  }
}
