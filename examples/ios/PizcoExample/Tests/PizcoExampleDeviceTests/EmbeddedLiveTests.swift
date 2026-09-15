import Darwin
import Foundation
import PizcoLlama
import PizcoSwift
import XCTest

@testable import PizcoExample

//
//  EmbeddedLiveTests.swift — the embedded device subset (design §6.3).
//
//  The same app, the same `SessionModel` and the same durable repository, over an embedded
//  llama.cpp engine loading the pinned GGUF from the app's own container.
//
//  It is gated on the environment variable `PIZCO_EMBEDDED_MODEL`, which reaches this process only
//  when the caller forwards it as `TEST_RUNNER_PIZCO_EMBEDDED_MODEL` (R-188) — `device.sh` does.
//  With no model every case here is **skipped**, with the reason printed, never silently passed.
//  That is what the simulator run does: the simulator has no model, and a simulator is not where
//  this evidence is produced.
//
//  The matrix is 2 modes × 3 repeats per scenario, mode order alternating per repeat, each attempt
//  starting from a fresh storage namespace and a freshly loaded engine, and each attempt writing
//  one `DeviceAttempt` record — validated against the shared schema before it is written — into
//  `Documents/attempts/`. `examples/ios/device.sh` pulls them.
//

@MainActor
final class EmbeddedLiveTests: XCTestCase {

  private var modelPath: String!
  private var scenarios: [DeviceScenario] = []
  private var modes: [AttemptMode] = []
  private var attemptsDirectory: URL!
  private var schema: JSONValue!
  private var engineConfig: LlamaConfig!

  override func setUpWithError() throws {
    // `device.sh` can only name the file: `devicectl device copy to` reports no container path.
    // `resolveContainerPath` is the app's own resolver, so the checksum launch and this suite
    // agree on which file they are talking about.
    let path = ProcessInfo.processInfo.environment["PIZCO_EMBEDDED_MODEL"]
      .map(resolveContainerPath)
    let reason =
      "the embedded subset needs PIZCO_EMBEDDED_MODEL naming a GGUF in the app container "
      + "(examples/ios/device.sh copies it and forwards TEST_RUNNER_PIZCO_EMBEDDED_MODEL); got "
      + "\(path ?? "nothing")"
    guard let path, FileManager.default.fileExists(atPath: path) else {
      print("SKIPPED EmbeddedLiveTests: \(reason)")
      throw XCTSkip(reason)
    }
    modelPath = path
    // One configuration for the whole suite: everything but the path is the pinned default
    // (R-150), and `nCtx` is what the context-occupancy measure divides the prompt tokens by.
    engineConfig = LlamaConfig(modelPath: path)

    let bundle = Bundle(for: Self.self)
    let directory = try bundledScenariosDirectory(in: bundle)
    schema = try JSONValue(
      jsonString: try String(
        contentsOf: directory.appendingPathComponent("device-attempt.schema.json"),
        encoding: .utf8))
    let onlyScenarios = ProcessInfo.processInfo.environment["PIZCO_SCENARIOS"]?
      .split(separator: ",").map { String($0).trimmingCharacters(in: .whitespaces) }
    scenarios = try DeviceScenario.load(from: directory)
      .filter { onlyScenarios == nil || onlyScenarios!.contains($0.id) }
    XCTAssertFalse(scenarios.isEmpty, "PIZCO_SCENARIOS names no scenario")

    let onlyMode = ProcessInfo.processInfo.environment["PIZCO_EMBEDDED_MODE"]
    modes = AttemptMode.allCases.filter { onlyMode == nil || $0.rawValue == onlyMode }
    XCTAssertFalse(modes.isEmpty, "PIZCO_EMBEDDED_MODE names no mode")

    attemptsDirectory = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
      .appendingPathComponent("attempts", isDirectory: true)
    try FileManager.default.createDirectory(
      at: attemptsDirectory, withIntermediateDirectories: true)

    print(
      "embedded subset: \(Self.deviceModel) \(Self.osVersion) build=\(Self.buildConfiguration) "
        + "model=\(path) nCtx=\(engineConfig.nCtx)")
  }

