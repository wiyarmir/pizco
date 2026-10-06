import Foundation
import PizcoSwift

#if PIZCO_EMBEDDED
  import PizcoLlama
#endif

//
//  SessionModel.swift — everything the app needs to run one `Session`, and the only thing the
//  views talk to. The twin of the Android example's `SessionOwner`.
//

/// What the screen is showing. The twin of the Android example's `Phase`.
enum Phase: Equatable {
  case idle
  /// `runId` is nil between admission and the run's first event.
  case running(runId: String?)
  case awaitingConfirmation(prompt: String, actionKey: String, toolName: String, quantity: Int?)
  /// The run ended by asking the user something; the next `send` is the answer.
  case awaitingInput(question: String)
  /// `operationKey` is the host's own key for the barrier's action — `add_item:<request_id>` — or
  /// nil when this app cannot key it (R-133 refuses to answer from the ledger in that case).
  case recoveryRequired(actionKey: String, toolName: String, operationKey: String?)
  case failed(code: String, message: String)
  /// The model was torn down; no further operation will be admitted.
  case closed

  /// The value the `phase.kind` node carries, spelled exactly as the Android twin spells it so one
  /// death-test script reads both screens.
  var kind: String {
    switch self {
    case .idle: return "Idle"
    case .running: return "Running"
    case .awaitingConfirmation: return "AwaitingConfirmation"
    case .awaitingInput: return "AwaitingInput"
    case .recoveryRequired: return "RecoveryRequired"
    case .failed: return "Failed"
    case .closed: return "Closed"
    }
  }
}

/// What an operation call did, returned synchronously — it is never the operation's result.
enum OperationStart: Equatable {
  case started
  /// Another operation holds the admission slot, or the model was closed, or the call is invalid
  /// on its face. Core was not touched either way.
  case refused(String)
}

/// Which model the session runs over.
enum AdapterConfiguration: Equatable, Sendable {
  case none
  case http(baseUrl: String, model: String, apiKey: String?)
  /// Embedded llama.cpp. Only a device build can honour it; a build without `PIZCO_EMBEDDED`
  /// reports it as an adapter failure rather than pretending to load a model (R-152/R-185).
  case llama(modelPath: String, constrained: Bool)
}

/// An adapter and the resources it owns. `close` is `async` because releasing a `LlamaEngine`
/// waits for the native loop to leave.
struct AdapterHandle {
  let adapter: ModelAdapter
  let identity: String
  let close: @Sendable () async -> Void
}

/// How the model is built. The app uses `defaultAdapterFactory`; the death tests and the embedded
/// subset substitute their own, which is the only seam either needs.
typealias AdapterFactory = @Sendable (AdapterConfiguration) async throws -> AdapterHandle

/// An adapter that answers nothing, so an unconfigured app still opens, runs and shows a result.
private struct NoModelAdapter: PizcoModelAdapter {
  func generate(_ request: HostModelRequest, emitter: any Emitter) async {
    _ = await emitter.fail(
      code: "no_model",
      message: "no model is configured; open Settings and pick one",
      retryable: false)
  }
}

let defaultAdapterFactory: AdapterFactory = { configuration in
  switch configuration {
  case .none:
    return AdapterHandle(
      adapter: ModelAdapter.host(NoModelAdapter(), identity: "no-model"),
      identity: "no-model",
      close: {})
  case .http(let baseUrl, let model, let apiKey):
    let adapter = try ModelAdapter.http(baseUrl: baseUrl, model: model, apiKey: apiKey)
    return AdapterHandle(
      adapter: adapter,
      identity: "openai-chat:\(model)@\(baseUrl)",
      close: { adapter.close() })
  case .llama(let modelPath, let constrained):
    #if PIZCO_EMBEDDED
      let engine = try await LlamaEngine.load(LlamaConfig(modelPath: modelPath))
      let llama = await engine.adapter(constrained: constrained)
      return AdapterHandle(
        adapter: llama.modelAdapter(),
        identity: llama.identity,
        close: { try? await engine.close() })
    #else
      throw AdapterFailure(
        "this build does not link PizcoLlama; the engine has no iOS Simulator slice (R-152)")
    #endif
  }
}

struct AdapterFailure: Error, CustomStringConvertible {
  let message: String
  init(_ message: String) { self.message = message }
  var description: String { message }
}

