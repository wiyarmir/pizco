import XCTest

/// Process-death recovery, black box (design §5).
///
/// This test runs in its **own** process and knows the example app only through
/// `XCUIApplication`: its launch arguments, the accessibility identifiers its screen exposes, and
/// `terminate()`. That is the point. The app is ended from outside, relaunched over the same
/// storage namespace, and every assertion afterwards is about durable evidence — core's own
/// session state as the screen reports it, and the app's ledger — rather than about anything this
/// test kept in memory across the death.
///
/// Two cases, one per gate:
/// - **A** ends the app after core has persisted the unresolved WRITE record and before the domain
///   effect. Recovery from the ledger must answer `DidNotHappen`, and the model's retry of the
///   same `request_id` must then execute exactly once.
/// - **B** ends it after the item and its ledger entry are committed and before the tool returns
///   success. Recovery must answer `Succeeded` with the stored output, and the retry must
///   deduplicate without entering the tool.
///
/// Both end with exactly one item and one ledger entry.
///
/// ## Every wait is bounded, and nothing is coordinated by sleeping
///
/// The app publishes a readiness node at each gate, so the termination happens at a point this
/// test *knows* the app reached. Every wait is `waitForExistence(timeout:)` or
/// `expectation`/`wait(for:timeout:)`; there is no `sleep` anywhere. The death is not assumed
/// either: `terminate()` is followed by a bounded wait for `.notRunning` and then an assertion on
/// `app.state`, and the relaunch must report a different `process.instance` token.
///
/// ## What an iOS run can and cannot see
///
/// XCUITest cannot reach the app's data container, so — unlike the Android twin, which reads
/// core's session document through `run-as` — the assertions here are the screen's. The screen
/// draws core's own phase, the barrier's tool and operation key, the last `RunResult` code, the
/// item and ledger counts, the scripted request count and the `ActionDeduplicated` count, which is
/// every fact design §5 names. The namespace is made fresh by the app itself, once, at the first
/// launch of a case (`-pizco.freshNamespace`, R-189).
@MainActor
final class ProcessDeathUITests: XCTestCase {

  override func setUpWithError() throws {
    continueAfterFailure = false
  }

  func testGateA_endedBeforeTheDomainEffect_recoversAsDidNotHappenAndTheRetryExecutesOnce() throws {
    try runCase(caseName: "a", gate: "A", committedAtGate: false)
  }

  func testGateB_endedAfterTheLedgerCommit_recoversAsSucceededAndTheRetryDeduplicates() throws {
    try runCase(caseName: "b", gate: "B", committedAtGate: true)
  }

