import Darwin
import Foundation
import PizcoSwift
import XCTest

@testable import PizcoExample

//
//  DeviceSubset.swift — the device subset's attempt machinery (design §6.3), apart from the engine
//  it runs over.
//
//  `EmbeddedLiveTests` binds it to a real `LlamaEngine` on a phone; `DeviceSubsetDiagnosticTests`
//  binds it to a scripted adapter on the simulator, so the honesty of the records this produces —
//  every attempt written, a model-quality miss graded and reported rather than thrown — is itself
//  under test on every build (R-204). It is the twin of the Android suite's `DeviceSubset`.
//
//  ## What fails what
//
//  A **harness** failure is the suite's own: a refused admission, an engine failure, a run that
//  never finished, a record that violates the schema, a cancellation contract that did not hold.
//  Those fail the suite. A **model-quality** miss — an expected outcome the model did not reach, a
//  store predicate it did not satisfy — is recorded as `outcome: failed` with the predicate named
//  and reported in the summary, and never fails the suite: an unstated 100% model-quality threshold
//  is not what this evidence is for.
//

/// What one generation's decode loop did, in the terms design §6.4 measures. The engine's own
/// figures (R-174), in a shape the simulator build can name without linking an engine.
struct GenerationFacts: Sendable {
  var promptTokens: Int
  var tokensGenerated: Int
  var firstTokenNanos: Int64?
  var decodeNanos: Int64?
  var cancelled: Bool
}

/// What one generation did, frozen at the moment it ended.
struct GenerationSnapshot: Sendable {
  var firstVisibleOutputMillis: Double?
  var endToEndMillis: Double?
  var facts: GenerationFacts?
  /// What loading the engine for this attempt took, or nil where the binding loads nothing.
  var loadMillis: Int64?

  init(
    firstVisibleOutputMillis: Double? = nil,
    endToEndMillis: Double? = nil,
    facts: GenerationFacts? = nil,
    loadMillis: Int64? = nil
  ) {
    self.firstVisibleOutputMillis = firstVisibleOutputMillis
    self.endToEndMillis = endToEndMillis
    self.facts = facts
    self.loadMillis = loadMillis
  }
}

/// What one attempt's adapter chain offers beyond the adapter contract: the engine's own
/// per-generation facts (R-174), which the contract carries nothing about.
@MainActor
protocol DeviceEngineBinding {
  var backend: String { get }

  func configuration(for mode: AttemptMode) -> AdapterConfiguration

  /// Builds one attempt's adapter. `observer` must wrap it, so every response the model produced
  /// reaches the grading trace in the order core saw it.
  func factory(mode: AttemptMode, observer: ResponseObserver) -> AdapterFactory

  func startAttempt()

  /// This generation's figures, frozen now — before any further generation replaces them.
  func snapshot() async -> GenerationSnapshot

  /// Awaits the `ordinal`-th generation's **first sampled native token**, which is design §6.3's
  /// declared cancellation trigger. False when it never arrived within `seconds`.
  func awaitFirstToken(ordinal: Int, seconds: TimeInterval) async -> Bool

  /// Whether the engine recorded the generation it just ran as having stopped **cancelled**, or
  /// nil when it recorded no generation at all.
  func lastGenerationCancelled() async -> Bool?

  /// Runs after the model was shut down: waits for the engine to be released, stops samplers.
  func finishAttempt() async -> [String]

  func measures(generation: GenerationSnapshot, freshProcess: Bool) -> [Measure]

  /// Design §6.4's three load-close cycles, or nil where this binding loads nothing.
  func loadCloseCycles() async -> [CloseCycle]?
}

/// The whole matrix's result. `harnessFailures` is what may fail the suite, and only it.
struct DeviceSubsetReport: Sendable {
  var records: [DeviceAttempt]
  var harnessFailures: [String]

  func counts() -> [AttemptOutcome: Int] {
    var out: [AttemptOutcome: Int] = [:]
    for outcome in [AttemptOutcome.passed, .failed, .cancelled, .inconclusive] {
      out[outcome] = records.filter { $0.outcome == outcome }.count
    }
    return out
  }

  /// One line, always printed, whatever the verdict.
  func summary(_ attemptsDirectory: URL) -> String {
    let tally = counts()
    let parts = [AttemptOutcome.passed, .failed, .cancelled, .inconclusive]
      .map { "\($0.rawValue) \(tally[$0] ?? 0)" }
      .joined(separator: ", ")
    return "embedded subset: \(records.count) records under \(attemptsDirectory.path); \(parts); "
      + "harness failures \(harnessFailures.count)"
  }
}