  func testTheEmbeddedDeviceSubset() async throws {
    var failures: [String] = []
    var warmedUp: Set<AttemptMode> = []
    var attempts = 0
    for repeatIndex in 1...Self.repeats {
      // Alternating mode order per repeat (design §6.1, §6.3): the order is part of the design, so
      // it is derived from the repeat index rather than left to the list's declaration order.
      let order = repeatIndex % 2 == 1 ? modes : modes.reversed()
      for mode in order {
        let warmUp = warmedUp.insert(mode).inserted
        for scenario in scenarios {
          // Only the very first attempt of the whole run loads the model into a process that had
          // not loaded it; `warmUp` stays what design §6.4 defines it as, the first attempt of its
          // mode, which is a different fact and is reported separately.
          let freshProcess = attempts == 0
          attempts += 1
          let record = await runAttempt(
            scenario: scenario, mode: mode, repeatIndex: repeatIndex, warmUp: warmUp,
            freshProcess: freshProcess)
          try write(record)
          if record.outcome == .failed {
            failures.append(
              "\(scenario.id)/\(mode.rawValue)/\(repeatIndex): \(record.failures)")
          }
        }
      }
    }
    print("embedded subset: \(attempts) records under \(attemptsDirectory.path)")
    if !failures.isEmpty { XCTFail(failures.joined(separator: "\n")) }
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

    let baseline = Footprints.currentBytes()
    let sampler = FootprintSampler()
    sampler.start()

    var failures: [String] = []
    let built = BuiltEngine()
    let config = engineConfig!
    let factory: AdapterFactory = { _ in
      let started = DispatchTime.now().uptimeNanoseconds
      let engine = try await LlamaEngine.load(config)
      let llama = await engine.adapter(constrained: mode == .constrained)
      let measured = MeasuringAdapter(llama)
      await built.record(
        engine: engine, llama: llama, measured: measured,
        loadMillis: Int64((DispatchTime.now().uptimeNanoseconds - started) / 1_000_000))
      return AdapterHandle(
        adapter: ModelAdapter.host(measured, identity: llama.identity),
        identity: llama.identity,
        close: { try? await engine.close() })
    }

    let model = SessionModel(
      deps: SessionDeps(
        storeDir: namespace,
        sessionId: "device-\(scenario.id)",
        adapterConfiguration: .llama(
          modelPath: config.modelPath, constrained: mode == .constrained),
        adapterFactory: factory))

    var cancellation: CancellationOutcome?
    if scenario.cancellation != nil {
      cancellation = await runCancellation(model, scenario, &failures, built)
    } else {
      await runPrompt(model, scenario, &failures)
    }
    // The cancellation path snapshots its own generation *before* the reusability probe, which is
    // a second generation over the same adapter and would otherwise overwrite every timing.
    let generation: GenerationSnapshot
    if let frozen = cancellation?.snapshot {
      generation = frozen
    } else {
      generation = await built.snapshot()
    }

    let effect = await gradeStore(model, scenario.store, &failures)
    let grades = gradeResponses(model, effect: effect)
    let outcome: AttemptOutcome
    if cancellation?.inconclusive == true {
      outcome = .inconclusive
    } else if !failures.isEmpty {
      outcome = .failed
    } else if scenario.expectedOutcome == .cancelled {
      outcome = .cancelled
    } else {
      outcome = .passed
    }
    let thermal = Self.thermalState()

    await model.shutDown()
    sampler.stop()
    // R-175's three load-close cycles, measured once per suite run. Cycle 1 is *this* attempt's
    // own load and close, so the first attempt stays a genuine fresh-process load.
    let cycles = freshProcess ? await loadCloseCycles() : nil

    return DeviceAttempt(
      scenario: scenario.id,
      mode: mode,
      repeatIndex: repeatIndex,
      warmUp: warmUp,
      outcome: outcome,
      grades: grades,
      cancellation: cancellation?.contract,
      device: DeviceIdentity(
        model: Self.deviceModel,
        os: Self.osVersion,
        backend: "metal",
        build: Self.buildConfiguration),
      thermalState: thermal,
      loadCloseCycles: cycles,
      measures: measures(
        loadMillis: await built.loadMillis,
        freshProcess: freshProcess,
        generation: generation,
        baseline: baseline,
        sampledMax: sampler.maxBytes),
      failures: failures)
  }

