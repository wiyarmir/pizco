package es.wiyarmir.pizco.examples.dinner

import arrow.core.raise.either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.RetryHint
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.policy.PolicyContext
import es.wiyarmir.pizco.policy.PolicyDecision
import es.wiyarmir.pizco.policy.ValidatedAction
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.schema.SchemaValidator
import es.wiyarmir.pizco.tool.BudgetSnapshot
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ValidationResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

class DinnerToolContractTest {
  private val service = v1Service()
  private val searchTool = SearchRecipesTool(service)
  private val getRecipeTool = GetRecipeTool(service)
  private val savePlanTool = SavePlanTool(service, EpochClock { 1L })
  private val getPlanTool = GetPlanTool(service)

  private val firstV1Id = RecipeCatalogues.V1.recipes.first().id.value
  private val vegQuickValues = vegQuick.map { it.value }

  private fun savePlanJson(
    planId: String = "week-1",
    baseRevision: Int = 0,
    servings: Int = 2,
    recipeIds: List<String> = vegQuickValues,
  ): JsonObject = buildJsonObject {
    put("planId", planId)
    put("baseRevision", baseRevision)
    put("servings", servings)
    putJsonArray("recipeIds") { recipeIds.forEach { add(JsonPrimitive(it)) } }
  }

  // ---- the shipped search contract ----

  @Test
  fun shippedInputStructureBoundsAndOutputContract() {
    assertEquals(1, advertisedVersion())
    assertEquals(
      listOf(
        "Finds recipes by tags, maximum preparation minutes and a text query.",
        "Optional case-insensitive substring of a recipe title or ingredient name. " +
          "Omit or use null when filtering only by dietary tags or preparation time. " +
          "All supplied filters must match; tags are not searched by this text query.",
        "Dietary or recipe tags that must all be present. Omit or use null for no tag filter.",
        "Inclusive maximum preparation time in minutes. Omit or use null for no time limit.",
        "Maximum recipes returned, from 1 to 10; defaults to 5 when omitted or null. " +
          "Results are ordered by preparation time, then title.",
      ),
      advertisedDescriptions(),
    )
    assertEquals(
      """{"properties":{""" +
        """"query":{"type":"nullable","inner":{"type":"string","maxLength":100}},""" +
        """"tags":{"type":"nullable","inner":{"type":"array","items":{"type":"string",""" +
        """"enum":["vegetarian","vegan","gluten_free","dairy_free","quick","spicy"]},""" +
        """"maxItems":6}},""" +
        """"maxPrepMinutes":{"type":"nullable","inner":{"type":"integer","minimum":1,""" +
        """"maximum":240}},""" +
        """"limit":{"type":"nullable","inner":{"type":"integer","minimum":1,"maximum":10}}""" +
        """},"required":[]}""",
      strippedInputSchema(),
    )
    assertEquals(
      "nn:{recipes(r,nn):[nn:{id(r,nn):STRING,title(r,nn):STRING,prepMinutes(r,nn):INT," +
        "tags(r,nn):[nn:STRING]}]}",
      ToolIdentity.output(searchTool.outputSerializer.descriptor),
    )
  }

  @Test
  fun shippedDescriptionsNeverTellTheModelToDropAConstraint() {
    val forbidden =
      listOf("drop", "remove", "ignore", "relax", "discard", "loosen", "fewer filters")
    for (description in advertisedDescriptions()) {
      val lower = description!!.lowercase()
      for (word in forbidden) {
        assertFalse(word in lower, "description contains '$word': $description")
      }
    }
  }

  // ---- Group 1: both-layer valid ----

  @Test
  fun searchGroup1ValidEmpty() {
    val json = buildJsonObject {}
    assertGroup1Valid(searchTool, json)
  }

  @Test
  fun searchGroup1ValidFull() {
    val json = buildJsonObject {
      put("query", "soup")
      putJsonArray("tags") { add(JsonPrimitive(RecipeTags.VEGETARIAN)) }
      put("maxPrepMinutes", 30)
      put("limit", 5)
    }
    assertGroup1Valid(searchTool, json)
  }

  @Test
  fun getRecipeGroup1Valid() {
    val json = buildJsonObject { put("recipeId", firstV1Id) }
    assertGroup1Valid(getRecipeTool, json)
  }

