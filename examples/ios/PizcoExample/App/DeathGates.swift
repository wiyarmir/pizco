#if DEBUG

  import Foundation
  import PizcoSwift
  import SwiftUI

  //
  //  DeathGates.swift — the two death gates (design §4.3 and §5) and the nodes the XCUITest cases
  //  read them through.
  //
  //  A gate is a point inside `add_item` at which the tool publishes a readiness node and then
  //  suspends **for ever**. Nothing releases it: the only way out is the death of the process,
  //  which is the event under test. The readiness node is what makes the termination precise — the
  //  test never sleeps hoping the app got far enough.
  //
  //  Gate A is `beforeCommit`. That is the point design §4.3 asks for — "after core has persisted
  //  the unresolved write and before the domain effect" — because `TurnEngine.executeAction`
  //  persists the action record as `Started` with the run in `EXECUTING`, and only then invokes the
  //  tool (R-176); the same core runs inside the XCFramework, so nothing here re-proves it. Gate B
  //  is `afterCommit`: the item and its ledger entry are on disk in one document write, and the
  //  tool has not yet returned success to core.
  //

  /// A token minted once per process (design §4.3).
  ///
  /// It is the only evidence available from outside that a relaunch really is a **new** process: a
  /// relaunch that reported the same token never died.
  enum ProcessInstance {
    /// Lazily minted, which in a process that launches the app is its launch.
    static let token = UUID().uuidString
  }

  /// The live counters and the readiness flag the XCUITest cases read off the screen.
  @MainActor
  final class DeathGates: ObservableObject {
    static let shared = DeathGates()

    /// The readiness identifier currently published, or nil before a gate is reached.
    @Published private(set) var ready: String?

    /// The configuration this process is actually running, as `<script>/<case>/<gate>/<storage>`.
    ///
    /// It exists because a launch's arguments are easy to lose without anything looking wrong; the
    /// launcher asserts this node against what it asked for, so that failure is loud (R-177).
    @Published private(set) var configuration = "none"

    /// How many requests the scripted adapter has been given in this process.
    @Published private(set) var requests = 0

    /// How many times `add_item` has actually been **entered** in this process.
    ///
    /// This is the invocation count design §5 step 6 turns on: a retry of the same operation key
    /// executes the tool once where the first attempt did not happen (gate A) and never enters it
    /// at all where core deduplicates against the resolved success (gate B).
    @Published private(set) var executions = 0

    private init() {}

    /// The accessibility identifier of a gate's readiness node.
    nonisolated static func tag(caseName: String, gate: TestLaunch.Gate) -> String {
      "gate.ready.\(caseName).\(gate.rawValue)"
    }

    func recordRequest() { requests += 1 }

    /// A fresh process starts at zero; so does a fresh configuration within one.
    func reset(_ configuration: TestLaunch.Configuration) {
      self.configuration = TestLaunch.describe(configuration)
      ready = nil
      requests = 0
      executions = 0
    }

    func recordExecution() { executions += 1 }

    func publishReady(_ tag: String) { ready = tag }

    /// `ToolHooks` that count every entry into `add_item` and, when the configuration names one,
    /// stop it for ever at that gate. The count is kept even with no gate: step 6 launches without
    /// one and the count is exactly what it asserts.
    func hooks(_ configuration: TestLaunch.Configuration) -> any ToolHooks {
      GateHooks(
        gate: configuration.gate,
        tag: configuration.gate.map { DeathGates.tag(caseName: configuration.caseName, gate: $0) })
    }
  }

  private struct GateHooks: ToolHooks {
    let gate: TestLaunch.Gate?
    let tag: String?

    func beforeCommit(_ input: AddItemInput, _ context: ToolContext) async throws {
      await MainActor.run { DeathGates.shared.recordExecution() }
      if gate == .A { await park() }
    }

    func afterCommit(_ input: AddItemInput, _ context: ToolContext) async throws {
      if gate == .B { await park() }
    }

    /// Publishes the readiness node and suspends for ever. Not a sleep and not a poll: the
    /// continuation is never resumed, so the only thing that ends this task is the death of the
    /// process.
    private func park() async {
      guard let tag else { return }
      await MainActor.run { DeathGates.shared.publishReady(tag) }
      await withUnsafeContinuation { (_: UnsafeContinuation<Void, Never>) in }
    }
  }

  /// The nodes the death test reads, drawn at the bottom of the screen:
  /// - `process.instance`: the token this process minted. A relaunch that reports the same token
  ///   never died.
  /// - `launch.config`: the configuration this process is running, which the launcher checks
  ///   against the arguments it passed (R-177).
  /// - `script.requests`: how many requests the scripted adapter has been given (design §5 step 5).
  /// - `tool.executions`: how many times `add_item` was entered in this process (step 6).
  /// - `action.deduplicated`: how many `actionDeduplicated` events core has emitted for the current
  ///   operation. Step 6 names that event, and the invocation count beside it is a consequence of
  ///   it rather than the event itself, so both are asserted.
  /// - the gate readiness node, whose *identifier* carries the case and gate, so waiting for it
  ///   cannot be satisfied by the other case's gate.
  struct DeathTestNodes: View {
    @ObservedObject var model: SessionModel
    @ObservedObject private var gates = DeathGates.shared

    init(model: SessionModel) { self.model = model }

    var body: some View {
      VStack(alignment: .leading, spacing: 2) {
        Text(ProcessInstance.token).accessibilityIdentifier("process.instance")
        Text(gates.configuration).accessibilityIdentifier("launch.config")
        Text("\(gates.requests)").accessibilityIdentifier("script.requests")
        Text("\(gates.executions)").accessibilityIdentifier("tool.executions")
        Text("\(deduplicated)").accessibilityIdentifier("action.deduplicated")
        if let ready = gates.ready {
          Text("ready").accessibilityIdentifier(ready)
        }
      }
    }

    private var deduplicated: Int {
      model.collectedEvents.filter {
        if case .actionDeduplicated = $0.kind { return true }
        return false
      }
      .count
    }
  }

#endif