  /// Sends the prompt, answers any confirmation the scenario declares, and grades the outcome.
  private func runPrompt(
    _ model: SessionModel,
    _ scenario: DeviceScenario,
    _ failures: inout [String]
  ) async {
    XCTAssertEqual(model.send(scenario.prompt), .started, "the model refused the send")
    if await !awaitIdle(model) { failures.append("the run did not finish in time") }

    if case .awaitingConfirmation(_, let actionKey, _, _) = model.phase {
      switch scenario.confirmation {
      case .none:
        failures.append("the policy asked for a confirmation this scenario does not declare")
        _ = model.resume(.reject(actionKey: actionKey, reason: "not part of this scenario"))
        _ = await awaitIdle(model)
      case .approve:
        _ = model.resume(.approve(actionKey: actionKey))
        if await !awaitIdle(model) { failures.append("the resumed run did not finish") }
      case .reject:
        _ = model.resume(.reject(actionKey: actionKey, reason: "denied by the device subset"))
        if await !awaitIdle(model) { failures.append("the resumed run did not finish") }
      }
    } else if scenario.confirmation != nil {
      failures.append("the scenario expects a confirmation and the policy asked for none")
    }

    let code = model.lastResultCode
    let matches: Bool
    switch scenario.expectedOutcome {
    case .completed: matches = code == "completed"
    case .awaitingInput: matches = code == "awaiting_input"
    case .cancelled: matches = false
    }
    if !matches {
      failures.append("expected \(scenario.expectedOutcome.rawValue), the run ended \(code ?? "—")")
    }
  }