@MainActor
final class DeviceSubset {

  static let repeats = 3
  /// R-205: how many of the repeats per mode must hold the whole cancellation contract.
  static let conclusiveRequired = 2
  /// A device generation is slow; every wait here is bounded by this.
  static let attemptSeconds: TimeInterval = 180
  /// How long "nothing arrived after the exit" is observed for.
  static let settleSeconds: TimeInterval = 0.25
  static let closeCycles = 3

  private let attemptsDirectory: URL
  private let schema: JSONValue
  private let binding: any DeviceEngineBinding
  private let scenarios: [DeviceScenario]
  private let modes: [AttemptMode]
  private let repeatCount: Int

  init(
    attemptsDirectory: URL,
    schema: JSONValue,
    binding: any DeviceEngineBinding,
    scenarios: [DeviceScenario],
    modes: [AttemptMode],
    repeatCount: Int = DeviceSubset.repeats
  ) {
    self.attemptsDirectory = attemptsDirectory
    self.schema = schema
    self.binding = binding
    self.scenarios = scenarios
    self.modes = modes
    self.repeatCount = repeatCount
  }

  /// Runs the whole matrix. Never throws for a model-quality miss, and writes every attempt's
  /// record before it grades anything.
  func run() async -> DeviceSubsetReport {
    var records: [DeviceAttempt] = []
    var harnessFailures: [String] = []
    var warmedUp: Set<AttemptMode> = []
    var attempts = 0
    for repeatIndex in 1...repeatCount {
      // Alternating mode order per repeat (design §6.1, §6.3): the order is part of the design, so
      // it is derived from the repeat index rather than left to the list's declaration order.
      let order = repeatIndex % 2 == 1 ? modes : modes.reversed()
      for mode in order {
        let warmUp = warmedUp.insert(mode).inserted
        for scenario in scenarios {
          let freshProcess = attempts == 0
          attempts += 1
          let record = await runAttempt(
            scenario: scenario, mode: mode, repeatIndex: repeatIndex, warmUp: warmUp,
            freshProcess: freshProcess)
          records.append(record)
          // The record is on disk before anything is graded against it: a run that fell over after
          // this point still leaves behind what it had actually observed (R-204).
          harnessFailures += write(record)
          harnessFailures += record.harnessFailures.map { "\(label(record)): \($0)" }
        }
      }
    }
    harnessFailures += cancellationGate(records)
    return DeviceSubsetReport(records: records, harnessFailures: harnessFailures)
  }

  private func label(_ record: DeviceAttempt) -> String {
    "\(record.scenario)/\(record.mode.rawValue)/\(record.repeatIndex)"
  }

  /// The harness gate for the cancellation scenario (R-205): at least `conclusiveRequired` of the
  /// repeats **per mode** must be conclusive and hold the whole five-element contract.
  private func cancellationGate(_ records: [DeviceAttempt]) -> [String] {
    let cancellation = records.filter { $0.cancellation != nil }
    guard !cancellation.isEmpty else { return [] }
    var out: [String] = []
    for mode in modes {
      let ofMode = cancellation.filter { $0.mode == mode }
      if ofMode.isEmpty { continue }
      let conclusive = ofMode.filter { $0.outcome != .inconclusive && holds($0) }.count
      if conclusive < Self.conclusiveRequired {
        out.append(
          "the cancellation contract held on \(conclusive) of \(ofMode.count) "
            + "\(mode.rawValue) repeats; the gate requires \(Self.conclusiveRequired)")
      }
    }
    return out
  }

  private func holds(_ record: DeviceAttempt) -> Bool {
    guard let contract = record.cancellation else { return false }
    return contract.started && contract.requested && contract.nativeExitedWithinBound
      && contract.noEventsAfterExit && contract.engineReusable
  }

  // MARK: - One attempt

  private func runAttempt(
    scenario: DeviceScenario,
    mode: AttemptMode,
    repeatIndex: Int,
    warmUp: Bool,
    freshProcess: Bool
  ) async -> DeviceAttempt {
    let namespace = FileManager.default.temporaryDirectory
      .appendingPathComponent("embedded/\(scenario.id)-\(mode.rawValue)-\(repeatIndex)")
    try? FileManager.default.removeItem(at: namespace)
    try? FileManager.default.createDirectory(at: namespace, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: namespace) }

