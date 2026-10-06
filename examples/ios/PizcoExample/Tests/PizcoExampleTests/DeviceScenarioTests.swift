import XCTest

@testable import PizcoExample

/// The four shared scenarios are loaded from the repository's own `evaluation/device-scenarios`,
/// bundled by a folder reference — there is no second copy under `examples/ios` (design §6.3).
final class DeviceScenarioTests: XCTestCase {

  func testTheFourSharedScenariosLoadVerbatim() throws {
    let directory = try bundledScenariosDirectory(in: Bundle(for: Self.self))
    let scenarios = try DeviceScenario.load(from: directory)
    XCTAssertEqual(
      scenarios.map(\.id),
      [
        "straightforward-add", "ambiguous-quantity", "policy-denied-write",
        "cancel-during-generation",
      ])
    XCTAssertTrue(scenarios.allSatisfy { $0.format == DeviceScenario.format })
  }

  func testTheCancellationScenarioCarriesTheOnlyTriggerThisSuiteKnows() throws {
    let directory = try bundledScenariosDirectory(in: Bundle(for: Self.self))
    let scenario = try XCTUnwrap(
      try DeviceScenario.load(from: directory).first { $0.id == "cancel-during-generation" })
    let cancellation = try XCTUnwrap(scenario.cancellation)
    XCTAssertEqual(
      cancellation.trigger, DeviceScenario.CancellationTrigger.afterFirstNativeToken)
    XCTAssertGreaterThan(cancellation.boundMillis, 0)
    XCTAssertEqual(scenario.expectedOutcome, .cancelled)
  }

  func testThePolicyDeniedScenarioAsksForAConfirmationTheHostRejects() throws {
    let directory = try bundledScenariosDirectory(in: Bundle(for: Self.self))
    let scenario = try XCTUnwrap(
      try DeviceScenario.load(from: directory).first { $0.id == "policy-denied-write" })
    // R-172: this app's policy has no `deny`, so the denial is a confirmation the host refuses.
    XCTAssertEqual(scenario.confirmation, .reject)
    XCTAssertEqual(scenario.store.ledgerLength, 0)
  }

  /// The matrix the suite runs: 2 modes × 3 repeats over 4 scenarios is 24 attempts (design §6.3).
  func testTheMatrixIsTwentyFourAttempts() throws {
    let directory = try bundledScenariosDirectory(in: Bundle(for: Self.self))
    let scenarios = try DeviceScenario.load(from: directory)
    XCTAssertEqual(scenarios.count * AttemptMode.allCases.count * 3, 24)
  }
}
