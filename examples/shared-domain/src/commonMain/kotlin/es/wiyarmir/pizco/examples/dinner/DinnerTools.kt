package es.wiyarmir.pizco.examples.dinner

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import es.wiyarmir.pizco.RetryHint
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ToolRegistry
import es.wiyarmir.pizco.tool.ValidationResult
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@Serializable
public data class SearchRecipesInput(
  val query: String? = null,
  val tags: List<String>? = null,
  val maxPrepMinutes: Int? = null,
  val limit: Int? = null,
)

@Serializable
public data class RecipeSummary(
  val id: RecipeId,
  val title: String,
  val prepMinutes: Int,
  val tags: List<String>,
)

@Serializable
public data class SearchRecipesOutput(
  val recipes: List<RecipeSummary>,
  val matchesWithoutQuery: Int? = null,
  val queryMatchedNothing: Boolean? = null,
)

@Serializable internal data class RecipesOnly(val recipes: List<RecipeSummary>)

@Serializable public data class GetRecipeInput(val recipeId: String)

@Serializable
public data class SavePlanInput(
  val planId: String,
  val baseRevision: Int,
  val servings: Int,
  val recipeIds: List<String>,
)

@Serializable
public data class SavedPlan(val planId: String, val revision: Int, val recipeCount: Int)

@Serializable public data class GetPlanInput(val planId: String)

public object DinnerToolNames {
  public const val SEARCH: String = "search_recipes"
  public const val GET_RECIPE: String = "get_recipe"
  public const val SAVE_PLAN: String = "save_plan"
  public const val GET_PLAN: String = "get_plan"
  public val ALL: Set<String> = setOf(SEARCH, GET_RECIPE, SAVE_PLAN, GET_PLAN)
}

public object DinnerErrorCodes {
  public const val RECIPE_NOT_FOUND: String = "recipe_not_found"
  public const val PLAN_NOT_FOUND: String = "plan_not_found"
  public const val INVALID_PLAN: String = "invalid_plan"
  public const val REVISION_CONFLICT: String = "revision_conflict"
  public const val IDEMPOTENCY_KEY_REUSED: String = "idempotency_key_reused"
}

private fun SavePlanInput.toOperation(): SaveOperation =
  SaveOperation(planId, baseRevision, servings, recipeIds.map { RecipeId(it) })

/**
 * Encodes a [SearchRecipesOutput] as [RecipesOnly], so a contract without feedback advertises an
 * output shape with no hint fields.
 */
internal object RecipesOnlyOutputSerializer : KSerializer<SearchRecipesOutput> {
  override val descriptor: SerialDescriptor = RecipesOnly.serializer().descriptor

  override fun serialize(encoder: Encoder, value: SearchRecipesOutput) {
    encoder.encodeSerializableValue(RecipesOnly.serializer(), RecipesOnly(value.recipes))
  }

  override fun deserialize(decoder: Decoder): SearchRecipesOutput =
    SearchRecipesOutput(decoder.decodeSerializableValue(RecipesOnly.serializer()).recipes)
}