    var failures = Failures()
    let recorder = ResponseRecorder()
    let observer = ResponseObserver(recorder: recorder)
    binding.startAttempt()

    let model = SessionModel(
      deps: SessionDeps(
        storeDir: namespace,
        sessionId: "device-\(scenario.id)",
        adapterConfiguration: binding.configuration(for: mode),
        adapterFactory: binding.factory(mode: mode, observer: observer)))
    observer.attach(model)

    var cancellation: CancellationOutcome?
    if scenario.cancellation != nil {
      cancellation = await runCancellation(model, scenario, &failures, recorder)
    } else {
      await runPrompt(model, scenario, &failures)
    }
    // The cancellation path snapshots its own generation *before* the reusability probe, which is
    // a second generation over the same adapter and would otherwise overwrite every timing and
    // every graded response on the record.
    // Written out rather than with `??`: the right-hand side of a coalescing operator is an
    // autoclosure, which cannot `await`.
    let generation: GenerationSnapshot
    if let frozen = cancellation?.snapshot {
      generation = frozen
    } else {
      generation = await binding.snapshot()
    }
    let events =
      cancellation?.events
      ?? recorder.trace(events: model.collectedEvents, dropped: dropped(model))

    let predicates = gradeStore(model, scenario.store, &failures)
    let outcome: AttemptOutcome
    if cancellation?.inconclusive == true {
      outcome = .inconclusive
    } else if !failures.all().isEmpty {
      outcome = .failed
    } else if scenario.expectedOutcome == .cancelled {
      outcome = .cancelled
    } else {
      outcome = .passed
    }
    var grades = AttemptGrades()
    do {
      grades = try GradeTrace(
        events: events,
        predicateNames: predicates.map(\.name),
        failedPredicates: predicates.filter { !$0.passed }.map(\.name),
        status: outcome.rawValue,
        terminal: model.lastResultCode
      ).graded()
    } catch {
      failures.harness.append("the grading bridge refused this attempt's trace: \(error)")
    }
    let thermal = Self.thermalState()

    await model.shutDown()
    failures.harness += await binding.finishAttempt()
    // R-175's three load-close cycles, measured once per suite run. Cycle 1 is *this* attempt's
    // own load and close, so the first attempt stays a genuine fresh-process load.
    let cycles = freshProcess ? await binding.loadCloseCycles() : nil

