import Combine
import PizcoSwift
import XCTest

@testable import PizcoExample

/// `SessionModel.recoverFromLedger` — the one place the app decides what a barrier's answer is
/// (design §4.1, R-133).
///
/// The XCUITest death cases tap the same "Ask the ledger" button at both gates, so they can show
/// that *an* answer cleared the barrier; what they cannot show from the outside is that the answer
/// was built from the ledger rather than minted. That is what these cases are for. They drive a
/// **real** `Session` over the packaged framework, with the scripted adapter for the model and a
/// hook that raises `ToolError.uncertain` at each of the two gates — which is how a recovery
/// barrier is reached in one process, with no process death involved.
///
/// - Gate A (`beforeCommit`): nothing was written, so the ledger has no entry and the resolution
///   must be `didNotHappen`, carrying nothing.
/// - Gate B (`afterCommit`): the item and its ledger entry are committed, so the resolution must be
///   `succeeded` carrying the entry's stored output **verbatim** — byte for byte the JSON the tool
///   itself produced, not a shape the app built at resolution time.
@MainActor
final class RecoverFromLedgerTests: XCTestCase {

  private var directory: URL!

  // `async` overrides rather than the `WithError` ones: this case is `@MainActor`, and the
  // synchronous hooks are nonisolated, so they cannot touch the directory it owns.
  override func setUp() async throws {
    directory = FileManager.default.temporaryDirectory
      .appendingPathComponent("pizco-recover-\(UUID().uuidString)", isDirectory: true)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
  }

  override func tearDown() async throws {
    try? FileManager.default.removeItem(at: directory)
  }

  func testGateA_anAbsentLedgerEntryResolvesAsDidNotHappenCarryingNothing() async throws {
    let model = try await modelStoppedAtBarrier(gate: .beforeCommit)

    XCTAssertEqual(model.ledgerCount, 0, "gate A stops before the domain effect")
    XCTAssertNil(model.lastLedgerOutputJson)
    XCTAssertNil(model.lastResolutionKind, "nothing has been resolved yet")

    try await resolveFromLedger(model)

    XCTAssertEqual(model.lastResolutionKind, "didNotHappen")
    XCTAssertNil(
      model.lastResolutionOutputJson,
      "DidNotHappen must not mint a success core never had")
    XCTAssertEqual(model.lastResultCode, "completed")
    XCTAssertEqual(model.items.count, 0)
    XCTAssertEqual(model.ledgerCount, 0, "resolving must not write anything")
  }

  func testGateB_aCommittedLedgerEntryResolvesAsSucceededCarryingItsStoredOutput() async throws {
    let model = try await modelStoppedAtBarrier(gate: .afterCommit)

    XCTAssertEqual(model.ledgerCount, 1, "gate B stops after the ledger commit")
    let stored = try XCTUnwrap(model.lastLedgerOutputJson)
    XCTAssertEqual(
      stored, #"{"accepted":{"name":"milk","quantity":12},"total":1}"#,
      "the ledger stores the tool's own success output, verbatim")

    try await resolveFromLedger(model)

    XCTAssertEqual(model.lastResolutionKind, "succeeded")
    XCTAssertEqual(
      model.lastResolutionOutputJson, stored,
      "Succeeded must carry the ledger entry's own output, not one minted at resolution time")
    XCTAssertEqual(model.lastResultCode, "completed")
    XCTAssertEqual(model.items.count, 1)
    XCTAssertEqual(model.ledgerCount, 1, "resolving must not write a second entry")
  }

  /// The barrier must name an operation this app can key, or `recoverFromLedger` refuses rather
  /// than minting either answer (R-133).
  func testABarrierThisAppCannotKeyIsRefusedWithoutTouchingCore() async throws {
    let model = try await modelStoppedAtBarrier(gate: .beforeCommit)
    guard case .recoveryRequired(let actionKey, _, _) = model.phase else {
      return XCTFail("expected a barrier, got \(model.phase)")
    }

    let start = model.recoverFromLedger(actionKey: actionKey, operationKey: nil)
    guard case .refused(let message) = start else {
      return XCTFail("expected a refusal, got \(start)")
    }
    XCTAssertTrue(message.contains("invalid_argument"), message)
    XCTAssertNil(model.lastResolutionKind, "a refused call applies no resolution")
    XCTAssertEqual(
      model.phase.kind, "RecoveryRequired", "a refused call leaves the barrier where it was")
  }

  /// A `send` refused with `invalid_resume` at the barrier publishes its code and the barrier it
  /// leaves in place as **one** state (R-242). The reader here is the screen's: it is told by
  /// `objectWillChange` and reads the model on a later main-queue turn, which is when SwiftUI
  /// renders. A code written before the snapshot read and the phase written after it were two
  /// states, because the `await` on the session actor gave that turn to the reader, and a reader
  /// woken by the code — the death test's step 5 — saw `invalid_resume` beside `Running`.
  func testARefusedSendPublishesItsCodeTogetherWithTheBarrierItLeavesInPlace() async throws {
    let model = try await modelStoppedAtBarrier(gate: .beforeCommit)
    guard case .recoveryRequired(let barrier, _, _) = model.phase else {
      return XCTFail("expected a barrier, got \(model.phase)")
    }
    let ledgerBefore = model.ledgerCount

    let probe = PublishedStateProbe()
    let refusal = expectation(description: "the refused send's code reaches a reader")
    let subscription = model.objectWillChange
      .receive(on: DispatchQueue.main)
      .sink { [weak model] _ in
        MainActor.assumeIsolated {
          guard let model, model.lastResultCode == "invalid_resume" else { return }
          probe.seen.append(model.phase)
          if probe.seen.count == 1 { refusal.fulfill() }
        }
      }
    defer { subscription.cancel() }

    XCTAssertEqual(model.send("try again"), .started)
    await fulfillment(of: [refusal], timeout: 10)

    XCTAssertEqual(
      probe.seen.map(\.kind).filter { $0 != "RecoveryRequired" }, [],
      "a reader saw invalid_resume beside a phase other than the barrier: \(probe.seen)")
    guard case .recoveryRequired(let still, _, _) = probe.seen.first else {
      return XCTFail("the first state carrying invalid_resume was \(probe.seen)")
    }
    XCTAssertEqual(still, barrier, "the refusal changed nothing in core")
    XCTAssertEqual(model.ledgerCount, ledgerBefore, "the refused send must not write anything")
  }