/// Everything the model is built from. The app's own values are the defaults; the death test's
/// launch configuration and the embedded subset each replace exactly what they need.
struct SessionDeps {
  var storeDir: URL
  var sessionId: String = "default"
  var adapterConfiguration: AdapterConfiguration = .none
  var adapterFactory: AdapterFactory = defaultAdapterFactory
  var toolHooks: any ToolHooks = NoHooks()
  /// The budgets every run of this session is bounded by. The app's default is core's own; the
  /// device subset replaces it with a deadline measured on a phone, because core's 60 s default is
  /// a hosted model's figure and truncates an embedded run that was going to finish (R-214, R-218).
  var budgets: Budgets = Budgets()
}

/// Owns the repository, the store, the adapter and the `Session`, and publishes what the screen
/// draws.
///
/// ## One admission slot, one mechanism
///
/// Every operation — `send`, `resume`, `recover`, `reconcile`, `recreateSession`, `applySettings`
/// — competes for a single `activeOperation` task. The slot needs no lock at all: the model is
/// `@MainActor`, so claiming and releasing it happen in one isolation domain, which is the
/// coarse-grained confinement the concurrency agreement asks for where state has a natural owner.
@MainActor
final class SessionModel: ObservableObject {

  // What the screen draws.
  @Published private(set) var phase: Phase = .idle
  @Published private(set) var items: [Item] = []
  @Published private(set) var ledgerCount: Int = 0
  @Published private(set) var streamedText: String = ""
  @Published private(set) var terminalText: String?
  @Published private(set) var revision: Int64?
  @Published private(set) var adapterIdentity: String = ""
  @Published private(set) var busyRefusals: Int = 0
  @Published private(set) var lastRefusal: String?
  /// The code of the last `RunResult` **core** returned — `completed`, `awaiting_confirmation`,
  /// `recovery_required`, a `failed` result's own failure code. It is kept apart from `phase`
  /// because the two answer different questions, and `invalid_resume` is exactly the case where
  /// they differ: core refused before generating and the barrier is untouched (design §5 step 5,
  /// R-178).
  @Published private(set) var lastResultCode: String?
  /// The last `RunResult` core returned, whole. `lastResultCode` is only its *code*, and a failed
  /// result carries the failure's own code rather than the word "failed", so a caller that has to
  /// tell a host-side failure from any other terminal — the device subset's reusability element does
  /// (R-216) — cannot get that from the string.
  @Published private(set) var lastResult: RunResult?
  /// The kind of the last recovery resolution **this app applied** — `succeeded`, `didNotHappen`
  /// or `abort` — and the JSON that resolution carried, or nil for one that carries none.
  ///
  /// They are published because "the barrier was cleared and the run completed" is the same
  /// observation for either answer: a `succeeded` that minted an empty output and a `didNotHappen`
  /// both end `completed` with the same item and ledger counts. Which resolution was applied, and
  /// what it carried, is the fact design §5 step 5 actually turns on, so it is stated.
  @Published private(set) var lastResolutionKind: String?
  @Published private(set) var lastResolutionOutputJson: String?
  /// The output the newest ledger entry stored, which is what a `succeeded` resolution must carry
  /// verbatim (design §4.1, R-133).
  @Published private(set) var lastLedgerOutputJson: String?

  private let deps: SessionDeps
  private var list: ShoppingList?
  private var store: FileSessionStore?
  private var session: Session?
  private var handle: AdapterHandle?
  private var activeOperation: Task<Void, Never>?
  /// The run the slot's operation is streaming, while it is streaming one. It is what `cancel`
  /// cancels; the task around it is only the consumer (R-219).
  private var activeStream: RunStream?
  /// Completed once the repository is loaded and the adapter installed. Every admitted operation
  /// awaits it before touching core, which is the ordering the slot cannot express.
  private var initialOpen: Task<Void, Never>?
  private var ready = false

  /// Events of the current operation, for the nodes the death test reads. Bounded to the window
  /// below so a long run cannot grow it without limit.
  @Published private(set) var collectedEvents: [Event] = []

  init(deps: SessionDeps) {
    self.deps = deps
    initialOpen = Task { [weak self] in await self?.open() }
  }

  // MARK: - Startup

  private func open() async {
    let directory = deps.storeDir
    let observer: @Sendable (ListSnapshot) -> Void = { [weak self] snapshot in
      Task { @MainActor [weak self] in self?.publish(snapshot) }
    }
    do {
      try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
      let list = try await ShoppingList.open(directory: directory, observer: observer)
      self.list = list
      publish(await list.snapshot)
    } catch {
      phase = .failed(code: "repository_corrupt", message: "\(error)")
      return
    }
    do {
      try await installAdapter(deps.adapterConfiguration)
    } catch {
      phase = .failed(code: "adapter_error", message: "\(error)")
      return
    }
    store = FileSessionStore(directory: directory)
    ready = true
    await replaceSession()
  }

