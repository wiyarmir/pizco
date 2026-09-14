import Foundation
import PizcoScripted
@testable import PizcoSwift

// MARK: - Store

/// An in-memory `PizcoSessionStore`, written the way the protocol requires: compare and write
/// happen inside one actor call per session id, so two callers cannot both see the same revision
/// and both store (R-90 — the facade cannot detect a store that loses that race).
actor InMemoryStore: PizcoSessionStore {
  private struct Row {
    var revision: Int64
    var state: String
  }

  private var rows: [String: Row] = [:]
  private(set) var loads = 0
  private(set) var writes = 0

  func load(_ sessionId: String) async throws -> LoadResult {
    loads += 1
    guard let row = rows[sessionId] else { return .missing }
    return .found(revision: row.revision, stateJson: row.state)
  }

  func compareAndSet(
    _ sessionId: String,
    expectedRevision: Int64?,
    state: String
  ) async throws -> CasResult {
    let current = rows[sessionId]
    guard current?.revision == expectedRevision else {
      return .conflict(currentRevision: current?.revision, currentStateJson: current?.state)
    }
    let next = (expectedRevision ?? 0) + 1
    rows[sessionId] = Row(revision: next, state: state)
    writes += 1
    return .stored(newRevision: next)
  }

  func storedState(_ sessionId: String) -> JSONValue? {
    rows[sessionId].flatMap { try? JSONValue(jsonString: $0.state) }
  }
}

// MARK: - Tool

/// What a `TestTool` was asked to do.
actor ToolRecorder {
  private(set) var inputs: [JSONValue] = []
  private(set) var idempotencyKeys: [String] = []
  private(set) var validations: [JSONValue] = []
  private(set) var observedCancellation = false
  private(set) var started = 0

  func recordValidation(_ input: JSONValue) { validations.append(input) }

  func recordStart(_ input: JSONValue, _ context: ToolContext) {
    inputs.append(input)
    idempotencyKeys.append(context.idempotencyKey)
    started += 1
  }

  func recordCancellation() { observedCancellation = true }

  var executions: Int { inputs.count }
}

/// A `PizcoTool` whose three methods are supplied by the test.
final class TestTool: PizcoTool {
  let definition: ToolDefinition
  let recorder = ToolRecorder()

  private let validateRule: @Sendable (JSONValue) -> ValidationResult
  private let keyRule: @Sendable (JSONValue) -> String?
  private let body: @Sendable (JSONValue, ToolContext, ToolRecorder) async throws -> JSONValue

  init(
    name: String = "swift_echo",
    version: Int = 1,
    kind: ToolKind = .write,
    schema: JSONValue = TestTool.textSchema,
    validate: @escaping @Sendable (JSONValue) -> ValidationResult = { _ in .valid },
    operationKey: @escaping @Sendable (JSONValue) -> String? = { _ in nil },
    body: @escaping @Sendable (JSONValue, ToolContext, ToolRecorder) async throws -> JSONValue = {
      input, _, _ in input
    }
  ) {
    definition = ToolDefinition(
      name: name,
      version: version,
      description: "echoes its input",
      kind: kind,
      inputSchema: schema
    )
    validateRule = validate
    keyRule = operationKey
    self.body = body
  }

  static let textSchema = JSONValue.object([
    "type": .string("object"),
    "properties": .object(["text": .object(["type": .string("string")])]),
    "required": .array([.string("text")]),
  ])

  static let keyedSchema = JSONValue.object([
    "type": .string("object"),
    "properties": .object([
      "text": .object(["type": .string("string")]),
      "key": .object(["type": .string("string")]),
    ]),
    "required": .array([.string("text"), .string("key")]),
  ])

  func validate(_ input: JSONValue) -> ValidationResult { validateRule(input) }

  func operationKey(_ input: JSONValue) -> String? { keyRule(input) }