  /// `committedAtGate` is the one difference between the two cases: at gate B the item and its
  /// ledger entry are already on disk when the process dies, at gate A they are not. Every
  /// expectation below is derived from it rather than branched on the gate name, so the two cases
  /// cannot drift into asserting different things.
  private func runCase(caseName: String, gate: String, committedAtGate: Bool) throws {
    // One namespace per case, unique per run, so two runs of this suite cannot share state and a
    // leftover container cannot make a case pass for the wrong reason.
    let storage = "death-\(caseName)-\(UUID().uuidString.prefix(8))"
    let committed = committedAtGate ? 1 : 0

    // ---- step 1: launch under the script, at the gate ------------------------------------
    // The *first* launch of the case clears the namespace; nothing after it does (R-189).
    var app = launch(
      script: "call-then-respond", caseName: caseName, gate: gate, storage: storage,
      freshNamespace: true)
    let firstInstance = try text(app, "process.instance")
    XCTAssertFalse(firstInstance.isEmpty, "the app must publish a process instance token")
    XCTAssertEqual(try int(app, "script.requests"), 0, "the launched process must be a fresh one")
    XCTAssertEqual(try int(app, "tool.executions"), 0, "the launched process must be a fresh one")
    XCTAssertEqual(try int(app, "item.count"), 0, "a fresh namespace holds no items")
    XCTAssertEqual(try int(app, "ledger.count"), 0, "a fresh namespace holds no ledger entries")

    // ---- step 2: send, confirm, and wait for the gate -------------------------------------
    send(app, "add a dozen milks")
    try awaitText(app, "phase.kind", equals: "AwaitingConfirmation")
    app.buttons["approve"].tap()
    let readyIdentifier = "gate.ready.\(caseName).\(gate)"
    XCTAssertTrue(
      app.staticTexts[readyIdentifier].waitForExistence(timeout: Self.gateTimeout),
      "the tool never reached \(readyIdentifier) within \(Self.gateTimeout)s; the screen says "
        + "phase=\(textOrEmpty(app, "phase.kind")) result=\(textOrEmpty(app, "result.code")) "
        + "requests=\(textOrEmpty(app, "script.requests")) "
        + "executions=\(textOrEmpty(app, "tool.executions"))")
    XCTAssertEqual(
      try int(app, "ledger.count"), committed,
      "at gate \(gate) the ledger entry is \(committedAtGate ? "" : "not ")committed yet")

    // ---- step 3: end the process, and prove it ended ---------------------------------------
    terminateAndAssertGone(app)

    // ---- step 4: relaunch over the same namespace ------------------------------------------
    app = launch(
      script: "respond-only", caseName: caseName, gate: gate, storage: storage,
      freshNamespace: false)
    let secondInstance = try text(app, "process.instance")
    XCTAssertNotEqual(
      firstInstance, secondInstance,
      "the relaunched app reports the same process instance token: it never died")

    // ---- step 5: the barrier, the refused send, and resolving from the ledger ---------------
    try awaitText(app, "phase.kind", equals: "RecoveryRequired")
    XCTAssertEqual(try text(app, "recovery.tool"), "add_item")
    XCTAssertEqual(try text(app, "recovery.key"), Self.operationKey)
    XCTAssertEqual(try int(app, "item.count"), committed)
    XCTAssertEqual(try int(app, "ledger.count"), committed)
    XCTAssertEqual(
      try int(app, "script.requests"), 0, "reopening must not have asked the model anything")

    // A send while the run is paused: core refuses it before generating
    // (`RunResult.Failed(invalid_resume)`), so no request reaches the adapter, the ledger does not
    // move, and the barrier is still there to resolve.
    send(app, "try again")
    try awaitText(app, "result.code", equals: "invalid_resume")
    XCTAssertEqual(
      try int(app, "script.requests"), 0, "the refused send must not have reached the model")
    XCTAssertEqual(
      try int(app, "tool.executions"), 0, "the refused send must not have run a tool")
    XCTAssertEqual(
      try int(app, "ledger.count"), committed, "the refused send must not change the ledger")
    XCTAssertEqual(try int(app, "item.count"), committed)
    XCTAssertEqual(
      try text(app, "phase.kind"), "RecoveryRequired",
      "the refusal changed nothing in core, so the barrier must still be offered")

    // Resolve from the app's own evidence: the ledger. Absent entry -> DidNotHappen (gate A),
    // present entry -> Succeeded with the output it stored (gate B).
    //
    // Both gates tap the same button, so "the barrier cleared and the run completed" is the same
    // observation either way — it would hold for a `Succeeded` carrying a minted empty output just
    // as well as for the real one. What the two cases actually differ in is *which* resolution the
    // app applied and what it carried, so that is read off the screen: the stored output is
    // captured here, before the resolve, and compared with what the resolution carried after it.
    let storedOutput = try text(app, "ledger.last.output")
    XCTAssertEqual(
      storedOutput != "none", committedAtGate,
      "at gate \(gate) the ledger \(committedAtGate ? "holds" : "holds no") entry to answer from")
    XCTAssertEqual(
      try text(app, "recovery.resolution"), "none",
      "no resolution has been applied yet, so the node must say so")

    app.buttons["resolve"].tap()
    app.buttons["resolve-succeeded"].tap()
    try awaitText(app, "result.code", equals: "completed")
    XCTAssertEqual(
      try text(app, "recovery.resolution"), committedAtGate ? "succeeded" : "didNotHappen",
      committedAtGate
        ? "a committed ledger entry must resolve as Succeeded"
        : "an absent ledger entry must resolve as DidNotHappen")
    XCTAssertEqual(
      try text(app, "recovery.output"), storedOutput,
      committedAtGate
        ? "Succeeded must carry the ledger entry's own stored output, not a minted one"
        : "DidNotHappen carries no output, and the ledger had none to give")
    if committedAtGate {
      XCTAssertTrue(
        storedOutput.contains("\"total\":1"),
        "the stored output must be the tool's own result: \(storedOutput)")
    }
    XCTAssertEqual(try text(app, "phase.kind"), "Idle")
    XCTAssertEqual(
      try int(app, "item.count"), committed, "gate \(gate) resolves to \(committed) item(s)")
    XCTAssertEqual(try int(app, "ledger.count"), committed)
    XCTAssertEqual(
      try int(app, "tool.executions"), 0, "resolving must not re-enter the tool")

    // ---- step 6: the model retries the same request_id, with no gate -------------------------
    terminateAndAssertGone(app)
    app = launch(
      script: "call-same-request-id", caseName: caseName, gate: nil, storage: storage,
      freshNamespace: false)
    try awaitText(app, "phase.kind", equals: "Idle")
    send(app, "add a dozen milks")
    try awaitText(app, "phase.kind", equals: "AwaitingConfirmation")
    app.buttons["approve"].tap()
    try awaitText(app, "result.code", equals: "completed")

    // The named event first (design §5 step 6), then its consequence: `ActionDeduplicated` is what
    // core emits when the retry's operation key matches a resolved success, and the tool not being
    // entered is what follows from it. Asserting only the second would pass for any reason the
    // tool failed to run.
    XCTAssertEqual(
      try int(app, "action.deduplicated"), committedAtGate ? 1 : 0,
      committedAtGate
        ? "core must have emitted ActionDeduplicated for the retry of the resolved operation"
        : "an operation that did not happen has nothing to deduplicate against")
    XCTAssertEqual(
      try int(app, "tool.executions"), committedAtGate ? 0 : 1,
      committedAtGate
        ? "the retry must deduplicate against the resolved success without entering the tool"
        : "the retry of an operation that did not happen must execute exactly once")
    XCTAssertEqual(try int(app, "item.count"), 1, "both cases end with exactly one item")
    XCTAssertEqual(try int(app, "ledger.count"), 1, "both cases end with exactly one ledger entry")
  }