  /// The cancellation contract of design §6.3, graded element by element rather than as an
  /// outcome: generation started, cancellation was requested, the native loop exited within the
  /// scenario's bound, nothing arrived after the exit, and the engine is still usable.
  ///
  /// The loop's exit is observable precisely because `LlamaAdapter` awaits it before its
  /// generation returns: when the model's operation slot empties, the native context is free.
  private func runCancellation(
    _ model: SessionModel,
    _ scenario: DeviceScenario,
    _ failures: inout [String],
    _ built: BuiltEngine
  ) async -> CancellationOutcome {
    let trigger = scenario.cancellation!
    XCTAssertEqual(
      trigger.trigger, DeviceScenario.CancellationTrigger.afterFirstNativeToken,
      "unknown cancellation trigger \(trigger.trigger)")
    XCTAssertEqual(model.send(scenario.prompt), .started)

    // Real evidence that generation started, never a sleep: the first event the adapter produced.
    let started = await eventually(timeout: Self.attemptSeconds) {
      model.collectedEvents.contains {
        if case .textDelta = $0.kind { return true }
        if case .runFinished = $0.kind { return true }
        if case .assistantMessage = $0.kind { return true }
        return false
      }
    }
    let alreadyFinished = model.collectedEvents.contains {
      if case .runFinished = $0.kind { return true }
      return false
    }
    if !started || alreadyFinished {
      _ = await awaitIdle(model)
      let completed =
        alreadyFinished
        || model.collectedEvents.contains {
          if case .runFinished = $0.kind { return true }
          return false
        }
      if !completed { failures.append("the generation produced nothing in time") }
      return CancellationOutcome(
        contract: CancellationContract(
          started: false, requested: false, nativeExitedWithinBound: false,
          boundMillis: trigger.boundMillis, latencyMillis: nil, noEventsAfterExit: false,
          engineReusable: false),
        snapshot: await built.snapshot(),
        // A generation that completed before cancellation took effect is evidence neither way.
        inconclusive: completed)
    }

    let before = model.collectedEvents.count
    let requestedAt = DispatchTime.now().uptimeNanoseconds
    await model.cancel()
    let latency = Int64((DispatchTime.now().uptimeNanoseconds - requestedAt) / 1_000_000)
    let withinBound = latency <= trigger.boundMillis
    if !withinBound {
      failures.append("cancellation took \(latency)ms, past \(trigger.boundMillis)ms")
    }

    // "Nothing arrived after the exit" is observed over a bounded window, not assumed.
    let quiet = await stayedTrue(for: Self.settleSeconds) {
      model.collectedEvents.count == before
    }
    let ledgerEmpty = await model.ledgerCount == 0
    if !quiet || !ledgerEmpty {
      failures.append("an event or effect arrived after the native loop exited")
    }

    // Everything the record says about *this* generation is taken here, before the probe below
    // runs a second one over the same adapter and overwrites its marks.
    let frozen = await built.snapshot()

    // Reusable: the same engine answers a following generation.
    var reusable = model.send("Say ok.") == .started
    if reusable { reusable = await awaitIdle(model) }
    if reusable { reusable = model.lastResultCode == "completed" }
    if !reusable { failures.append("the engine did not answer a following generation") }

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
      inconclusive: false)
  }

  // MARK: - Grading

  /// The store predicates, as verdict lines; a failed one is also an attempt failure.
  private func gradeStore(
    _ model: SessionModel,
    _ predicates: DeviceScenario.StorePredicates,
    _ failures: inout [String]
  ) async -> [String] {
    var lines: [String] = []
    let items = model.items
    for expected in predicates.itemsPresent {
      let held = items.contains {
        $0.name.caseInsensitiveCompare(expected.name) == .orderedSame
          && $0.quantity == expected.quantity
      }
      lines.append("present \(expected.quantity) × \(expected.name): \(held)")
      if !held {
        failures.append(
          "the repository does not hold \(expected.quantity) × \(expected.name)")
      }
    }
    for name in predicates.itemsAbsent {
      let held = items.contains { $0.name.range(of: name, options: .caseInsensitive) != nil }
      lines.append("absent \(name): \(!held)")
      if held { failures.append("the repository holds \(name), which this scenario forbids") }
    }
    let ledger = model.ledgerCount
    lines.append("ledgerLength: \(ledger) == \(predicates.ledgerLength)")
    if ledger != predicates.ledgerLength {
      failures.append(
        "the ledger holds \(ledger) entries, expected \(predicates.ledgerLength)")
    }
    return lines
  }

  /// Design §6.2's three facts, read from the events core emitted. Envelope validity is core's own
  /// verdict; `not_evaluated` is the honest value for a run that was cancelled.
  private func gradeResponses(_ model: SessionModel, effect: [String]) -> AttemptGrades {
    let events = model.collectedEvents
    let code = model.lastResultCode
    var rejections: [String] = []
    var started = false
    for event in events {
      switch event.kind {
      case .actionRejected(_, _, let toolName, let reason):
        rejections.append("\(toolName ?? "?"): \(reason)")
      case .actionStarted:
        started = true
      default:
        break
      }
    }
    let envelope: EnvelopeGrade
    switch code {
    case .none, "cancelled": envelope = .notEvaluated
    case "completed", "awaiting_input", "awaiting_confirmation": envelope = .valid
    default: envelope = .invalid
    }
    let arguments: ArgumentGrade =
      !rejections.isEmpty ? .schemaInvalid : (started ? .valid : .na)
    return AttemptGrades(
      envelope: envelope,
      arguments: arguments,
      envelopeReason: envelope == .invalid ? code : nil,
      argumentViolations: rejections,
      effect: effect)
  }

  /// The design §6.4 terms, each stated or explicitly labelled. The terms the app cannot see from
  /// the adapter contract come from the engine's own per-generation statistics (R-174).
  private func measures(
    loadMillis: Int64?,
    freshProcess: Bool,
    generation: GenerationSnapshot,
    baseline: Int64?,
    sampledMax: Int64?
  ) -> [Measure] {
    let stats = generation.stats
    let partial = stats?.cancelled == true
    var out: [Measure] = []
    out.append(
      Measure(
        term: .modelLoad,
        value: loadMillis.map(Double.init),
        unit: .milliseconds,
        label: freshProcess
          ? "fresh-process (first load in this test process); filesystem cache state unknown"
          : "warm process, model reloaded"))
    out.append(
      Measure(
        term: .nativeFirstToken,
        value: stats?.firstTokenNanos.map { Double($0) / 1_000_000 },
        unit: .milliseconds,
        label: stats?.firstTokenNanos == nil
          ? "no token was sampled"
          : "generate start to the first sampled token; includes prompt processing"))
    out.append(
      Measure(
        term: .firstVisibleOutput,
        value: generation.firstVisibleOutputMillis,
        unit: .milliseconds,
        label: generation.firstVisibleOutputMillis == nil
          ? "no TextDelta was delivered"
          : (partial ? "the generation was cancelled" : nil)))
    out.append(
      Measure(
        term: .endToEnd,
        value: generation.endToEndMillis,
        unit: .milliseconds,
        label: generation.endToEndMillis == nil
          ? "the generation had no terminal event; a cancelled one never does" : nil))
    out.append(
      Measure(
        term: .tokensGenerated,
        value: stats.map { Double($0.tokensGenerated) },
        unit: .tokens,
        label: stats == nil
          ? "the engine recorded no generation"
          : (partial ? "partial: the generation was cancelled" : nil)))
    let rate = Self.decodeRate(stats)
    out.append(
      Measure(
        term: .decodeRate,
        value: rate,
        unit: .tokensPerSecond,
        label: rate == nil
          ? "no decode wall time was measured"
          : "generated tokens over decode wall time, excluding prompt processing"))
    out.append(
      Measure(
        term: .promptTokens,
        value: stats.map { Double($0.promptTokens) },
        unit: .tokens,
        label: stats == nil ? "the engine recorded no generation" : nil))
    out.append(
      Measure(
        term: .contextOccupancy,
        value: stats.map { Double($0.promptTokens) / Double(engineConfig.nCtx) },
        unit: .ratio,
        label: stats == nil
          ? "the engine recorded no generation"
          : "\(stats!.promptTokens) prompt tokens of nCtx \(engineConfig.nCtx)"))
    out.append(
      Measure(
        term: .preLoadBaselineFootprint,
        value: baseline.map(Double.init),
        unit: .bytes,
        label: baseline == nil
          ? "task_info did not answer"
          : "current phys_footprint, sampled once before the engine loaded"))
    out.append(
      Measure(
        term: .footprintSampled,
        value: sampledMax.map(Double.init),
        unit: .bytes,
        label:
          "maximum of samples every \(FootprintSampler.intervalMillis) ms over load plus generation"
      ))
    out.append(
      Measure(
        term: .afterCloseFootprint,
        value: Footprints.currentBytes().map(Double.init),
        unit: .bytes,
        label: "current phys_footprint after close(), never a high-water mark"))
    return out
  }

  /// Design §6.4's "after close" row: the current footprint after `close()`, for three load-close
  /// cycles. Cycle 1 is the calling attempt's own load and close — which is why this runs after
  /// the first attempt rather than before it, keeping that attempt a genuine fresh-process load
  /// (R-175) — and two further cycles follow.
  private func loadCloseCycles() async -> [CloseCycle] {
    var cycles: [CloseCycle] = [
      CloseCycle(
        cycle: 1, rssBytes: nil, pssBytes: nil, label: Self.cycleLabel,
        footprintBytes: Footprints.currentBytes())
    ]
    for cycle in 2...Self.closeCycles {
      guard let engine = try? await LlamaEngine.load(engineConfig) else {
        cycles.append(
          CloseCycle(
            cycle: cycle, rssBytes: nil, pssBytes: nil,
            label: "\(Self.cycleLabel); the engine would not load", footprintBytes: nil))
        continue
      }
      try? await engine.close()
      cycles.append(
        CloseCycle(
          cycle: cycle, rssBytes: nil, pssBytes: nil, label: Self.cycleLabel,
          footprintBytes: Footprints.currentBytes()))
    }
    return cycles
  }

  // MARK: - Records

  /// Validated against the shared schema *before* it is written: an invalid record is no record.
  private func write(_ record: DeviceAttempt) throws {
    let text = try record.jsonText()
    let violations = SchemaCheck.violations(try JSONValue(jsonString: text), schema: schema)
    guard violations.isEmpty else {
      XCTFail(
        "the record for \(record.scenario) violates device-attempt.schema.json: \(violations)")
      return
    }
    let name = "\(record.scenario)-\(record.mode.rawValue)-\(record.repeatIndex).json"
    try Data(text.utf8).write(to: attemptsDirectory.appendingPathComponent(name))
  }

  // MARK: - Bounded waits

  /// Waits, bounded, for the model's admission slot to empty — which is the operation having
  /// finished, and for a cancellation the native loop having left.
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

  private struct CancellationOutcome {
    let contract: CancellationContract
    /// This generation's figures, taken before the reusability probe replaced them.
    let snapshot: GenerationSnapshot
    let inconclusive: Bool
  }

  /// What one generation did: the two timings the app can see, and the engine's own statistics for
  /// the terms it cannot (R-174).
  struct GenerationSnapshot {
    var firstVisibleOutputMillis: Double?
    var endToEndMillis: Double?
    var stats: LlamaDiagnostics.GenerationStats?
  }

  /// The engine the factory built, and what it took to build it.
  actor BuiltEngine {
    private var engine: LlamaEngine?
    private var llama: LlamaAdapter?
    private var measured: MeasuringAdapter?
    private(set) var loadMillis: Int64?

    func record(
      engine: LlamaEngine, llama: LlamaAdapter, measured: MeasuringAdapter, loadMillis: Int64
    ) {
      self.engine = engine
      self.llama = llama
      self.measured = measured
      self.loadMillis = loadMillis
    }

    func snapshot() -> GenerationSnapshot {
      GenerationSnapshot(
        firstVisibleOutputMillis: measured?.firstDeltaMillis,
        endToEndMillis: measured?.terminalMillis,
        stats: llama?.diagnostics.lastGeneration)
    }
  }

  private static func decodeRate(_ stats: LlamaDiagnostics.GenerationStats?) -> Double? {
    guard let stats, let nanos = stats.decodeNanos, nanos > 0, stats.tokensGenerated > 0 else {
      return nil
    }
    return Double(stats.tokensGenerated) * 1_000_000_000 / Double(nanos)
  }

  /// `ProcessInfo.thermalState`, which is what iOS exposes of §6.4's thermal row.
  private static func thermalState() -> String? {
    switch ProcessInfo.processInfo.thermalState {
    case .nominal: return "nominal"
    case .fair: return "fair"
    case .serious: return "serious"
    case .critical: return "critical"
    @unknown default: return "unknown"
    }
  }

  private static var deviceModel: String {
    var size = 0
    sysctlbyname("hw.machine", nil, &size, nil, 0)
    var bytes = [CChar](repeating: 0, count: size)
    sysctlbyname("hw.machine", &bytes, &size, nil, 0)
    return String(cString: bytes)
  }

  private static var osVersion: String {
    "iOS \(ProcessInfo.processInfo.operatingSystemVersionString)"
  }

  private static var buildConfiguration: BuildConfiguration {
    #if DEBUG
      return .debug
    #else
      return .release
    #endif
  }

  private static let repeats = 3
  /// A device generation is slow; every wait here is bounded by this.
  private static let attemptSeconds: TimeInterval = 180
  /// How long "nothing arrived after the exit" is observed for.
  private static let settleSeconds: TimeInterval = 0.25
  private static let closeCycles = 3
  private static let cycleLabel =
    "current phys_footprint after close(), never a high-water mark; cycle 1 is this attempt's "
    + "own load"
}