public class SearchRecipesTool(
  private val service: DinnerService,
  private val contract: SearchContract = SearchContracts.A0,
) : Tool<SearchRecipesInput, SearchRecipesOutput> {
  override val name: String = DinnerToolNames.SEARCH
  override val version: Int = contract.version
  override val description: String = contract.descriptions.tool
  override val inputSerializer: KSerializer<SearchRecipesInput> = SearchRecipesInput.serializer()
  override val outputSerializer: KSerializer<SearchRecipesOutput> =
    if (contract.feedback) SearchRecipesOutput.serializer() else RecipesOnlyOutputSerializer
  override val inputSchema: Schema.Obj =
    Schema.Obj(
      properties =
        mapOf(
          "query" to
            Schema.Nullable(
              Schema.Str(maxLength = 100),
              description = contract.descriptions.query,
            ),
          "tags" to
            Schema.Nullable(
              Schema.Arr(Schema.Str(enum = RecipeTags.ALL), maxItems = 6),
              description = contract.descriptions.tags,
            ),
          "maxPrepMinutes" to
            Schema.Nullable(
              Schema.Int(minimum = 1, maximum = 240),
              description = contract.descriptions.maxPrepMinutes,
            ),
          "limit" to
            Schema.Nullable(
              Schema.Int(minimum = 1, maximum = 10),
              description = contract.descriptions.limit,
            ),
        ),
      required = emptySet(),
    )

  context(_: Raise<ToolFailure>)
  override suspend fun execute(
    input: SearchRecipesInput,
    context: ToolContext,
  ): SearchRecipesOutput {
    val tags = input.tags?.toSet() ?: emptySet()
    val recipes =
      service.search(
        query = input.query,
        tags = tags,
        maxPrepMinutes = input.maxPrepMinutes,
        limit = input.limit ?: 5,
        matching = contract.matching,
      )
    val summaries = recipes.map { RecipeSummary(it.id, it.title, it.prepMinutes, it.tags.toList()) }
    if (!contract.feedback || input.query == null || recipes.isNotEmpty()) {
      return SearchRecipesOutput(summaries)
    }
    val matchesWithoutQuery = service.countWithoutQuery(tags, input.maxPrepMinutes)
    return SearchRecipesOutput(
      summaries,
      matchesWithoutQuery = matchesWithoutQuery,
      queryMatchedNothing = matchesWithoutQuery > 0,
    )
  }
}

public class GetRecipeTool(private val service: DinnerService) : Tool<GetRecipeInput, Recipe> {
  override val name: String = DinnerToolNames.GET_RECIPE
  override val version: Int = 1
  override val description: String = "Returns one recipe's details."
  override val inputSerializer: KSerializer<GetRecipeInput> = GetRecipeInput.serializer()
  override val outputSerializer: KSerializer<Recipe> = Recipe.serializer()
  override val inputSchema: Schema.Obj =
    Schema.Obj(properties = mapOf("recipeId" to Schema.Str(minLength = 1, maxLength = 60)))

  context(_: Raise<ToolFailure>)
  override suspend fun execute(input: GetRecipeInput, context: ToolContext): Recipe =
    service.recipe(RecipeId(input.recipeId))
      ?: raise(
        ToolFailure.Failure(
          DinnerErrorCodes.RECIPE_NOT_FOUND,
          "no recipe with id '${input.recipeId}'",
          RetryHint.ADJUST_ARGUMENTS,
        )
      )
}

public class SavePlanTool(private val service: DinnerService, private val clock: EpochClock) :
  Tool<SavePlanInput, SavedPlan> {
  override val name: String = DinnerToolNames.SAVE_PLAN
  override val version: Int = 1
  override val description: String = "Saves a plan of one to seven recipes for a number of people."
  override val kind: ToolKind = ToolKind.WRITE
  override val inputSerializer: KSerializer<SavePlanInput> = SavePlanInput.serializer()
  override val outputSerializer: KSerializer<SavedPlan> = SavedPlan.serializer()
  override val inputSchema: Schema.Obj =
    Schema.Obj(
      properties =
        mapOf(
          "planId" to Schema.Str(minLength = 1, maxLength = 40),
          "baseRevision" to Schema.Int(minimum = 0),
          "servings" to Schema.Int(minimum = 1, maximum = 12),
          "recipeIds" to
            Schema.Arr(Schema.Str(minLength = 1, maxLength = 60), minItems = 1, maxItems = 7),
        )
    )

  override fun validate(input: SavePlanInput): ValidationResult {
    val problems = service.validateSave(input.toOperation())
    return if (problems.isEmpty()) {
      ValidationResult.Valid
    } else {
      ValidationResult.Invalid(problems.joinToString("; "))
    }
  }

  override fun operationKey(input: SavePlanInput): String =
    SaveOperation.operationId(input.planId, input.baseRevision + 1)

  context(_: Raise<ToolFailure>)
  override suspend fun execute(input: SavePlanInput, context: ToolContext): SavedPlan {
    val op = input.toOperation()
    return when (val result = service.save(op, context.idempotencyKey, clock.nowMillis())) {
      is Either.Left ->
        when (val failure = result.value) {
          is SaveFailure.Invalid ->
            raise(
              ToolFailure.Failure(
                DinnerErrorCodes.INVALID_PLAN,
                failure.problems.joinToString("; "),
                RetryHint.ADJUST_ARGUMENTS,
              )
            )
          is SaveFailure.Conflict ->
            when (val conflict = failure.conflict) {
              is SaveConflict.RevisionMismatch ->
                raise(
                  ToolFailure.Failure(
                    DinnerErrorCodes.REVISION_CONFLICT,
                    "plan '${conflict.planId}' is at revision ${conflict.current ?: 0}, " +
                      "expected baseRevision ${conflict.current ?: 0}",
                    RetryHint.ADJUST_ARGUMENTS,
                  )
                )
              is SaveConflict.IdempotencyKeyReused ->
                raise(
                  ToolFailure.Failure(
                    DinnerErrorCodes.IDEMPOTENCY_KEY_REUSED,
                    "idempotency key '${conflict.idempotencyKey}' already committed " +
                      "${conflict.original.operationId} with different arguments",
                    RetryHint.ADJUST_ARGUMENTS,
                  )
                )
            }
        }
      is Either.Right -> SavedPlan(op.planId, result.value.revision, op.recipeIds.size)
    }
  }
}