  // MARK: - Driving the app

  private func launch(
    script: String,
    caseName: String,
    gate: String?,
    storage: String,
    freshNamespace: Bool
  ) -> XCUIApplication {
    let app = XCUIApplication()
    var arguments = [
      "-pizco.script", script,
      "-pizco.case", caseName,
      "-pizco.storage", storage,
    ]
    if let gate { arguments += ["-pizco.gate", gate] }
    if freshNamespace { arguments.append("-pizco.freshNamespace") }
    app.launchArguments = arguments
    app.launch()
    XCTAssertTrue(
      app.staticTexts["phase.kind"].waitForExistence(timeout: Self.launchTimeout),
      "the app's screen did not appear within \(Self.launchTimeout)s of \(script)")
    // The app must be running the configuration these arguments named, and not a previous one —
    // the iOS half of R-177's guard.
    let expected = "\(script)/\(caseName)/\(gate ?? "none")/\(storage)"
    XCTAssertEqual(
      textOrEmpty(app, "launch.config"), expected,
      "the app is running a different configuration from the one this launch asked for")
    return app
  }

  private func send(_ app: XCUIApplication, _ prompt: String) {
    let field = app.textFields["prompt"]
    XCTAssertTrue(field.waitForExistence(timeout: Self.nodeTimeout), "no prompt field")
    field.tap()
    // Clearing is explicit: the field keeps the previous prompt across a send.
    if let existing = field.value as? String, !existing.isEmpty {
      field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: existing.count))
    }
    field.typeText(prompt)
    app.buttons["send"].tap()
  }

  /// Ends the app and proves it ended — the bounded wait that makes the death real. A test that
  /// carried on without it would assert recovery against a process that never died.
  private func terminateAndAssertGone(_ app: XCUIApplication) {
    app.terminate()
    let gone = app.wait(for: .notRunning, timeout: Self.terminateTimeout)
    XCTAssertTrue(
      gone, "the app was still running \(Self.terminateTimeout)s after terminate(): \(app.state)")
    XCTAssertEqual(app.state, .notRunning, "terminate() left the app in state \(app.state)")
  }

  // MARK: - Reading the screen

  private func text(_ app: XCUIApplication, _ identifier: String) throws -> String {
    let element = app.staticTexts[identifier]
    guard element.waitForExistence(timeout: Self.nodeTimeout) else {
      XCTFail("no node with identifier \(identifier) within \(Self.nodeTimeout)s")
      throw DeathTestFailure.missingNode(identifier)
    }
    return element.label
  }

  private func textOrEmpty(_ app: XCUIApplication, _ identifier: String) -> String {
    let element = app.staticTexts[identifier]
    return element.exists ? element.label : ""
  }

  private func int(_ app: XCUIApplication, _ identifier: String) throws -> Int {
    let value = try text(app, identifier)
    guard let number = Int(value) else {
      XCTFail("\(identifier) does not hold a number: '\(value)'")
      throw DeathTestFailure.notANumber(identifier, value)
    }
    return number
  }

  /// A bounded wait for a node's label, expressed as an expectation rather than a poll loop, so
  /// nothing in this file sleeps.
  private func awaitText(
    _ app: XCUIApplication,
    _ identifier: String,
    equals expected: String,
    file: StaticString = #filePath,
    line: UInt = #line
  ) throws {
    let element = app.staticTexts[identifier]
    let predicate = NSPredicate(format: "exists == true AND label == %@", expected)
    let reached = XCTWaiter.wait(
      for: [expectation(for: predicate, evaluatedWith: element)],
      timeout: Self.conditionTimeout)
    guard reached == .completed else {
      XCTFail(
        "\(identifier) is '\(textOrEmpty(app, identifier))', not '\(expected)', after "
          + "\(Self.conditionTimeout)s",
        file: file, line: line)
      throw DeathTestFailure.timedOut(identifier, expected)
    }
  }

  private enum DeathTestFailure: Error {
    case missingNode(String)
    case notANumber(String, String)
    case timedOut(String, String)
  }

  /// What `TestLaunch` scripts, and what `AddItemTool.operationKey` makes of it (R-128).
  private static let operationKey = "add_item:death-request"

  private static let launchTimeout: TimeInterval = 30
  private static let gateTimeout: TimeInterval = 30
  private static let nodeTimeout: TimeInterval = 10
  private static let conditionTimeout: TimeInterval = 30
  private static let terminateTimeout: TimeInterval = 10
}
