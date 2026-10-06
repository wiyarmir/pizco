import Foundation
import PizcoSwift

//
//  AddItemTool.swift — the app's two tools, the twin of the Android example's `Tools.kt`.
//

/// The business rule `AddItemTool.validate` enforces. The schema states the lower bound only, so
/// an over-large quantity reaches the tool and is rejected with a message that names the rule
/// rather than being turned away as a wire-level schema violation (R-129).
let quantityRange = 1...99

/// `add_item`'s input, decoded from the facade's `JSONValue`.
struct AddItemInput: Equatable, Sendable {
  let name: String
  let quantity: Int
  let requestId: String

  /// nil when the value is not an `add_item` input at all; core has already validated it against
  /// the schema by the time a tool sees it, so this only guards the paths that have not.
  init?(_ value: JSONValue) {
    guard let name = value["name"]?.stringValue,
      let quantity = value["quantity"]?.integerValue,
      let requestId = value["request_id"]?.stringValue
    else { return nil }
    self.name = name
    self.quantity = Int(quantity)
    self.requestId = requestId
  }
}

/// Suspension points the death tests gate on: `beforeCommit` runs before the repository is touched
/// at all, `afterCommit` after the item and its ledger entry are committed but before the tool
/// acknowledges success. The ordinary app uses `NoHooks`.
///
/// Both are `throws` because a hook sits *inside* a WRITE, where the two interesting things that
/// can happen to a suspension are exactly what core's recovery contract is about: it can fail, and
/// it can leave the write's outcome unknown. A hook that raises `ToolError.uncertain` is how a test
/// reaches a recovery barrier in one process, without a process death.
protocol ToolHooks: Sendable {
  func beforeCommit(_ input: AddItemInput, _ context: ToolContext) async throws
  func afterCommit(_ input: AddItemInput, _ context: ToolContext) async throws
}

struct NoHooks: ToolHooks {
  func beforeCommit(_ input: AddItemInput, _ context: ToolContext) async throws {}
  func afterCommit(_ input: AddItemInput, _ context: ToolContext) async throws {}
}

/// Session instructions for the shopping-list app. The `request_id` rule is stated here as well as
/// in the tool's description because it is what makes the operation key meaningful.
enum ShoppingInstructions {
  static let text = """
    You keep a shopping list for the user. Use add_item to add something and list_items to read \
    the current list.
    Every add_item call carries a request_id. Mint a fresh request_id for each addition the user \
    intends. Reuse the same request_id only when you are retrying an addition that failed, so the \
    retry is recognised as the same operation rather than a second addition. If the user asks for \
    the same item twice on purpose, that is two additions and two request_ids.
    """
}

/// The operation key `add_item` mints for a request id (R-128). One place, so the tool, the
/// recovery path and the tests cannot spell it differently.
func addItemOperationKey(requestId: String) -> String { "add_item:\(requestId)" }

final class AddItemTool: PizcoTool {
  private let list: ShoppingList
  private let hooks: any ToolHooks

  init(list: ShoppingList, hooks: any ToolHooks = NoHooks()) {
    self.list = list
    self.hooks = hooks
  }

  let definition = ToolDefinition(
    name: "add_item",
    version: 1,
    description:
      "Add an item to the shopping list. request_id identifies the intended addition: mint a "
      + "fresh one per addition and reuse it only when retrying the same addition after a failure.",
    kind: .write,
    inputSchema: .object([
      "type": .string("object"),
      "properties": .object([
        "name": .object([
          "type": .string("string"),
          "description": .string("What to add."),
          "minLength": .integer(1),
        ]),
        // Lower bound only: the ceiling is business validation, so the model is repaired with the
        // rule's own message instead of a schema violation (R-129).
        "quantity": .object([
          "type": .string("integer"),
          "description": .string("How many, at least 1."),
          "minimum": .integer(1),
        ]),
        "request_id": .object([
          "type": .string("string"),
          "description": .string("Identifies this intended addition."),
          "minLength": .integer(1),
        ]),
      ]),
      "required": .array([.string("name"), .string("quantity"), .string("request_id")]),
    ])
  )

  /// Business validation. The schema declares `minimum` only: the ceiling lives here, because a
  /// schema `maximum` makes the rule unreachable — core rejects the call as `SCHEMA_INVALID`
  /// before `validate` runs and the rule's own message never reaches the model (R-129).
  func validate(_ input: JSONValue) -> ValidationResult {
    guard let parsed = AddItemInput(input) else {
      return .invalid(message: "add_item needs name, quantity and request_id")
    }
    if parsed.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
      return .invalid(message: "name must not be blank")
    }
    if !quantityRange.contains(parsed.quantity) {
      return .invalid(
        message:
          "quantity must be between \(quantityRange.lowerBound) and \(quantityRange.upperBound)")
    }
    return .valid
  }

  func operationKey(_ input: JSONValue) -> String? {
    AddItemInput(input).map { addItemOperationKey(requestId: $0.requestId) }
  }

  /// The success output is built *before* the commit and handed to it, so the ledger entry stores
  /// the very result this call returns and a later recovery can answer `succeeded(entry.output)`
  /// with it (design §4.1, R-133).
  func execute(_ input: JSONValue, context: ToolContext) async throws -> JSONValue {
    guard let parsed = AddItemInput(input) else {
      throw ToolError.failure(
        code: "invalid_arguments", message: "add_item needs name, quantity and request_id",
        retry: .never)
    }
    try await hooks.beforeCommit(parsed, context)
    let item = Item(
      name: parsed.name.trimmingCharacters(in: .whitespacesAndNewlines),
      quantity: parsed.quantity)
    let total = await list.items.count + 1
    let output = JSONValue.object([
      "accepted": .object(["name": .string(item.name), "quantity": .integer(Int64(item.quantity))]),
      "total": .integer(Int64(total)),
    ])
    try await list.commit(
      item: item,
      operationKey: addItemOperationKey(requestId: parsed.requestId),
      outputJson: output.jsonString
    )
    try await hooks.afterCommit(parsed, context)
    return output
  }
}

final class ListItemsTool: PizcoTool {
  private let list: ShoppingList

  init(list: ShoppingList) { self.list = list }

  let definition = ToolDefinition(
    name: "list_items",
    version: 1,
    description: "Return the current shopping list.",
    kind: .read,
    inputSchema: .object([
      "type": .string("object"),
      "properties": .object([:]),
      "required": .array([]),
    ])
  )

  func validate(_ input: JSONValue) -> ValidationResult { .valid }

  func operationKey(_ input: JSONValue) -> String? { nil }

  func execute(_ input: JSONValue, context: ToolContext) async throws -> JSONValue {
    .array(
      await list.items.map {
        .object(["name": .string($0.name), "quantity": .integer(Int64($0.quantity))])
      })
  }
}