  private func installAdapter(_ configuration: AdapterConfiguration) async throws {
    let fresh = try await deps.adapterFactory(configuration)
    let displaced = handle
    handle = fresh
    adapterIdentity = fresh.identity
    await displaced?.close()
  }

  /// Replaces only the `Session` — same id, same store, same adapter, same repository, same policy
  /// and registry — and opens it.
  private func replaceSession() async {
    guard let store, let list, let handle else { return }
    do {
      let fresh = try Session(
        id: deps.sessionId,
        config: SessionConfig(instructions: ShoppingInstructions.text, budgets: deps.budgets),
        adapter: handle.adapter,
        tools: [AddItemTool(list: list, hooks: deps.toolHooks), ListItemsTool(list: list)],
        policy: ShoppingPolicy(),
        store: store
      )
      session = fresh
      let outcome = await fresh.open()
      switch outcome.result {
      case .opened(let snapshot):
        revision = snapshot?.revision
        phase = derivedPhase(for: snapshot)
      default:
        phase = .failed(code: "store_error", message: "\(outcome.result)")
      }
    } catch {
      phase = .failed(code: "create_failed", message: "\(error)")
    }
  }

  // MARK: - Operations

  func send(_ text: String) -> OperationStart {
    admit { [weak self] in
      guard let self, let session = self.session else { return }
      await self.runOperation { await session.run(text) }
    }
  }

  func resume(_ decision: ConfirmationDecision) -> OperationStart {
    admit { [weak self] in
      guard let self, let session = self.session else { return }
      await self.runOperation { await session.resume(decision) }
    }
  }

  func recover(actionKey: String, resolution: RecoveryResolution) -> OperationStart {
    admit { [weak self] in
      guard let self, let session = self.session else { return }
      self.publish(resolution)
      await self.runOperation {
        await session.recover(actionKey: actionKey, resolution: resolution)
      }
    }
  }

  /// Resolves an uncertain write from the app's own domain evidence, which is the ledger and
  /// nothing else (R-133, design §4.1): the entry and the item commit in one document write, so an
  /// entry for the barrier's operation key **is** the proof the effect happened, and its absence is
  /// the proof it did not.
  ///
  /// Refused when the barrier names an action this app cannot key, because minting either
  /// resolution then would be minting evidence.
  func recoverFromLedger(actionKey: String, operationKey: String?) -> OperationStart {
    guard let operationKey, let list else {
      return refuse(
        "invalid_argument: \(actionKey) names no add_item request_id, so the ledger cannot answer "
          + "for it; resolve it explicitly instead")
    }
    return admit { [weak self] in
      guard let self, let session = self.session else { return }
      let entry = await list.entry(forOperationKey: operationKey)
      let resolution: RecoveryResolution
      if let entry, let output = try? JSONValue(jsonString: entry.outputJson) {
        resolution = .succeeded(output: output)
      } else {
        resolution = .didNotHappen(message: "the ledger holds no entry for \(operationKey)")
      }
      self.publish(resolution)
      await self.runOperation {
        await session.recover(actionKey: actionKey, resolution: resolution)
      }
    }
  }

  func recreateSession() -> OperationStart {
    admit { [weak self] in await self?.replaceSession() }
  }

  /// Reconfigures the model and rebuilds the `Session` over the same store, repository, registry
  /// and policy.
  func applySettings(_ configuration: AdapterConfiguration) -> OperationStart {
    admit { [weak self] in
      guard let self else { return }
      do {
        try await self.installAdapter(configuration)
      } catch {
        self.phase = .failed(code: "adapter_error", message: "\(error)")
        return
      }
      await self.replaceSession()
    }
  }

  /// Cancels the operation in the slot and waits for it. Never used by the death tests, which kill
  /// the process instead.
  func cancel() async {
    requestCancel()
    await activeOperation?.value
  }

  /// Requests cancellation and returns at once.
  ///
  /// `await`ing a `Task<Void, Never>` cannot itself be cancelled or timed out, so a caller that
  /// must not wait forever — the device subset cancels a **native** decode loop — requests the
  /// cancel here and then waits for `isIdle` under its own bound (R-207). A loop that never exits
  /// is then a contract element the record states, not a suite that hangs.
  ///
  /// What is cancelled is the **run**, through its own `RunStream`. Cancelling the consuming task
  /// instead cancels nothing in core: leaving a `RunStream` is documented as not cancelling, so the
  /// task's own cancellation only ended the iteration and made `outcome` report `.cancelled` while
  /// core carried on generating (R-219). An operation that holds no run — the initial open, a
  /// settings change, a session replacement — has nothing but its task to cancel, and that is what
  /// it gets.
  func requestCancel() {
    if let activeStream {
      activeStream.cancel()
    } else {
      activeOperation?.cancel()
    }
  }

