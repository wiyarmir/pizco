package es.wiyarmir.pizco.examples.dinner

import arrow.core.getOrElse
import arrow.core.raise.either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.BudgetSnapshot
import es.wiyarmir.pizco.tool.DecodeFailure
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

public fun v1Service(seed: List<Plan> = emptyList()): DinnerService =
  DinnerService(RecipeCatalogues.V1, InMemoryPlanRepository(seed))

public val vegQuick: List<RecipeId> =
  RecipeCatalogues.V1.recipes
    .filter { it.available && RecipeTags.VEGETARIAN in it.tags && it.prepMinutes < 30 }
    .take(3)
    .map { it.id }

public fun op(
  planId: String = "week-1",
  base: Int = 0,
  servings: Int = 2,
  ids: List<RecipeId> = vegQuick,
): SaveOperation = SaveOperation(planId, base, servings, ids)

/** The encoded `search_recipes` output a model receives under [contract], via the registry. */
public class SearchCall(public val json: JsonObject) {
  public val text: String
    get() = PizcoJson.encodeToString(JsonObject.serializer(), json)

  public val ids: List<String>
    get() =
      json.getValue("recipes").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }

  public val matchesWithoutQuery: Int?
    get() = json["matchesWithoutQuery"]?.jsonPrimitive?.int

  public val queryMatchedNothing: Boolean?
    get() = json["queryMatchedNothing"]?.jsonPrimitive?.boolean
}

public suspend fun searchWith(
  contract: SearchContract,
  query: String? = null,
  tags: List<String>? = null,
  maxPrepMinutes: Int? = null,
  limit: Int? = null,
): SearchCall {
  val tool =
    DinnerTools.registry(v1Service(), EpochClock { 0L }, contract = contract)
      .get(DinnerToolNames.SEARCH) ?: error("${contract.id} registers no ${DinnerToolNames.SEARCH}")
  val arguments = buildJsonObject {
    query?.let { put("query", it) }
    tags?.let { values -> putJsonArray("tags") { values.forEach { add(JsonPrimitive(it)) } } }
    maxPrepMinutes?.let { put("maxPrepMinutes", it) }
    limit?.let { put("limit", it) }
  }
  check(tool.validateSchema(arguments).isEmpty()) { "schema rejected $arguments" }
  val decoded =
    either<DecodeFailure, Any?> { tool.decode(arguments) }
      .getOrElse { error("${contract.id} could not decode $arguments: $it") }
  val context =
    ToolContext(
      SessionId("s"),
      RunId("r"),
      ActionId("a"),
      "search_recipes@1:test",
      BudgetSnapshot(remainingTurns = 8, remainingToolCalls = 8, remainingWall = 60.seconds),
    )
  val output =
    either<ToolFailure, JsonElement> { tool.execute(decoded, context) }
      .getOrElse { error("${contract.id} search failed for $arguments: $it") }
  return SearchCall(output.jsonObject)
}

/** The advertised tool description and the four parameter descriptions, in that order. */
public fun advertisedDescriptions(contract: SearchContract): List<String?> {
  val spec =
    DinnerTools.registry(v1Service(), EpochClock { 0L }, contract = contract)
      .specs(setOf(DinnerToolNames.SEARCH))
      .single()
  return listOf(spec.description) +
    listOf("query", "tags", "maxPrepMinutes", "limit").map {
      spec.inputSchema.properties.getValue(it).description
    }
}

public fun advertisedVersion(contract: SearchContract): Int =
  DinnerTools.registry(v1Service(), EpochClock { 0L }, contract = contract)
    .specs(setOf(DinnerToolNames.SEARCH))
    .single()
    .version

/** The advertised input schema as `PizcoJson`, with every `description` key removed. */
public fun strippedInputSchema(contract: SearchContract): String {
  val spec =
    DinnerTools.registry(v1Service(), EpochClock { 0L }, contract = contract)
      .specs(setOf(DinnerToolNames.SEARCH))
      .single()
  val encoded = PizcoJson.encodeToJsonElement(Schema.Obj.serializer(), spec.inputSchema)
  return PizcoJson.encodeToString(JsonElement.serializer(), stripDescriptions(encoded))
}

private fun stripDescriptions(element: JsonElement): JsonElement =
  when (element) {
    is JsonObject ->
      JsonObject(
        element.filterKeys { it != "description" }.mapValues { stripDescriptions(it.value) }
      )
    is JsonArray -> JsonArray(element.map { stripDescriptions(it) })
    else -> element
  }
