package es.wiyarmir.pizco.example.remote

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.examples.dinner.DinnerService
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.InMemoryPlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import es.wiyarmir.pizco.examples.dinner.SaveOperation
import es.wiyarmir.pizco.examples.dinner.SavedPlan
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * The scripted dinner cases, written once and run by both test source sets: the instrumented
 * [RemoteDinnerTest] on the api34 managed device, and the JVM [RemoteDinnerUnitTest] for the first
 * case (R-473, pre-flight F-18b). They make the same assertions as `examples/jvm`'s
 * `DinnerScriptedTest`.
 */
object RemoteDinnerScenarios {
  const val PLAN_ID = "plan-1"
  const val REPLY = "Saved plan-1: two quick vegetarian dinners for two."

  val searchArguments: JsonObject = buildJsonObject {
    putJsonArray("tags") { add(JsonPrimitive(RecipeTags.VEGETARIAN)) }
    put("maxPrepMinutes", 29)
  }

  /** The first two recipes the search above returns from the shipped catalogue. */
  val recipeIds: List<String> =
    DinnerService(RecipeCatalogues.V1, InMemoryPlanRepository())
      .search(tags = setOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29)
      .take(2)
      .map { it.id.value }

  val saveArguments: JsonObject = buildJsonObject {
    put("planId", PLAN_ID)
    put("baseRevision", 0)
    put("servings", 2)
    putJsonArray("recipeIds") { recipeIds.forEach { add(JsonPrimitive(it)) } }
  }

  /** Search, save, reply: one plan, one ledger entry, each tool executed once, three requests. */
  suspend fun savesOnePlanThroughTheScriptedModel() {
    val repository = InMemoryPlanRepository()
    val counting = CountingDecorator()
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call(DinnerToolNames.SEARCH, searchArguments, "a1"),
          ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArguments, "a2"),
          ScriptedModelAdapter.text(REPLY),
        )
      )

    val result =
      RemoteDinner.session(adapter, DinnerService(RecipeCatalogues.V1, repository), counting)
        .send(RemoteDinner.USER_MESSAGE)

    assertIs<RunResult.Completed>(result)
    assertEquals(PLAN_ID, repository.list().single().planId)
    val committed = repository.ledger().single()
    assertEquals(SaveOperation.operationId(PLAN_ID, 1), committed.operationId)
    assertEquals(
      mapOf(DinnerToolNames.SEARCH to 1, DinnerToolNames.SAVE_PLAN to 1),
      counting.counts,
    )
    assertEquals(3, adapter.requests.size)
  }

  /**
   * The model repeats the identical save in a later turn. Core's write deduplication is off (R-473,
   * pre-flight F-6), so the tool runs twice and the repository's own replay is what keeps the
   * ledger at one entry: the second call gets the first call's [SavedPlan] back.
   */
  suspend fun aReplayedSaveWritesOnce() {
    val repository = InMemoryPlanRepository()
    val counting = CountingDecorator()
    val steps =
      listOf(
        ScriptedModelAdapter.call(DinnerToolNames.SEARCH, searchArguments, "a1"),
        ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArguments, "a2"),
        ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, saveArguments, "a3"),
        ScriptedModelAdapter.text(REPLY),
      )
    val adapter = ScriptedModelAdapter(steps)

    val result =
      RemoteDinner.session(
          adapter,
          DinnerService(RecipeCatalogues.V1, repository),
          counting,
          deduplicateWrites = false,
        )
        .send(RemoteDinner.USER_MESSAGE)

    assertIs<RunResult.Completed>(result)
    assertEquals(1, repository.ledger().size)
    assertEquals(2, counting.counts[DinnerToolNames.SAVE_PLAN])
    // One model request per scripted step: every step was consumed, none beyond.
    assertEquals(steps.size, adapter.requests.size)
    val saves =
      adapter.requests
        .last()
        .messages
        .filterIsInstance<Message.ToolResult>()
        .filter { it.toolName == DinnerToolNames.SAVE_PLAN }
        .map {
          PizcoJson.decodeFromJsonElement<SavedPlan>(
            assertIs<ToolOutcome.Success>(it.outcome).output
          )
        }
    assertEquals(2, saves.size)
    assertEquals(SavedPlan(PLAN_ID, 1, recipeIds.size), saves[0])
    assertEquals(saves[0], saves[1])
  }
}