  /// Whether the admission slot is empty. A test seam — the app never waits for an operation —
  /// and the condition a bounded wait in the device subset polls.
  var isIdle: Bool { activeOperation == nil }

  /// Cancels the operation in the slot and releases the adapter. Idempotent.
  func shutDown() async {
    phase = .closed
    let running = activeOperation
    activeOperation = nil
    // The run first, then its consumer: `Session.close()` waits for the active run, so a task
    // cancelled while core is still generating would leave this awaiting a close that cannot
    // return (R-219).
    activeStream?.cancel()
    running?.cancel()
    await running?.value
    await session?.close()
    // Read the handle *after* the cancelled operation has left, so an `applySettings` racing this
    // cannot leave the engine it installed loaded for the life of the process.
    let installed = handle
    handle = nil
    await installed?.close()
  }

  // MARK: - The slot

  private func admit(_ body: @escaping @MainActor @Sendable () async -> Void) -> OperationStart {
    if case .closed = phase {
      return refuse("closed: the session model was shut down")
    }
    guard activeOperation == nil else {
      busyRefusals += 1
      lastRefusal = "busy: another operation is already running"
      return .refused("busy")
    }
    let task = Task { @MainActor [weak self] in
      await self?.initialOpen?.value
      // The repository or the adapter failed to open; the phase already names the failure and core
      // was never opened, so there is nothing an operation could do but hide it.
      guard let self, self.ready else { return }
      await body()
      self.activeOperation = nil
    }
    activeOperation = task
    return .started
  }

  private func refuse(_ message: String) -> OperationStart {
    lastRefusal = message
    return .refused(message)
  }

  /// Runs one core call, streaming its events into the screen and mapping its terminal result.
  private func runOperation(_ start: @escaping @Sendable () async -> RunStream) async {
    collectedEvents = []
    streamedText = ""
    terminalText = nil
    lastResultCode = nil
    lastResult = nil
    phase = .running(runId: nil)
    let stream = await start()
    activeStream = stream
    defer { activeStream = nil }
    do {
      for try await event in stream { apply(event: event) }
    } catch {
      // The iterator only throws for a bridge failure; the outcome below is still authoritative.
      lastRefusal = "event stream ended: \(error)"
    }
    let outcome = await stream.outcome
    let snapshot = await session?.currentSnapshot
    // From here to the end is one synchronous block: the code, the result and the phase they go
    // with are one state. Written on either side of the snapshot read, the `await` handed the main
    // actor to the screen in between, which drew `invalid_resume` beside the admission's
    // `Running` (R-242).
    lastResultCode = Self.code(for: outcome.result)
    lastResult = outcome.result
    revision = snapshot?.revision
    switch outcome.result {
    // Neither of these describes a run core carried out, so the phase comes from the only
    // authority there is: core's own snapshot. `invalid_resume` changed nothing at all (R-178),
    // and a cancelled WRITE has already checkpointed `RECOVERY_REQUIRED` by the time this runs.
    case .failed(let failure) where failure?.code == "invalid_resume":
      phase = derivedPhase(for: snapshot)
    case .cancelled:
      phase = derivedPhase(for: snapshot)
    default:
      apply(result: outcome.result)
    }
  }

  private func apply(event: Event) {
    collectedEvents.append(event)
    if collectedEvents.count > SessionModel.eventWindow { collectedEvents.removeFirst() }
    switch event.kind {
    case .textDelta(let text): streamedText += text
    case .runStarted: phase = .running(runId: event.runId)
    default: break
    }
  }