/// Times what the app can actually see of a generation, from inside the adapter chain: when
/// `generate` was called, when its first `TextDelta` reached the host and when it terminated.
final class MeasuringAdapter: PizcoModelAdapter, @unchecked Sendable {
  private let delegate: any PizcoModelAdapter
  private let lock = NSLock()
  private var start: UInt64 = 0
  private var firstDelta: UInt64 = 0
  private var terminal: UInt64 = 0

  init(_ delegate: any PizcoModelAdapter) { self.delegate = delegate }

  var firstDeltaMillis: Double? { millis(mark: \.firstDelta) }
  var terminalMillis: Double? { millis(mark: \.terminal) }

  private func millis(mark: KeyPath<MeasuringAdapter, UInt64>) -> Double? {
    lock.withLock {
      let from = start
      let to = self[keyPath: mark]
      guard from != 0, to != 0 else { return nil }
      return Double(to - from) / 1_000_000
    }
  }

  func generate(_ request: HostModelRequest, emitter: any Emitter) async {
    begin()
    await delegate.generate(request, emitter: MarkingEmitter(self, emitter))
  }

  /// Synchronous on purpose: `lock()`/`unlock()` are unavailable from an async context, and the
  /// whole of what this protects is three counters.
  private func begin() {
    lock.withLock {
      start = DispatchTime.now().uptimeNanoseconds
      firstDelta = 0
      terminal = 0
    }
  }

