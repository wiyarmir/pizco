import Foundation
import PizcoSwift
import XCTest

@testable import PizcoExample

//
//  DeviceRunBudgetsTests.swift — the device suite's budgets, and the plumbing that carries them to
//  core (R-214, R-218). The twin of the Android suite's `DeviceRunBudgetsTest`.
//
//  The first embedded Pixel run was bounded by `Budgets()`'s default 60 s deadline because the
//  owner had no way to be given another, and 13 of its 24 attempts ended `Exhausted(WALL_DEADLINE)`
//  at 60.0-60.1 s on a device whose longest run that ended on its own took 55.3 s. Two facts keep that from recurring:
//  the deadline the device suite runs under is longer than the figure measured on a device, and a
//  deadline handed to `SessionModel` is the one core actually enforces.
//

@MainActor
final class DeviceRunBudgetsTests: XCTestCase {

  func testTheDeviceDeadlineIsLongerThanTheEndToEndMeasuredOnADevice() {
    XCTAssertGreaterThan(
      DeviceRunBudgets.wallDeadlineMillis, DeviceRunBudgets.measuredEndToEndMillis,
      "a deadline at or below the measured end-to-end decides outcomes instead of bounding them")
    XCTAssertEqual(DeviceRunBudgets.budgets().wallDeadlineMillis, 300_000)
    XCTAssertEqual(
      DeviceRunBudgets.wallDeadlineMillis, 300_000,
      "the figure is the Android suite's, so one record means one thing on both platforms")
  }

  /// A deadline is a poor bound on a model that will not stop talking: with no token cap the
  /// adapter forwards `0` to the shim, which caps nothing, and the other platform's run3 reuse
  /// probes spent the whole five minutes decoding into `n_ctx` on the prompt "Say ok." (R-225).
  func testEveryDeviceGenerationIsBoundedInTokensAsWellAsInWallTime() {
    XCTAssertEqual(DeviceRunBudgets.budgets().maxOutputTokens, 512)
    XCTAssertGreaterThan(
      DeviceRunBudgets.maxOutputTokens, 31,
      "the bound must clear the largest complete generation any committed device record holds")
  }

  func testTheHarnessWaitsLongerThanTheRunsOwnDeadline() {
    XCTAssertGreaterThan(
      DeviceRunBudgets.attemptBoundMillis, DeviceRunBudgets.wallDeadlineMillis,
      "a harness that gives up before core does turns a recorded outcome into a harness failure")
    XCTAssertEqual(DeviceSubset.attemptSeconds, 360)
  }

  /// The budgets the model is given are the ones core enforces.
  ///
  /// The deadline here is a quarter of a second rather than the device's five minutes: what is
  /// under test is that the figure reaches core at all, and only a figure core is *not* using by
  /// default can show that. With core's own 60 s default in force this run would still be going.
  func testTheBudgetsTheModelIsGivenAreTheOnesCoreEnforces() async throws {
    let directory = FileManager.default.temporaryDirectory
      .appendingPathComponent("budgets-\(UUID().uuidString)")
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: directory) }

    let model = SessionModel(
      deps: SessionDeps(
        storeDir: directory,
        adapterFactory: { _ in
          AdapterHandle(
            adapter: ModelAdapter.host(HangingAdapter(), identity: "hanging"),
            identity: "hanging",
            close: {})
        },
        budgets: Budgets(wallDeadlineMillis: 250)))

    XCTAssertEqual(model.send("hang until the deadline"), .started)
    let started = ContinuousClock.now
    let deadline = started + .seconds(30)
    while ContinuousClock.now < deadline, !model.isIdle {
      try? await Task.sleep(for: .milliseconds(25))
    }
    XCTAssertTrue(model.isIdle, "the run must finish: it was bounded by a deadline")
    XCTAssertEqual(
      model.lastResultCode, "exhausted",
      "the adapter never terminates, so only the deadline the model was given can end this run")
    XCTAssertLessThan(
      started.duration(to: ContinuousClock.now), .seconds(30),
      "core waited on the deadline it was given, not on its own 60 s default")
    await model.shutDown()
  }
}

/// Emits nothing and waits to be cancelled — by the deadline, here.
private struct HangingAdapter: PizcoModelAdapter {
  func generate(_ request: HostModelRequest, emitter: any Emitter) async {
    while !Task.isCancelled { try? await Task.sleep(for: .milliseconds(20)) }
  }
}