  func execute(_ input: JSONValue, context: ToolContext) async throws -> JSONValue {
    await recorder.recordStart(input, context)
    return try await body(input, context, recorder)
  }
}

// MARK: - Fixtures

/// Everything one consumer test needs, kept alive together.
struct Fixture: Sendable {
  let session: Session
  let scripted: ScriptedAdapter
  let adapter: ModelAdapter
  let store: InMemoryStore
  let tools: [TestTool]

  var tool: TestTool { tools[0] }
}

func makeFixture(
  id: String = "s-\(UUID().uuidString)",
  steps: [ScriptedStep],
  tools: [TestTool] = [],
  policy: (any PizcoPolicy)? = nil,
  budgets: Budgets = Budgets(maxTurns: 6, maxToolCalls: 6, maxRepairs: 2, wallDeadlineMillis: 20_000)
) throws -> Fixture {
  let scripted = ScriptedAdapter(steps)
  let adapter = scripted.makeAdapter()
  let store = InMemoryStore()
  let session = try Session(
    id: id,
    config: SessionConfig(instructions: "be brief", budgets: budgets),
    adapter: adapter,
    tools: tools,
    policy: policy,
    store: store
  )
  return Fixture(
    session: session, scripted: scripted, adapter: adapter, store: store, tools: tools)
}

/// Collects a whole run's events, in order.
func collect(_ stream: RunStream) async throws -> [Event] {
  var events: [Event] = []
  for try await event in stream { events.append(event) }
  return events
}

/// A one-shot signal, so a test can wait for a tool to have started without sleeping blindly.
actor Gate {
  private var open = false
  private var waiters: [CheckedContinuation<Void, Never>] = []

  /// Whether it has been signalled, for a test that polls instead of parking.
  var isOpen: Bool { open }

  func signal() {
    guard !open else { return }
    open = true
    let pending = waiters
    waiters = []
    for waiter in pending { waiter.resume() }
  }

  func wait() async {
    if open { return }
    await withCheckedContinuation { waiters.append($0) }
  }
}

/// Polls until `condition` holds or the deadline passes; returns whether it held.
func eventually(
  timeout: Duration = .seconds(10),
  _ condition: @Sendable () async -> Bool
) async -> Bool {
  let deadline = ContinuousClock.now + timeout
  while ContinuousClock.now < deadline {
    if await condition() { return true }
    try? await Task.sleep(for: .milliseconds(10))
  }
  return await condition()
}

/// Runs `work` against a deadline; returns whether it finished in time. Used where the point of
/// the test is that something ends *promptly*, not merely eventually.
///
/// `work` runs in a task of its own that this function does not wait for: a `work` that never
/// returns must fail the assertion, not hang the suite.
func finishes(
  within timeout: Duration = .seconds(1),
  _ work: @escaping @Sendable () async -> Void
) async -> Bool {
  let done = Gate()
  Task {
    await work()
    await done.signal()
  }
  return await eventually(timeout: timeout) { await done.isOpen }
}

extension Event {
  var isTextDelta: Bool {
    if case .textDelta = kind { return true }
    return false
  }

  var textDeltaValue: String? {
    if case .textDelta(let text) = kind { return text }
    return nil
  }

  var finishedOutcome: RunOutcome? {
    if case .runFinished(let outcome) = kind { return outcome }
    return nil
  }

  var name: String {
    switch kind {
    case .runStarted: return "runStarted"
    case .turnStarted: return "turnStarted"
    case .textDelta: return "textDelta"
    case .assistantMessage: return "assistantMessage"
    case .repairRequested: return "repairRequested"
    case .actionRejected: return "actionRejected"
    case .actionValidated: return "actionValidated"
    case .confirmationRequired: return "confirmationRequired"
    case .actionStarted: return "actionStarted"
    case .actionDeduplicated: return "actionDeduplicated"
    case .actionCompleted: return "actionCompleted"
    case .runFinished: return "runFinished"
    case .unknown(let raw): return "unknown(\(raw))"
    }
  }
}