  // MARK: - Getting to a barrier

  fileprivate enum Gate {
    case beforeCommit
    case afterCommit
  }

  /// Runs the app's own `add_item` turn over a script and stops the write at `gate` with
  /// `ToolError.uncertain`, which is what leaves core in `RECOVERY_REQUIRED`.
  private func modelStoppedAtBarrier(gate: Gate) async throws -> SessionModel {
    let scripted = OneAddItemCall()
    let model = SessionModel(
      deps: SessionDeps(
        storeDir: directory,
        adapterFactory: { _ in
          AdapterHandle(
            adapter: ModelAdapter.host(scripted, identity: "scripted"),
            identity: "scripted",
            close: {})
        },
        toolHooks: UncertainAt(gate: gate)))

    XCTAssertEqual(model.send("add a dozen milks"), .started)
    try await waitFor("a pending confirmation") { model.phase.kind == "AwaitingConfirmation" }
    guard case .awaitingConfirmation(_, let actionKey, _, _) = model.phase else {
      throw Failure("expected a pending confirmation, got \(model.phase)")
    }
    // Quantity 12 is above `ShoppingPolicy`'s threshold, so the write really goes through a
    // confirmation — the same path the death test drives through the UI.
    XCTAssertEqual(model.resume(.approve(actionKey: actionKey)), .started)
    try await waitFor("a recovery barrier") { model.phase.kind == "RecoveryRequired" }
    XCTAssertEqual(model.lastResultCode, "recovery_required")
    return model
  }

  private func resolveFromLedger(_ model: SessionModel) async throws {
    guard case .recoveryRequired(let actionKey, let toolName, let operationKey) = model.phase else {
      throw Failure("expected a barrier, got \(model.phase)")
    }
    XCTAssertEqual(toolName, "add_item")
    XCTAssertEqual(operationKey, "add_item:r1", "the barrier names the operation the ledger keys")
    XCTAssertEqual(
      model.recoverFromLedger(actionKey: actionKey, operationKey: operationKey), .started)
    try await waitFor("the resolution to finish") { model.isIdle }
  }

  /// A bounded wait on a real condition; it fails naming what it was waiting for rather than
  /// hanging the suite.
  private func waitFor(
    _ what: String,
    timeout: Duration = .seconds(10),
    _ condition: @MainActor () -> Bool
  ) async throws {
    let deadline = ContinuousClock.now + timeout
    while ContinuousClock.now < deadline {
      if condition() { return }
      try? await Task.sleep(for: .milliseconds(5))
    }
    if condition() { return }
    throw Failure("timed out waiting for \(what)")
  }

  private struct Failure: Error, CustomStringConvertible {
    let message: String
    init(_ message: String) { self.message = message }
    var description: String { message }
  }
}

/// The script: one `add_item` call for `r1`, then plain text.
///
/// Written here rather than taken from `PizcoScripted` because declaring a second package product
/// on this test target makes Xcode build `PizcoKotlin` and `PizcoSwift` as separate dynamic
/// frameworks that each embed the static `Pizco` archive, and the host then dies on duplicate
/// Objective-C classes before a single case runs. Six lines of script are the cheaper answer.
private actor OneAddItemCall: PizcoModelAdapter {
  private var turns = 0

  nonisolated func generate(_ request: HostModelRequest, emitter: any Emitter) async {
    let first = await claimFirstTurn()
    guard first else {
      _ = await emitter.complete(ModelResponse(text: "done", finishReason: .stop))
      return
    }
    _ = await emitter.complete(
      ModelResponse(
        text: "",
        actions: [
          ModelAction(
            id: "action-r1",
            toolName: "add_item",
            arguments: .object([
              "name": .string("milk"),
              "quantity": .integer(12),
              "request_id": .string("r1"),
            ]))
        ],
        finishReason: .toolCalls))
  }

  private func claimFirstTurn() -> Bool {
    turns += 1
    return turns == 1
  }
}

/// Leaves the write's outcome unknown at one of the two gates, which is the in-process equivalent
/// of the process dying there: core records the action `Uncertain` and pauses the run in
/// `RECOVERY_REQUIRED`, exactly as it does after a death.
private struct UncertainAt: ToolHooks {
  let gate: RecoverFromLedgerTests.Gate

  func beforeCommit(_ input: AddItemInput, _ context: ToolContext) async throws {
    if gate == .beforeCommit { throw ToolError.uncertain(message: "the write may not have run") }
  }

  func afterCommit(_ input: AddItemInput, _ context: ToolContext) async throws {
    if gate == .afterCommit {
      throw ToolError.uncertain(message: "the write committed but was never acknowledged")
    }
  }
}

/// Every phase a main-queue reader saw beside `invalid_resume`, in the order it saw them.
@MainActor
private final class PublishedStateProbe {
  var seen: [Phase] = []
}