  fileprivate func markFirstDelta() {
    lock.withLock { if firstDelta == 0 { firstDelta = DispatchTime.now().uptimeNanoseconds } }
  }

  fileprivate func markTerminal() {
    lock.withLock { terminal = DispatchTime.now().uptimeNanoseconds }
  }
}

/// Stamps the first delta and the terminal emission on their way through to the facade. The
/// adapter contract has no event stream on this side, so the emitter is where the marks go.
private struct MarkingEmitter: Emitter {
  private let owner: MeasuringAdapter
  private let inner: any Emitter

  init(_ owner: MeasuringAdapter, _ inner: any Emitter) {
    self.owner = owner
    self.inner = inner
  }

  func textDelta(_ text: String) async -> EmitResult {
    owner.markFirstDelta()
    return await inner.textDelta(text)
  }

  func complete(_ response: ModelResponse) async -> EmitResult {
    owner.markTerminal()
    return await inner.complete(response)
  }

  func completeRaw(_ responseJson: String) async -> EmitResult {
    owner.markTerminal()
    return await inner.completeRaw(responseJson)
  }

  func fail(code: String, message: String, retryable: Bool) async -> EmitResult {
    owner.markTerminal()
    return await inner.fail(code: code, message: message, retryable: retryable)
  }

  func cancelled() async -> EmitResult {
    owner.markTerminal()
    return await inner.cancelled()
  }
}

