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
//  The matrix, the attempt machinery and the grading are `DeviceSubset`'s, which
//  `DeviceSubsetDiagnosticTests` drives over a scripted adapter on the simulator — so the honesty of
//  the records produced here is itself under test on every build. What this file adds is the
//  engine: a real `LlamaEngine` per attempt, its per-generation statistics (R-174) and the §6.4
//  memory figures iOS exposes.
//
//  **What fails this test.** Only the harness: a refused admission, an engine failure, a run that
//  never finished, a record that violates the schema, a cancellation contract that did not hold on
//  enough repeats. A model-quality miss is written into its record as `outcome: failed` with the
//  predicate named, counted in the summary line, and never fails the suite (R-204).
//

@MainActor
final class EmbeddedLiveTests: XCTestCase {

  private var scenarios: [DeviceScenario] = []
  private var modes: [AttemptMode] = []
  private var attemptsDirectory: URL!
  private var schema: JSONValue!
  private var engineConfig: LlamaConfig!

  /// `async throws`, not `setUpWithError()`: this class is `@MainActor` — it builds a
  /// `SessionModel` and reads the app's own main-actor resolvers — and `setUpWithError()` is a
  /// nonisolated requirement, so satisfying it from a main-actor-isolated method is exactly the
  /// mismatch Swift 6 warns about, ten times over in this body. `setUp() async throws` is the
  /// requirement that *does* run in the class's isolation, so the body needs no `@preconcurrency`,
  /// no `MainActor.assumeIsolated` and no suppressed warning (R-221).
  override func setUp() async throws {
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
      "embedded subset: \(DeviceSubset.deviceModel) \(DeviceSubset.osVersion) "
        + "build=\(DeviceSubset.buildConfiguration) model=\(path) nCtx=\(engineConfig.nCtx)")
  }

  func testTheEmbeddedDeviceSubset() async throws {
    let subset = DeviceSubset(
      attemptsDirectory: attemptsDirectory,
      schema: schema,
      binding: LlamaBinding(config: engineConfig),
      scenarios: scenarios,
      modes: modes)

    let report = await subset.run()
    // Always printed, whatever the verdict: the counts are the evidence this run produced.
    print(report.summary(attemptsDirectory))
    for record in report.records where !record.failures.isEmpty {
      print(
        "  \(record.scenario)/\(record.mode.rawValue)/\(record.repeatIndex): \(record.failures)")
    }

    if !report.harnessFailures.isEmpty {
      XCTFail(report.harnessFailures.joined(separator: "\n"))
    }
  }
}

// MARK: - The engine

/// `DeviceEngineBinding` over a real `LlamaEngine`: one load and one close per attempt, the
/// engine's own per-generation statistics, and the §6.4 memory figures iOS exposes.
@MainActor
final class LlamaBinding: DeviceEngineBinding {

  let backend = "metal"

  private let config: LlamaConfig
  private var built = BuiltEngine()
  private var sampler: FootprintSampler?
  private var lastSampledMax: Int64?
  private var baseline: Int64?

  init(config: LlamaConfig) { self.config = config }

  func configuration(for mode: AttemptMode) -> AdapterConfiguration {
    .llama(modelPath: config.modelPath, constrained: mode == .constrained)
  }

