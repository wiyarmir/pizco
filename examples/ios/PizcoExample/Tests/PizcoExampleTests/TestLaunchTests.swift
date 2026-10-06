import XCTest

@testable import PizcoExample

/// The launch-argument rules of design §4.3, as ordinary logic with an ordinary unit test rather
/// than something only an XCUITest run could exercise.
final class TestLaunchTests: XCTestCase {

  func testNoScriptMeansTheAppRunsExactlyAsItShips() throws {
    XCTAssertNil(try TestLaunch.parse([]))
    XCTAssertNil(try TestLaunch.parse(["/path/to/PizcoExample", "-someOtherFlag", "1"]))
  }

  func testAFullConfigurationIsParsed() throws {
    let configuration = try XCTUnwrap(
      TestLaunch.parse([
        "-pizco.script", "call-then-respond",
        "-pizco.case", "a",
        "-pizco.gate", "A",
        "-pizco.storage", "death-a",
      ]))
    XCTAssertEqual(configuration.script, .callThenRespond)
    XCTAssertEqual(configuration.caseName, "a")
    XCTAssertEqual(configuration.gate, .A)
    XCTAssertEqual(configuration.storage, "death-a")
    XCTAssertFalse(configuration.freshNamespace)
    XCTAssertEqual(TestLaunch.describe(configuration), "call-then-respond/a/A/death-a")
  }

  func testTheGateIsOptionalAndDescribedAsNone() throws {
    let configuration = try XCTUnwrap(
      TestLaunch.parse([
        "-pizco.script", "call-same-request-id", "-pizco.case", "b", "-pizco.storage", "death-b",
      ]))
    XCTAssertNil(configuration.gate)
    XCTAssertEqual(TestLaunch.describe(configuration), "call-same-request-id/b/none/death-b")
  }

  /// `-pizco.freshNamespace` is a bare flag, and it is off unless the launch names it: a relaunch
  /// that cleared its own namespace would prove nothing (R-189).
  func testTheFreshNamespaceFlagIsOffUnlessNamed() throws {
    let relaunch = try XCTUnwrap(
      TestLaunch.parse([
        "-pizco.script", "respond-only", "-pizco.case", "a", "-pizco.storage", "death-a",
      ]))
    XCTAssertFalse(relaunch.freshNamespace)

    let first = try XCTUnwrap(
      TestLaunch.parse([
        "-pizco.script", "call-then-respond", "-pizco.case", "a", "-pizco.storage", "death-a",
        "-pizco.freshNamespace",
      ]))
    XCTAssertTrue(first.freshNamespace)
    XCTAssertEqual(
      TestLaunch.describe(first), "call-then-respond/a/none/death-a",
      "the flag is not part of the configuration the launcher asserts")
  }

  func testAnUnknownScriptIsRefused() {
    assertRefused(
      ["-pizco.script", "improvise", "-pizco.case", "a", "-pizco.storage", "s"],
      because: "is not one of")
  }

  func testAMissingCaseOrNamespaceIsRefused() {
    assertRefused(["-pizco.script", "respond-only", "-pizco.storage", "s"], because: "-pizco.case")
    assertRefused(["-pizco.script", "respond-only", "-pizco.case", "a"], because: "-pizco.storage")
  }

  func testANamespaceThatIsNotOnePathSegmentIsRefused() {
    assertRefused(
      ["-pizco.script", "respond-only", "-pizco.case", "a", "-pizco.storage", "../escape"],
      because: "one path segment")
  }

  func testAnUnknownGateIsRefused() {
    assertRefused(
      [
        "-pizco.script", "respond-only", "-pizco.case", "a", "-pizco.storage", "s",
        "-pizco.gate", "C",
      ],
      because: "is not one of")
  }

  /// The three scripts, and what each of them does to the one intended addition.
  func testTheScriptsPlayTheTurnsTheDeathTestAssertsOn() {
    XCTAssertEqual(TestLaunch.steps(.callThenRespond).count, 2)
    XCTAssertEqual(TestLaunch.steps(.respondOnly).count, 1)
    XCTAssertEqual(TestLaunch.steps(.callSameRequestId).count, 2)
    XCTAssertEqual(TestLaunch.operationKey, "add_item:death-request")
    XCTAssertGreaterThan(
      TestLaunch.quantity, 10,
      "the scripted quantity must be above ShoppingPolicy's threshold so the write is confirmed")
  }

  func testTheNamespaceIsOneDirectoryUnderTheAppsOwnStorage() throws {
    let configuration = try XCTUnwrap(
      TestLaunch.parse([
        "-pizco.script", "respond-only", "-pizco.case", "a", "-pizco.storage", "death-a",
      ]))
    let directory = TestLaunch.storeDir(configuration)
    XCTAssertEqual(directory.lastPathComponent, "death-a")
    XCTAssertEqual(directory.deletingLastPathComponent().lastPathComponent, "ns")
    XCTAssertTrue(
      directory.path.hasPrefix(SessionModel.defaultStorageDirectory().path),
      "\(directory.path) must live under the app's own storage root")
  }

  /// `prepareNamespace` clears only when the launch asked for it. The relaunches of a case must
  /// find the namespace exactly as the kill left it, or the death test would prove nothing.
  func testPrepareNamespaceClearsOnlyWhenTheLaunchAskedForIt() throws {
    let base = [
      "-pizco.script", "call-then-respond", "-pizco.case", "a", "-pizco.storage",
      "unit-\(UUID().uuidString.prefix(8))",
    ]
    let relaunch = try XCTUnwrap(TestLaunch.parse(base))
    let directory = TestLaunch.storeDir(relaunch)
    addTeardownBlock { try? FileManager.default.removeItem(at: directory) }
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    let marker = directory.appendingPathComponent("marker")
    try Data("survives".utf8).write(to: marker)

    TestLaunch.prepareNamespace(relaunch)
    XCTAssertTrue(
      FileManager.default.fileExists(atPath: marker.path),
      "a launch without -pizco.freshNamespace must never clear the namespace")

    let fresh = try XCTUnwrap(TestLaunch.parse(base + ["-pizco.freshNamespace"]))
    TestLaunch.prepareNamespace(fresh)
    XCTAssertFalse(
      FileManager.default.fileExists(atPath: marker.path),
      "-pizco.freshNamespace must clear the namespace it names")
  }

  private func assertRefused(
    _ arguments: [String],
    because fragment: String,
    file: StaticString = #filePath,
    line: UInt = #line
  ) {
    do {
      _ = try TestLaunch.parse(arguments)
      XCTFail("\(arguments) must be refused", file: file, line: line)
    } catch let error as TestLaunch.LaunchError {
      XCTAssertTrue(
        error.message.contains(fragment), "\(error.message)", file: file, line: line)
    } catch {
      XCTFail("unexpected \(error)", file: file, line: line)
    }
  }
}