public class GetPlanTool(private val service: DinnerService) : Tool<GetPlanInput, Plan> {
  override val name: String = DinnerToolNames.GET_PLAN
  override val version: Int = 1
  override val description: String = "Returns a saved plan."
  override val inputSerializer: KSerializer<GetPlanInput> = GetPlanInput.serializer()
  override val outputSerializer: KSerializer<Plan> = Plan.serializer()
  override val inputSchema: Schema.Obj =
    Schema.Obj(properties = mapOf("planId" to Schema.Str(minLength = 1, maxLength = 40)))

  context(_: Raise<ToolFailure>)
  override suspend fun execute(input: GetPlanInput, context: ToolContext): Plan =
    service.repository.get(input.planId)
      ?: raise(
        ToolFailure.Failure(
          DinnerErrorCodes.PLAN_NOT_FOUND,
          "no plan with id '${input.planId}'",
          RetryHint.ADJUST_ARGUMENTS,
        )
      )
}

/**
 * Lets a host wrap each tool (used by the evaluation runner's counter).
 *
 * Declared as a plain `interface`, not `fun interface`: Kotlin rejects a functional interface whose
 * single abstract method has its own type parameters ("Functional interface cannot have an abstract
 * method with type parameters"), so `ToolDecorator { it }` cannot compile regardless. The `fun`
 * modifier is dropped; the object-expression default below is used instead.
 */
public interface ToolDecorator {
  public fun <I, O> decorate(tool: Tool<I, O>): Tool<I, O>
}

private fun <I, O> ToolRegistry.Builder.addDecorated(tool: Tool<I, O>, decorator: ToolDecorator) {
  add(decorator.decorate(tool))
}

public object DinnerTools {
  /**
   * Registers the four tools; [decorator] lets a host wrap each tool; [contract] selects the
   * `search_recipes` arm (spec §2.7), A0 unless a campaign names another.
   */
  public fun registry(
    service: DinnerService,
    clock: EpochClock,
    decorator: ToolDecorator =
      object : ToolDecorator {
        override fun <I, O> decorate(tool: Tool<I, O>): Tool<I, O> = tool
      },
    contract: SearchContract = SearchContracts.A0,
  ): ToolRegistry = ToolRegistry.build {
    addDecorated(SearchRecipesTool(service, contract), decorator)
    addDecorated(GetRecipeTool(service), decorator)
    addDecorated(SavePlanTool(service, clock), decorator)
    addDecorated(GetPlanTool(service), decorator)
  }
}