  @Test
  fun savePlanGroup1Valid() {
    val json = savePlanJson()
    val violations = SchemaValidator.validate(savePlanTool.inputSchema, json)
    assertTrue(violations.isEmpty(), "expected no schema violations, got $violations")
    val decoded = PizcoJson.decodeFromJsonElement(savePlanTool.inputSerializer, json)
    assertEquals(ValidationResult.Valid, savePlanTool.validate(decoded))
    val reEncoded = PizcoJson.encodeToJsonElement(savePlanTool.inputSerializer, decoded)
    assertTrue(SchemaValidator.validate(savePlanTool.inputSchema, reEncoded).isEmpty())
  }

  @Test
  fun getPlanGroup1Valid() {
    val json = buildJsonObject { put("planId", "week-1") }
    assertGroup1Valid(getPlanTool, json)
  }

  // ---- Group 2: structural ----

  @Test
  fun searchGroup2Structural() {
    val unknownProperty = buildJsonObject { put("extra", 1) }
    assertStructuralViolation(searchTool.inputSchema, searchTool.inputSerializer, unknownProperty)

    val wrongType = buildJsonObject { put("tags", "not-an-array") }
    assertStructuralViolation(searchTool.inputSchema, searchTool.inputSerializer, wrongType)
  }

  @Test
  fun getRecipeGroup2Structural() {
    val missingRequired = buildJsonObject {}
    assertStructuralViolation(
      getRecipeTool.inputSchema,
      getRecipeTool.inputSerializer,
      missingRequired,
    )

    val wrongType = buildJsonObject { put("recipeId", 5) }
    assertStructuralViolation(getRecipeTool.inputSchema, getRecipeTool.inputSerializer, wrongType)

    val unknownProperty = buildJsonObject {
      put("recipeId", firstV1Id)
      put("extra", 1)
    }
    assertStructuralViolation(
      getRecipeTool.inputSchema,
      getRecipeTool.inputSerializer,
      unknownProperty,
    )
  }

  @Test
  fun savePlanGroup2MissingRequired() {
    val missingServings = buildJsonObject {
      put("planId", "week-1")
      put("baseRevision", 0)
      putJsonArray("recipeIds") { vegQuickValues.forEach { add(JsonPrimitive(it)) } }
    }
    assertStructuralViolation(
      savePlanTool.inputSchema,
      savePlanTool.inputSerializer,
      missingServings,
    )
  }

  @Test
  fun savePlanGroup2WrongType() {
    val wrongType = buildJsonObject {
      put("planId", "week-1")
      put("baseRevision", 0)
      put("servings", "two")
      putJsonArray("recipeIds") { vegQuickValues.forEach { add(JsonPrimitive(it)) } }
    }
    assertStructuralViolation(savePlanTool.inputSchema, savePlanTool.inputSerializer, wrongType)
  }

  @Test
  fun savePlanGroup2UnknownProperty() {
    val unknownProperty = buildJsonObject {
      put("planId", "week-1")
      put("baseRevision", 0)
      put("servings", 2)
      putJsonArray("recipeIds") { vegQuickValues.forEach { add(JsonPrimitive(it)) } }
      put("extra", 1)
    }
    assertStructuralViolation(
      savePlanTool.inputSchema,
      savePlanTool.inputSerializer,
      unknownProperty,
    )
  }

  @Test
  fun getPlanGroup2Structural() {
    val missingRequired = buildJsonObject {}
    assertStructuralViolation(
      getPlanTool.inputSchema,
      getPlanTool.inputSerializer,
      missingRequired,
    )

    val wrongType = buildJsonObject { put("planId", 5) }
    assertStructuralViolation(getPlanTool.inputSchema, getPlanTool.inputSerializer, wrongType)

    val unknownProperty = buildJsonObject {
      put("planId", "week-1")
      put("extra", 1)
    }
    assertStructuralViolation(
      getPlanTool.inputSchema,
      getPlanTool.inputSerializer,
      unknownProperty,
    )
  }

  // ---- Group 3: schema constraints only (no serializer assertion) ----

  @Test
  fun searchGroup3Constraints() {
    val tooManyLimit = buildJsonObject { put("limit", 11) }
    assertTrue(SchemaValidator.validate(searchTool.inputSchema, tooManyLimit).isNotEmpty())

    val badTag = buildJsonObject { putJsonArray("tags") { add(JsonPrimitive("ketogenic")) } }
    assertTrue(SchemaValidator.validate(searchTool.inputSchema, badTag).isNotEmpty())
  }