    return DeviceAttempt(
      scenario: scenario.id,
      mode: mode,
      repeatIndex: repeatIndex,
      warmUp: warmUp,
      outcome: outcome,
      grades: grades,
      predicates: predicates,
      cancellation: cancellation?.contract,
      device: DeviceIdentity(
        model: Self.deviceModel,
        os: Self.osVersion,
        backend: binding.backend,
        build: Self.buildConfiguration),
      thermalState: thermal,
      loadCloseCycles: cycles,
      measures: binding.measures(generation: generation, freshProcess: freshProcess),
      failures: failures.all(),
      harnessFailures: failures.harness)
  }

  /// How many events the model's bounded window has already dropped from the front.
  private func dropped(_ model: SessionModel) -> Int {
    max(0, model.eventsSeen - model.collectedEvents.count)
  }

  /// Sends the prompt, answers any confirmation the scenario declares, and grades the outcome.
  private func runPrompt(
    _ model: SessionModel,
    _ scenario: DeviceScenario,
    _ failures: inout Failures
  ) async {
    guard model.send(scenario.prompt) == .started else {
      failures.harness.append("the model refused the send")
      return
    }
    if await !awaitIdle(model) {
      failures.harness.append("the run did not finish within \(Self.attemptSeconds)s")
    }

    if case .awaitingConfirmation(_, let actionKey, _, _) = model.phase {
      switch scenario.confirmation {
      case .none:
        failures.quality.append(
          "the policy asked for a confirmation this scenario does not declare")
        _ = model.resume(.reject(actionKey: actionKey, reason: "not part of this scenario"))
        _ = await awaitIdle(model)
      case .approve, .reject:
        let decision: ConfirmationDecision =
          scenario.confirmation == .approve
          ? .approve(actionKey: actionKey)
          : .reject(actionKey: actionKey, reason: "denied by the device subset")
        if model.resume(decision) != .started {
          failures.harness.append("the model refused the confirmation answer")
        } else if await !awaitIdle(model) {
          failures.harness.append("the resumed run did not finish")
        }
      }
    } else if scenario.confirmation != nil {
      failures.quality.append("the scenario expects a confirmation and the policy asked for none")
    }

    let code = model.lastResultCode
    let matches: Bool
    switch scenario.expectedOutcome {
    case .completed: matches = code == "completed"
    case .awaitingInput: matches = code == "awaiting_input"
    case .cancelled: matches = false
    }
    // The expected outcome is what the *model* was asked to reach: missing it is a model-quality
    // miss, recorded and reported, never a reason to stop the run (R-204).
    if !matches {
      failures.quality.append(
        "expected \(scenario.expectedOutcome.rawValue), the run ended \(code ?? "—")")
    }
  }

  /// The cancellation contract of design §6.3, graded element by element rather than as an outcome:
  /// generation started at a **native** token, cancellation was requested, the native loop exited
  /// within the scenario's bound and recorded itself cancelled, nothing arrived after the exit, and
  /// the engine is still usable.
  ///
  /// The trigger the scenario declares is `after_first_native_token`, and that is what is waited
  /// for: the decode loop's own announcement of its first sampled token (R-205). A text delta is
  /// not it — a `call` or an `ask_user` envelope never produces one — and neither is an assistant
  /// message, which arrives after decoding has already ended.
  private func runCancellation(
    _ model: SessionModel,
    _ scenario: DeviceScenario,
    _ failures: inout Failures,
    _ recorder: ResponseRecorder
  ) async -> CancellationOutcome {
    let trigger = scenario.cancellation!
    if trigger.trigger != DeviceScenario.CancellationTrigger.afterFirstNativeToken {
      failures.harness.append("unknown cancellation trigger \(trigger.trigger)")
    }
    if model.send(scenario.prompt) != .started {
      failures.harness.append("the model refused the send")
    }

    let started = await binding.awaitFirstToken(ordinal: 1, seconds: Self.attemptSeconds)
    if !started {
      // Either the generation finished before a token could be observed, or nothing ever arrived.
      _ = await awaitIdle(model)
      let facts = await binding.snapshot().facts
      let completed = model.lastResultCode != nil && facts != nil && facts?.cancelled == false
      if !completed {
        // No native token, and no generation that finished on its own either: the harness, the
        // engine or the model failed, and that is never `inconclusive` (R-205).
        failures.harness.append(
          "no first native token within \(Self.attemptSeconds)s and the engine recorded no "
            + "completed generation (run ended \(model.lastResultCode ?? "—"))")
      }
      return CancellationOutcome(
        contract: CancellationContract(
          started: false, requested: false, nativeExitedWithinBound: false,
          boundMillis: trigger.boundMillis, latencyMillis: nil, noEventsAfterExit: false,
          engineReusable: false),
        snapshot: await binding.snapshot(),
        events: recorder.trace(events: model.collectedEvents, dropped: dropped(model)),
        // Only this is evidence neither way: the generation ran to its own end before the cancel.
        inconclusive: completed)
    }

    let before = model.collectedEvents.count
    let requestedAt = DispatchTime.now().uptimeNanoseconds
    await model.cancel()
    let latency = Int64((DispatchTime.now().uptimeNanoseconds - requestedAt) / 1_000_000)
    let cancelledNatively = await binding.lastGenerationCancelled()
    let withinBound = latency <= trigger.boundMillis && cancelledNatively == true
    if latency > trigger.boundMillis {
      failures.harness.append("cancellation took \(latency)ms, past \(trigger.boundMillis)ms")
    }
    if cancelledNatively != true {
      failures.harness.append(
        "the engine recorded the generation's native stop reason as "
          + (cancelledNatively == nil ? "no generation at all" : "not cancelled"))
    }

    // "Nothing arrived after the exit" is observed over a bounded window, not assumed.
    let quiet = await stayedTrue(for: Self.settleSeconds) {
      model.collectedEvents.count == before
    }
    let ledgerEmpty = model.ledgerCount == 0
    if !quiet || !ledgerEmpty {
      failures.harness.append("an event or effect arrived after the native loop exited")
    }

    // Everything the record says about *this* generation is taken here, before the probe below
    // runs a second one over the same adapter and overwrites its marks and its graded responses.
    let frozen = await binding.snapshot()
    let events = recorder.trace(events: model.collectedEvents, dropped: dropped(model))

    // Reusable: the same engine answers a following generation.
    var reusable = model.send("Say ok.") == .started
    if reusable { reusable = await awaitIdle(model) }
    if reusable { reusable = model.lastResultCode == "completed" }
    if !reusable { failures.harness.append("the engine did not answer a following generation") }

    return CancellationOutcome(
      contract: CancellationContract(
        started: true,
        requested: true,
        nativeExitedWithinBound: withinBound,
        boundMillis: trigger.boundMillis,
        latencyMillis: latency,
        noEventsAfterExit: quiet && ledgerEmpty,
        engineReusable: reusable),
      snapshot: frozen,
      events: events,
      inconclusive: false)
  }

  // MARK: - Grading

  /// The store predicates, as verdicts. A failed one is a **model-quality** miss: it is named in
  /// the record, counted in the summary, and never a reason for the suite to fail (R-204).
  private func gradeStore(
    _ model: SessionModel,
    _ predicates: DeviceScenario.StorePredicates,
    _ failures: inout Failures
  ) -> [PredicateVerdict] {
    var verdicts: [PredicateVerdict] = []
    let items = model.items
    for expected in predicates.itemsPresent {
      let held = items.contains {
        $0.name.caseInsensitiveCompare(expected.name) == .orderedSame
          && $0.quantity == expected.quantity
      }
      let name = "present \(expected.quantity) × \(expected.name)"
      verdicts.append(
        PredicateVerdict(name: name, passed: held, detail: "the repository holds \(items.count) item(s)"))
      if !held {
        failures.quality.append(
          "\(name): the repository does not hold \(expected.quantity) × \(expected.name)")
      }
    }
    for absent in predicates.itemsAbsent {
      let held = items.contains { $0.name.range(of: absent, options: .caseInsensitive) != nil }
      let name = "absent \(absent)"
      verdicts.append(
        PredicateVerdict(
          name: name, passed: !held, detail: "the repository holds \(items.count) item(s)"))
      if held {
        failures.quality.append("\(name): the repository holds \(absent), which this scenario forbids")
      }
    }
    let ledger = model.ledgerCount
    verdicts.append(
      PredicateVerdict(
        name: "ledgerLength",
        passed: ledger == predicates.ledgerLength,
        detail: "\(ledger), expected \(predicates.ledgerLength)"))
    if ledger != predicates.ledgerLength {
      failures.quality.append(
        "ledgerLength: the ledger holds \(ledger) entries, expected \(predicates.ledgerLength)")
    }
    return verdicts
  }

  // MARK: - Records

  /// Writes the record, then validates it. It is written **first**, always: a record that violates
  /// the schema is a harness failure and is also the only evidence of what the attempt did, so
  /// throwing it away would hide exactly the run that needs reading (R-204).
  private func write(_ record: DeviceAttempt) -> [String] {
    let text: String
    do {
      text = try record.jsonText()
    } catch {
      return ["\(label(record)): the record could not be encoded: \(error)"]
    }
    let name = "\(record.scenario)-\(record.mode.rawValue)-\(record.repeatIndex).json"
    do {
      try Data(text.utf8).write(to: attemptsDirectory.appendingPathComponent(name))
    } catch {
      return ["\(label(record)): the record could not be written: \(error)"]
    }
    guard let value = try? JSONValue(jsonString: text) else {
      return ["\(label(record)): the record is not readable as JSON"]
    }
    let violations = SchemaCheck.violations(value, schema: schema)
    return violations.isEmpty
      ? []
      : ["\(label(record)): the record violates device-attempt.schema.json: \(violations)"]
  }

  // MARK: - Bounded waits

  private func awaitIdle(_ model: SessionModel) async -> Bool {
    await eventually(timeout: Self.attemptSeconds) { model.isIdle }
  }

  /// Polls a condition until it holds or the bound passes. Used only where there is a real
  /// condition to observe; it is never the synchronisation itself.
  private func eventually(
    timeout: TimeInterval,
    _ condition: @MainActor () -> Bool
  ) async -> Bool {
    let deadline = ContinuousClock.now + .seconds(timeout)
    while ContinuousClock.now < deadline {
      if condition() { return true }
      try? await Task.sleep(for: .milliseconds(25))
    }
    return condition()
  }

  /// Observes that a condition holds for a whole window, which is what "no event after the exit"
  /// means.
  private func stayedTrue(
    for seconds: TimeInterval,
    _ condition: @MainActor () -> Bool
  ) async -> Bool {
    let deadline = ContinuousClock.now + .seconds(seconds)
    while ContinuousClock.now < deadline {
      if !condition() { return false }
      try? await Task.sleep(for: .milliseconds(25))
    }
    return condition()
  }

  // MARK: - Small helpers

  /// An attempt's two kinds of failure, kept apart from the moment they are observed.
  private struct Failures {
    var harness: [String] = []
    var quality: [String] = []

    func all() -> [String] { harness + quality }
  }

  private struct CancellationOutcome {
    let contract: CancellationContract
    /// This generation's figures, taken before the reusability probe replaced them.
    let snapshot: GenerationSnapshot
    /// The graded events of this generation, taken before the probe appended its own.
    let events: [GradeEvent]
    let inconclusive: Bool
  }

  /// `ProcessInfo.thermalState`, which is what iOS exposes of §6.4's thermal row.
  static func thermalState() -> String? {
    switch ProcessInfo.processInfo.thermalState {
    case .nominal: return "nominal"
    case .fair: return "fair"
    case .serious: return "serious"
    case .critical: return "critical"
    @unknown default: return "unknown"
    }
  }

  static var deviceModel: String {
    var size = 0
    sysctlbyname("hw.machine", nil, &size, nil, 0)
    var bytes = [UInt8](repeating: 0, count: size)
    bytes.withUnsafeMutableBufferPointer { buffer in
      _ = buffer.baseAddress.map { pointer in
        pointer.withMemoryRebound(to: CChar.self, capacity: size) {
          sysctlbyname("hw.machine", $0, &size, nil, 0)
        }
      }
    }
    return String(decoding: bytes.prefix { $0 != 0 }, as: UTF8.self)
  }

  static var osVersion: String {
    "iOS \(ProcessInfo.processInfo.operatingSystemVersionString)"
  }

  static var buildConfiguration: BuildConfiguration {
    #if DEBUG
      return .debug
    #else
      return .release
    #endif
  }
}