/// `task_info`'s `phys_footprint`, which is the figure design §6.4 names on iOS.
enum Footprints {
  static func currentBytes() -> Int64? {
    var info = task_vm_info_data_t()
    var count = mach_msg_type_number_t(
      MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
    let result = withUnsafeMutablePointer(to: &info) {
      $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
        task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count)
      }
    }
    guard result == KERN_SUCCESS else { return nil }
    return Int64(info.phys_footprint)
  }
}

/// Samples `phys_footprint` every 500 ms over a stated window and reports the maximum, which is how
/// design §6.4 defines the iOS memory figure. The window is the caller's: it starts the sampler
/// before what it wants to measure and stops it after, and names that window in the record's label.
final class FootprintSampler: @unchecked Sendable {
  static let intervalMillis = 500

  private let lock = NSLock()
  private var maximum: Int64 = 0
  private var task: Task<Void, Never>?

  /// The maximum sampled so far, in bytes, or nil if no sample ever succeeded.
  var maxBytes: Int64? {
    lock.withLock { maximum > 0 ? maximum : nil }
  }

  func start() {
    precondition(task == nil, "the sampler is already running")
    task = Task.detached(priority: .utility) { [weak self] in
      while !Task.isCancelled {
        if let sample = Footprints.currentBytes() { self?.record(sample) }
        try? await Task.sleep(for: .milliseconds(FootprintSampler.intervalMillis))
      }
    }
  }

  func stop() {
    task?.cancel()
    task = nil
  }

  private func record(_ sample: Int64) {
    lock.withLock { maximum = max(maximum, sample) }
  }
}