  @Test
  fun savePlanGroup3Constraints() {
    val zeroServings = savePlanJson(servings = 0)
    assertTrue(SchemaValidator.validate(savePlanTool.inputSchema, zeroServings).isNotEmpty())

    val emptyRecipeIds = savePlanJson(recipeIds = emptyList())
    assertTrue(SchemaValidator.validate(savePlanTool.inputSchema, emptyRecipeIds).isNotEmpty())
  }

  @Test
  fun getRecipeGroup3Constraints() {
    val emptyRecipeId = buildJsonObject { put("recipeId", "") }
    assertTrue(SchemaValidator.validate(getRecipeTool.inputSchema, emptyRecipeId).isNotEmpty())
  }

  @Test
  fun getPlanGroup3Constraints() {
    val emptyPlanId = buildJsonObject { put("planId", "") }
    assertTrue(SchemaValidator.validate(getPlanTool.inputSchema, emptyPlanId).isNotEmpty())
  }

  // ---- Group 4: domain (schema empty, validate() Invalid with problem text) ----

  @Test
  fun savePlanGroup4DuplicateIds() {
    val json = savePlanJson(recipeIds = listOf(vegQuickValues[0], vegQuickValues[0]))
    assertDomainInvalid(json, "recipeIds must be distinct")
  }

  @Test
  fun savePlanGroup4InvalidPlanId() {
    val json = savePlanJson(planId = "Week 1")
    assertDomainInvalid(json, "planId must match")
  }

  @Test
  fun savePlanGroup4UnknownRecipeId() {
    val json = savePlanJson(recipeIds = listOf("no-such-recipe"))
    assertDomainInvalid(json, "unknown recipe id: no-such-recipe")
  }

  @Test
  fun savePlanGroup4UnavailableRecipeId() {
    val json = savePlanJson(recipeIds = listOf("veg-broccoli-cheddar-soup"))
    assertDomainInvalid(json, "recipe not available: veg-broccoli-cheddar-soup")
  }

  private fun assertDomainInvalid(json: JsonObject, expectedSubstring: String) {
    assertTrue(SchemaValidator.validate(savePlanTool.inputSchema, json).isEmpty())
    val decoded = PizcoJson.decodeFromJsonElement(savePlanTool.inputSerializer, json)
    val result = savePlanTool.validate(decoded)
    val invalid = assertIs<ValidationResult.Invalid>(result)
    assertTrue(
      invalid.message.contains(expectedSubstring),
      "expected message to contain '$expectedSubstring' but was '${invalid.message}'",
    )
  }

  // ---- execute (SavePlanTool) ----

  private fun toolContext(idempotencyKey: String): ToolContext =
    ToolContext(
      SessionId("t"),
      RunId("r"),
      ActionId("a"),
      idempotencyKey,
      BudgetSnapshot(remainingTurns = 8, remainingToolCalls = 8, remainingWall = 60.seconds),
    )

  @Test
  fun savePlanRevisionConflictMessageNamesCurrentRevision() = runTest {
    val repository = InMemoryPlanRepository(seed = listOf(Plan("week-1", 2, vegQuick, 2)))
    val conflictService = DinnerService(RecipeCatalogues.V1, repository)
    val tool = SavePlanTool(conflictService, EpochClock { 1L })
    val input = SavePlanInput("week-1", baseRevision = 0, servings = 2, recipeIds = vegQuickValues)

    val result =
      either<ToolFailure, SavedPlan> { tool.execute(input, toolContext("save_plan@1:week-1@1")) }

    val failure = assertIs<ToolFailure.Failure>(result.leftOrNull())
    assertEquals(DinnerErrorCodes.REVISION_CONFLICT, failure.code)
    assertEquals(RetryHint.ADJUST_ARGUMENTS, failure.retry)
    assertEquals("plan 'week-1' is at revision 2, expected baseRevision 2", failure.message)
  }

