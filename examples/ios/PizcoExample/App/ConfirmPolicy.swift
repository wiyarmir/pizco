import Foundation
import PizcoSwift

/// Requires the user to confirm a large addition, allows everything else, and never widens the
/// tool set: `allowedTools` returns the registry's own list untouched.
///
/// The twin of the Android example's `ShoppingPolicy`. It has `allow` and `requireConfirmation`
/// and no `deny`, which is what makes the device subset's "policy-denied write" a confirmation the
/// host rejects (R-172).
struct ShoppingPolicy: PizcoPolicy {
  let confirmAbove: Int

  init(confirmAbove: Int = 10) { self.confirmAbove = confirmAbove }

  func allowedTools(registered: [String], context: PolicyContext) -> [String] { registered }

  func decide(_ action: ActionToDecide, context: PolicyContext) async -> PolicyDecision {
    guard action.toolName == "add_item",
      let arguments = try? JSONValue(jsonString: action.argumentsJson),
      let input = AddItemInput(arguments)
    else { return .allow }
    guard input.quantity > confirmAbove else { return .allow }
    return .requireConfirmation(
      prompt: "Add \(input.quantity) × \(input.name)?", ttlMillis: nil)
  }
}