  private func apply(result: RunResult) {
    switch result {
    case .completed(let text):
      terminalText = text
      phase = .idle
    case .awaitingInput(let question):
      terminalText = question
      phase = .awaitingInput(question: question)
    case .awaitingConfirmation(let pending):
      phase = pending.map(Self.confirmationPhase) ?? .idle
    case .recoveryRequired(let request):
      if let request {
        phase = .recoveryRequired(
          actionKey: request.actionKey,
          toolName: request.toolName,
          operationKey: Self.operationKey(of: request.toolName, arguments: request.argumentsJson))
      }
    case .exhausted(let limit):
      phase = .failed(code: "exhausted", message: "the run hit its \(limit) budget")
    case .failed(let failure):
      // `invalid_resume` is the one result that does not describe a run at all: core refused a
      // send before generating because the active run is paused, and it changed nothing. Mapping
      // it to `.failed` would hide the barrier whose Resolve button is drawn for that phase alone,
      // so the phase comes from core's own snapshot and the code reaches the screen through
      // `lastResultCode` (design §5 step 5, R-178).
      phase = .failed(code: failure?.code ?? "failed", message: failure?.message ?? "")
    case .cancelled, .busy, .closed, .unknown:
      break
    }
  }

  /// The phase an authoritative snapshot implies, for the two moments that have no `RunResult` to
  /// map: after `Session.open()` and after a refused resume.
  ///
  /// A `RECOVERY_REQUIRED` run with no unresolved record is a state the app cannot act on — there
  /// is no action key to offer Resolve for — so it is `.failed`, never `.idle`.
  private func derivedPhase(for snapshot: SessionSnapshot?) -> Phase {
    guard let snapshot else { return .idle }
    let state = try? JSONValue(jsonString: snapshot.stateJson)
    let activeRun = state?["activeRun"]
    if activeRun?["phase"]?.stringValue == "RECOVERY_REQUIRED" {
      let key = activeRun?["recoveryActionKey"]?.stringValue
      // `reconcileAddressable == false` is the active run's own records; the historical ones
      // belong to `reconcile`, not to the barrier this run is paused at.
      let active = snapshot.unresolvedActions.filter { !$0.reconcileAddressable }
      guard let barrier = active.first(where: { $0.actionKey == key }) ?? active.last else {
        return .failed(
          code: "recovery_state_mismatch",
          message: "the run is paused at a recovery barrier but names no unresolved action")
      }
      return .recoveryRequired(
        actionKey: barrier.actionKey,
        toolName: barrier.toolName,
        operationKey: Self.operationKey(
          of: barrier.toolName, arguments: barrier.argumentsJson))
    }
    if let pending = snapshot.pendingConfirmation { return Self.confirmationPhase(pending) }
    return .idle
  }

  private func publish(_ snapshot: ListSnapshot) {
    items = snapshot.items
    ledgerCount = snapshot.ledger.count
    lastLedgerOutputJson = snapshot.ledger.last?.outputJson
  }

  /// Records the resolution that is about to be handed to core. It survives the operation: what
  /// was applied is still the answer after the run completes and the barrier is gone.
  private func publish(_ resolution: RecoveryResolution) {
    switch resolution {
    case .succeeded(let output):
      lastResolutionKind = "succeeded"
      lastResolutionOutputJson = output.jsonString
    case .didNotHappen:
      lastResolutionKind = "didNotHappen"
      lastResolutionOutputJson = nil
    case .abort:
      lastResolutionKind = "abort"
      lastResolutionOutputJson = nil
    }
  }

  // MARK: - Small pure helpers

  private static func confirmationPhase(_ pending: PendingConfirmation) -> Phase {
    .awaitingConfirmation(
      prompt: pending.prompt,
      actionKey: pending.actionKey,
      toolName: pending.toolName,
      quantity: (try? JSONValue(jsonString: pending.argumentsJson))?["quantity"]?.integerValue
        .map(Int.init)
    )
  }

  /// The `AddItemTool` operation key for a record the caller already holds (R-128).
  static func operationKey(of toolName: String, arguments: String) -> String? {
    guard toolName == "add_item",
      let parsed = try? JSONValue(jsonString: arguments),
      let requestId = parsed["request_id"]?.stringValue
    else { return nil }
    return addItemOperationKey(requestId: requestId)
  }

  static func code(for result: RunResult) -> String {
    switch result {
    case .completed: return "completed"
    case .awaitingInput: return "awaiting_input"
    case .awaitingConfirmation: return "awaiting_confirmation"
    case .exhausted: return "exhausted"
    case .failed(let failure): return failure?.code ?? "failed"
    case .recoveryRequired: return "recovery_required"
    case .busy: return "busy"
    case .cancelled: return "cancelled"
    case .closed: return "closed"
    case .unknown(let name): return name
    }
  }

  /// How many events the model keeps. The death test reads counts off them, not a transcript.
  static let eventWindow = 256

  /// The app's own storage root: Application Support, as design §4.3 names it.
  nonisolated static func defaultStorageDirectory() -> URL {
    let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
    return base.appendingPathComponent("pizco", isDirectory: true)
  }
}