  @Test
  fun savePlanReusedKeyWithDifferentArgumentsFailsWithItsOwnCode() = runTest {
    val repository = InMemoryPlanRepository()
    val tool = SavePlanTool(DinnerService(RecipeCatalogues.V1, repository), EpochClock { 1L })
    val context = toolContext("save_plan@1:week-1@1")
    val first =
      either<ToolFailure, SavedPlan> {
        tool.execute(SavePlanInput("week-1", 0, 2, vegQuickValues), context)
      }
    assertIs<SavedPlan>(first.getOrNull())

    val result =
      either<ToolFailure, SavedPlan> {
        tool.execute(SavePlanInput("week-1", 0, 3, vegQuickValues), context)
      }

    val failure = assertIs<ToolFailure.Failure>(result.leftOrNull())
    assertEquals(DinnerErrorCodes.IDEMPOTENCY_KEY_REUSED, failure.code)
    assertEquals(RetryHint.ADJUST_ARGUMENTS, failure.retry)
    assertEquals(1, repository.ledger().size)
    assertEquals(2, repository.get("week-1")!!.servings)
  }

  @Test
  fun savePlanExecuteSucceedsAndCommits() = runTest {
    val repository = InMemoryPlanRepository(seed = listOf(Plan("week-1", 2, vegQuick, 2)))
    val conflictService = DinnerService(RecipeCatalogues.V1, repository)
    val tool = SavePlanTool(conflictService, EpochClock { 1L })
    val input = SavePlanInput("week-1", baseRevision = 2, servings = 3, recipeIds = vegQuickValues)

    val result =
      either<ToolFailure, SavedPlan> { tool.execute(input, toolContext("save_plan@1:week-1@3")) }

    val saved = result.getOrNull()
    assertEquals(SavedPlan("week-1", 3, vegQuickValues.size), saved)
    assertEquals(1, repository.ledger().size)
  }

  // ---- operationKey ----

  @Test
  fun operationKeyIgnoresContent() {
    val a = SavePlanInput("week-1", baseRevision = 0, servings = 2, recipeIds = vegQuickValues)
    val b =
      SavePlanInput(
        "week-1",
        baseRevision = 0,
        servings = 4,
        recipeIds = listOf(vegQuickValues[0]),
      )
    assertEquals(savePlanTool.operationKey(a), savePlanTool.operationKey(b))

    val c = SavePlanInput("week-1", baseRevision = 1, servings = 2, recipeIds = vegQuickValues)
    assertTrue(savePlanTool.operationKey(a) != savePlanTool.operationKey(c))
  }

  // ---- policy ----

  @Test
  fun policyModes() = runTest {
    val context = PolicyContext(SessionId("s1"), RunId("r1"), turn = 1)

    val denyPolicy = DinnerPolicy(SaveMode.DENY)
    val allowed = denyPolicy.allowedTools(context, DinnerToolNames.ALL)
    assertFalse(DinnerToolNames.SAVE_PLAN in allowed)

    val input = SavePlanInput("week-1", baseRevision = 0, servings = 2, recipeIds = vegQuickValues)
    val action =
      ValidatedAction(
        actionId = ActionId("a1"),
        toolName = DinnerToolNames.SAVE_PLAN,
        toolVersion = 1,
        arguments = savePlanJson(),
        input = input,
      )

    val confirmPolicy = DinnerPolicy(SaveMode.CONFIRM)
    val confirmDecision = confirmPolicy.decide(action, context)
    val requireConfirmation = assertIs<PolicyDecision.RequireConfirmation>(confirmDecision)
    assertTrue(requireConfirmation.prompt.contains("week-1"))

    val allowPolicy = DinnerPolicy(SaveMode.ALLOW)
    assertEquals(PolicyDecision.Allow, allowPolicy.decide(action, context))
  }

  // ---- helpers ----

  private fun <I, O> assertGroup1Valid(tool: Tool<I, O>, json: JsonObject) {
    val violations = SchemaValidator.validate(tool.inputSchema, json)
    assertTrue(violations.isEmpty(), "expected no schema violations, got $violations")
    val decoded = PizcoJson.decodeFromJsonElement(tool.inputSerializer, json)
    assertEquals(ValidationResult.Valid, tool.validate(decoded))
    val reEncoded = PizcoJson.encodeToJsonElement(tool.inputSerializer, decoded)
    assertTrue(SchemaValidator.validate(tool.inputSchema, reEncoded).isEmpty())
  }

  private fun <I> assertStructuralViolation(
    schema: Schema.Obj,
    serializer: KSerializer<I>,
    json: JsonObject,
  ) {
    assertTrue(SchemaValidator.validate(schema, json).isNotEmpty())
    var decodeFailed = false
    try {
      PizcoJson.decodeFromJsonElement(serializer, json)
    } catch (e: Exception) {
      decodeFailed = true
    }
    assertTrue(decodeFailed, "expected decode to fail for $json")
  }
}