  func factory(mode: AttemptMode) -> AdapterFactory {
    let config = self.config
    let built = self.built
    return { _ in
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
        close: {
          try? await engine.close()
          await built.noteClosed()
        })
    }
  }

  func startAttempt() {
    built = BuiltEngine()
    lastSampledMax = nil
    baseline = Footprints.currentBytes()
    let fresh = FootprintSampler()
    fresh.start()
    sampler = fresh
  }

  func snapshot() async -> GenerationSnapshot { await built.snapshot() }

  /// The decode loop's own announcement of its first sampled native token — design §6.3's declared
  /// `after_first_native_token` trigger.
  ///
  /// Awaited, never polled (R-207): `LlamaDiagnostics.awaitFirstToken` returns when the loop raised
  /// the signal, and `BuiltEngine.awaitDiagnostics` returns when the model's initial open has
  /// installed the adapter. Both are cancellation-aware, so the bound is one sleeping task racing
  /// them rather than a loop asking every 25 ms.
  func awaitFirstToken(ordinal: Int, seconds: TimeInterval) async -> Bool {
    let built = self.built
    return await withTaskGroup(of: Bool.self) { group in
      group.addTask {
        guard let diagnostics = await built.awaitDiagnostics() else { return false }
        await diagnostics.awaitFirstToken(ordinal: ordinal)
        return diagnostics.firstTokens >= ordinal
      }
      group.addTask {
        try? await Task.sleep(for: .seconds(seconds))
        return false
      }
      let first = await group.next() ?? false
      group.cancelAll()
      return first
    }
  }

  func decodeReasons() async -> [String] {
    await built.diagnostics()?.rejections().map(\.reason) ?? []
  }

  func generationHasExited() async -> Bool { await built.generationHasExited() }

  func lastGenerationCancelled() async -> Bool? {
    await built.diagnostics()?.lastGeneration?.cancelled
  }

  /// The engine's own count of the generations it has run this attempt (R-216).
  func generationCount() async -> Int {
    await built.diagnostics()?.generations().count ?? 0
  }

  /// The engine's own account of the generation it ran last: why it stopped, and what it decoded.
  func lastGenerationSummary() async -> ProbeGeneration? {
    guard let stats = await built.diagnostics()?.lastGeneration else { return nil }
    return ProbeGeneration(stop: stats.stop.rawValue, tokens: stats.tokensGenerated)
  }

  func finishAttempt() async -> [String] {
    let deadline = ContinuousClock.now + .seconds(DeviceSubset.attemptSeconds)
    while ContinuousClock.now < deadline {
      if await built.isClosed { break }
      try? await Task.sleep(for: .milliseconds(25))
    }
    // The maximum is frozen here, before the sampler is let go: `measures` runs afterwards, when
    // the record is built, and a figure that had quietly become nil would read as "not measured".
    lastSampledMax = sampler?.maxBytes
    sampler?.stop()
    let closed = await built.isClosed
    sampler = nil
    return closed ? [] : ["the engine was not closed within \(DeviceSubset.attemptSeconds)s"]
  }

  /// Design §6.4's "after close" row: the current footprint after `close()`, for three load-close
  /// cycles. Cycle 1 is the calling attempt's own load and close (R-175).
  func loadCloseCycles() async -> [CloseCycle]? {
    var cycles: [CloseCycle] = [
      CloseCycle(
        cycle: 1, rssBytes: nil, pssBytes: nil, label: Self.cycleLabel,
        footprintBytes: Footprints.currentBytes())
    ]
    for cycle in 2...DeviceSubset.closeCycles {
      guard let engine = try? await LlamaEngine.load(config) else {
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

  /// The design §6.4 terms, each stated or explicitly labelled. The terms the app cannot see from
  /// the adapter contract come from the engine's own per-generation statistics (R-174).
  func measures(generation: GenerationSnapshot, freshProcess: Bool) -> [Measure] {
    let facts = generation.facts
    let partial = facts?.cancelled == true
    var out: [Measure] = []
    out.append(
      Measure(
        term: .modelLoad,
        value: generation.loadMillis.map(Double.init),
        unit: .milliseconds,
        label: freshProcess
          ? "fresh-process (first load in this test process); filesystem cache state unknown"
          : "warm process, model reloaded"))
    out.append(
      Measure(
        term: .nativeFirstToken,
        value: facts?.firstTokenNanos.map { Double($0) / 1_000_000 },
        unit: .milliseconds,
        label: facts?.firstTokenNanos == nil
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
        value: facts.map { Double($0.tokensGenerated) },
        unit: .tokens,
        label: facts == nil
          ? "the engine recorded no generation"
          : (partial ? "partial: the generation was cancelled" : nil)))
    let rate = Self.decodeRate(facts)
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
        value: facts.map { Double($0.promptTokens) },
        unit: .tokens,
        label: facts == nil ? "the engine recorded no generation" : nil))
    out.append(
      Measure(
        term: .contextOccupancy,
        value: facts.map { Double($0.promptTokens) / Double(config.nCtx) },
        unit: .ratio,
        label: facts == nil
          ? "the engine recorded no generation"
          : "\(facts!.promptTokens) prompt tokens of nCtx \(config.nCtx)"))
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
        value: lastSampledMax.map(Double.init),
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

  private static func decodeRate(_ facts: GenerationFacts?) -> Double? {
    guard let facts, let nanos = facts.decodeNanos, nanos > 0, facts.tokensGenerated > 0 else {
      return nil
    }
    return Double(facts.tokensGenerated) * 1_000_000_000 / Double(nanos)
  }

  private static let cycleLabel =
    "current phys_footprint after close(), never a high-water mark; cycle 1 is this attempt's "
    + "own load"

  /// The engine the factory built, and what it took to build it.
  actor BuiltEngine {
    private var llama: LlamaAdapter?
    private var measured: MeasuringAdapter?
    private(set) var loadMillis: Int64?
    private(set) var isClosed = false
    private var waiters: [(id: UUID, continuation: CheckedContinuation<LlamaDiagnostics?, Never>)] =
      []

    func record(
      engine: LlamaEngine, llama: LlamaAdapter, measured: MeasuringAdapter, loadMillis: Int64
    ) {
      self.llama = llama
      self.measured = measured
      self.loadMillis = loadMillis
      let ready = waiters
      waiters = []
      for waiter in ready { waiter.continuation.resume(returning: llama.diagnostics) }
    }

    /// Suspends until the model's initial open has installed this attempt's adapter, and answers
    /// with its diagnostics. Nil when the calling task was cancelled first, which is how a caller
    /// bounds the wait without polling (R-207).
    func awaitDiagnostics() async -> LlamaDiagnostics? {
      if let llama { return llama.diagnostics }
      let id = UUID()
      return await withTaskCancellationHandler {
        await withCheckedContinuation {
          (continuation: CheckedContinuation<LlamaDiagnostics?, Never>) in
          if let llama {
            continuation.resume(returning: llama.diagnostics)
            return
          }
          waiters.append((id, continuation))
        }
      } onCancel: {
        Task { await self.abandon(id) }
      }
    }

    private func abandon(_ id: UUID) {
      let ready = waiters.filter { $0.id == id }
      waiters.removeAll { $0.id == id }
      for waiter in ready { waiter.continuation.resume(returning: nil) }
    }

    func noteClosed() { isClosed = true }

    func generationHasExited() -> Bool { measured?.hasExited == true }

    func diagnostics() -> LlamaDiagnostics? { llama?.diagnostics }

    func snapshot() -> GenerationSnapshot {
      GenerationSnapshot(
        firstVisibleOutputMillis: measured?.firstDeltaMillis,
        endToEndMillis: measured?.terminalMillis,
        facts: llama?.diagnostics.lastGeneration.map {
          GenerationFacts(
            promptTokens: Int($0.promptTokens),
            tokensGenerated: $0.tokensGenerated,
            firstTokenNanos: $0.firstTokenNanos,
            decodeNanos: $0.decodeNanos,
            cancelled: $0.cancelled)
        },
        loadMillis: loadMillis)
    }
  }
}

/// Times what the app can actually see of a generation, from inside the adapter chain: when
/// `generate` was called, when its first `TextDelta` reached the host and when it terminated.
final class MeasuringAdapter: PizcoModelAdapter, @unchecked Sendable {
  private let delegate: any PizcoModelAdapter
  private let lock = NSLock()
  private var start: UInt64 = 0
  private var firstDelta: UInt64 = 0
  private var terminal: UInt64 = 0
  private var active = 0
  private var completed = 0

  init(_ delegate: any PizcoModelAdapter) { self.delegate = delegate }

  var hasExited: Bool { lock.withLock { active == 0 && completed > 0 } }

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
    defer {
      lock.withLock {
        active -= 1
        completed += 1
      }
    }
    await delegate.generate(request, emitter: MarkingEmitter(self, emitter))
  }

  /// Synchronous on purpose: `lock()`/`unlock()` are unavailable from an async context, and the
  /// protected state is timestamps and generation counts.
  private func begin() {
    lock.withLock {
      active += 1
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