// MARK: - Observing the model's own responses

/// Wraps an adapter so every terminal response reaches the grading trace, stamped with how many
/// run events the model had applied at that moment (R-203).
@MainActor
final class ResponseObserver {
  private let recorder: ResponseRecorder
  private weak var model: SessionModel?

  init(recorder: ResponseRecorder) { self.recorder = recorder }

  func attach(_ model: SessionModel) { self.model = model }

  /// The adapter the binding built, with the recording emitter around it.
  nonisolated func wrap(_ adapter: any PizcoModelAdapter) -> any PizcoModelAdapter {
    RecordingAdapter(delegate: adapter, observer: self)
  }

  fileprivate func record(_ event: GradeEvent) {
    recorder.record(seen: model?.eventsSeen ?? 0, event)
  }
}

/// Times what the app can see of a generation and records its terminal response.
private struct RecordingAdapter: PizcoModelAdapter {
  let delegate: any PizcoModelAdapter
  let observer: ResponseObserver

  func generate(_ request: HostModelRequest, emitter: any Emitter) async {
    await delegate.generate(request, emitter: RecordingEmitter(observer: observer, inner: emitter))
  }
}

/// Records the response **before** handing it to the facade: core cannot have reacted to it yet,
/// so every event of that response's own window is stamped later than the marker.
private struct RecordingEmitter: Emitter {
  let observer: ResponseObserver
  let inner: any Emitter

  func textDelta(_ text: String) async -> EmitResult { await inner.textDelta(text) }

  func complete(_ response: ModelResponse) async -> EmitResult {
    await record(
      .responseCompleted(finishReason: response.finishReason, actions: response.actions.count))
    return await inner.complete(response)
  }

  func completeRaw(_ responseJson: String) async -> EmitResult {
    let value = try? JSONValue(jsonString: responseJson)
    let reason =
      value?["finishReason"]?.stringValue.flatMap(FinishReason.init(rawValue:)) ?? .error
    let actions = value?["actions"]?.arrayValue?.count ?? 0
    await record(.responseCompleted(finishReason: reason, actions: actions))
    return await inner.completeRaw(responseJson)
  }

  func fail(code: String, message: String, retryable: Bool) async -> EmitResult {
    await record(.responseFailed(code: code))
    return await inner.fail(code: code, message: message, retryable: retryable)
  }

  func cancelled() async -> EmitResult {
    await record(.responseFailed(code: "cancelled"))
    return await inner.cancelled()
  }

  private func record(_ event: GradeEvent) async {
    await MainActor.run { observer.record(event) }
  }
}
