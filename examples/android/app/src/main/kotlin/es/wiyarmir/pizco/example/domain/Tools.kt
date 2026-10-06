package es.wiyarmir.pizco.example.domain

import arrow.core.raise.Raise
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ValidationResult
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * The business rule [AddItemTool.validate] enforces. The schema only states the lower bound, so an
 * over-large quantity reaches the tool and is rejected with a message that names the rule, rather
 * than being turned away as a wire-level schema violation.
 */
private val QUANTITY_RANGE = 1..99

@Serializable
data class AddItemInput(
  val name: String,
  val quantity: Int,
  @SerialName("request_id") val requestId: String,
)

@Serializable data class AddItemOutput(val accepted: Item, val total: Int)

/** Empty input for [ListItemsTool]; the schema is an object with no properties. */
@Serializable object NoInput

/**
 * Suspension points the instrumented cancellation tests gate on: [beforeCommit] runs before the
 * repository is touched at all, [afterCommit] after the item and its ledger entry are committed but
 * before the tool acknowledges success. The ordinary app uses [NONE].
 *
 * Both callbacks receive the same [ToolContext] core handed the tool, so a test can observe the
 * runtime-owned facts of the call — above all [ToolContext.idempotencyKey] — from the hook itself
 * rather than from a decorating [Tool].
 */
interface ToolHooks {
  suspend fun beforeCommit(input: AddItemInput, context: ToolContext) {}

  suspend fun afterCommit(input: AddItemInput, context: ToolContext) {}

  companion object {
    val NONE: ToolHooks = object : ToolHooks {}
  }
}

/**
 * Session instructions for the shopping-list app. The `request_id` rule is stated here as well as
 * in [AddItemTool.description] because it is what makes the operation key meaningful: a retry of
 * the same intended addition deduplicates, a second intended addition of the same thing does not.
 */
object ShoppingInstructions {
  const val TEXT: String =
    "You keep a shopping list for the user. Use add_item to add something and list_items to read " +
      "the current list.\n" +
      "Every add_item call carries a request_id. Mint a fresh request_id for each addition the " +
      "user intends. Reuse the same request_id only when you are retrying an addition that " +
      "failed, so the retry is recognised as the same operation rather than a second addition. " +
      "If the user asks for the same item twice on purpose, that is two additions and two " +
      "request_ids."
}

class AddItemTool(private val list: ShoppingList, private val hooks: ToolHooks = ToolHooks.NONE) :
  Tool<AddItemInput, AddItemOutput> {
  override val name: String = "add_item"
  override val version: Int = 1
  override val description: String =
    "Add an item to the shopping list. request_id identifies the intended addition: mint a fresh " +
      "one per addition and reuse it only when retrying the same addition after a failure."
  override val kind: ToolKind = ToolKind.WRITE

  override val inputSerializer: KSerializer<AddItemInput> = AddItemInput.serializer()
  override val outputSerializer: KSerializer<AddItemOutput> = AddItemOutput.serializer()

  override val inputSchema: Schema.Obj =
    Schema.Obj(
      properties =
        mapOf(
          "name" to Schema.Str(description = "What to add.", minLength = 1),
          // Lower bound only: the ceiling is business validation, so the model is repaired with
          // the rule's own message instead of a schema violation.
          "quantity" to
            Schema.Int(
              description = "How many, at least 1.",
              minimum = QUANTITY_RANGE.first.toLong(),
            ),
          "request_id" to
            Schema.Str(description = "Identifies this intended addition.", minLength = 1),
        ),
      required = setOf("name", "quantity", "request_id"),
    )

  /**
   * Business validation. The schema declares `minimum` only: the ceiling lives here, because a
   * schema `maximum` makes the rule unreachable — core rejects the call as `SCHEMA_INVALID` before
   * `validate` runs and the rule's own message never reaches the model (R-129). This also covers a
   * name that is blank only after trimming, which `minLength` cannot express.
   */
  override fun validate(input: AddItemInput): ValidationResult =
    when {
      input.name.trim().isEmpty() -> ValidationResult.Invalid("name must not be blank")
      input.quantity !in QUANTITY_RANGE ->
        ValidationResult.Invalid(
          "quantity must be between ${QUANTITY_RANGE.first} and ${QUANTITY_RANGE.last}"
        )
      else -> ValidationResult.Valid
    }

  override fun operationKey(input: AddItemInput): String = "add_item:${input.requestId}"

  /**
   * The success output is built *before* the commit and handed to it, so the ledger entry stores
   * the very result this call returns and a later recovery can answer `Succeeded(entry.output)`
   * with it (design §4.1, R-133). [AddItemOutput.total] is the list size after the addition; items
   * and ledger entries are appended together under the repository's lock, and one session
   * dispatches one action at a time, so `size + 1` is the size this commit produces.
   */
  context(_: Raise<ToolFailure>)
  override suspend fun execute(input: AddItemInput, context: ToolContext): AddItemOutput {
    hooks.beforeCommit(input, context)
    val item = Item(name = input.name.trim(), quantity = input.quantity)
    val output = AddItemOutput(accepted = item, total = list.snapshot().items.size + 1)
    list.commit(
      item,
      operationKey(input),
      Json.encodeToJsonElement(AddItemOutput.serializer(), output),
    )
    hooks.afterCommit(input, context)
    return output
  }
}

class ListItemsTool(private val list: ShoppingList) : Tool<NoInput, List<Item>> {
  override val name: String = "list_items"
  override val version: Int = 1
  override val description: String = "Return the current shopping list."
  override val kind: ToolKind = ToolKind.READ

  override val inputSerializer: KSerializer<NoInput> = NoInput.serializer()
  override val outputSerializer: KSerializer<List<Item>> = ListSerializer(Item.serializer())

  override val inputSchema: Schema.Obj = Schema.Obj(properties = emptyMap(), required = emptySet())

  context(_: Raise<ToolFailure>)
  override suspend fun execute(input: NoInput, context: ToolContext): List<Item> =
    list.snapshot().items
}
