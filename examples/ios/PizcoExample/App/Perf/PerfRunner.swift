#if PERF

  import CryptoKit
  import Foundation
  import PizcoLlama
  import PizcoSwift
  import SwiftUI

  //
  //  PerfRunner.swift — the Perf build's performance launches (P-14). Compiled only into the
  //  `Perf` configuration of `PizcoExampleDevice` (Release plus `PERF`), which is what
  //  `examples/ios/perf.sh` builds and installs. A launch carrying one of the arguments below runs
  //  `PerfApp` instead of the example (`PizcoExampleMain`): the example's own session, store and
  //  screen are never built, so nothing of the app runs beside a measurement.
  //
  //      -pizco.thermalProbe                         ThermalProbe: write Documents/thermal.json
  //      -pizco.perfVerifyModel <file>               ModelCheck: open the model, check size and
  //        -pizco.perfModelBytes <n>                 SHA-256, write Documents/perf/verify-model.json
  //        -pizco.perfModelSha256 <hex>
  //      -pizco.perf <case>                          one measurement; Documents/perf/<case>-<n>.json
  //        -pizco.perfRepeat <n> -pizco.perfWarmUp <0|1>
  //        [-pizco.perfModel <file> -pizco.perfScenario <id> -pizco.perfPrompt <text>]  (embedded)
  //      -pizco.perfNonce <nonce>                    on every launch; echoed into what it writes
  //
  //  Each launch does its one thing and exits: 0 when it wrote what it was asked for, 1 otherwise,
  //  and 2 when `PerfWatchdog` ended it first.
  //

  /// The app a perf launch runs. It shows one line of text and exits when the launch's work is done.
  struct PerfApp: App {
    init() {
      let arguments = ProcessInfo.processInfo.arguments
      if let launch = try? PerfLaunch.parse(arguments) { PerfWatchdog.arm(launch) }
      Task.detached(priority: .userInitiated) {
        let status = await PerfRunner.run(arguments)
        exit(status)
      }
    }

    var body: some Scene {
      WindowGroup { Text("Pizco performance run") }
    }
  }

  /// Bounds every perf launch (R-507). A launch still running at its mode's deadline writes what its
  /// mode writes on failure, carrying the launch's nonce, and exits 2, so `perf.sh` never waits on a
  /// hung send, a stuck generation or a probe that does not return. It runs on a Dispatch queue, not
  /// in the Swift concurrency pool a hang might be holding. `examples/ios/perf.sh` mirrors these
  /// bounds and kills a launch that outlives one by 60 s.
  enum PerfWatchdog {
    static let probeSeconds = 30
    static let modelCheckSeconds = 300
    static let bridgedSeconds = 300
    static let embeddedSeconds = 900

    static func seconds(for mode: PerfLaunch.Mode) -> Int {
      switch mode {
      case .thermalProbe: return probeSeconds
      case .verifyModel: return modelCheckSeconds
      case .measure(let perfCase, _, _):
        return perfCase == .embedded ? embeddedSeconds : bridgedSeconds
      }
    }

    static func arm(_ launch: PerfLaunch) {
      let bound = seconds(for: launch.mode)
      DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + .seconds(bound)) {
        expire(launch, after: bound)
        print("pizco.perf: the watchdog ended this launch after \(bound) s")
        exit(2)
      }
    }

    private static func expire(_ launch: PerfLaunch, after bound: Int) {
      let message = "watchdog: the launch did not finish within \(bound) s"
      switch launch.mode {
      case .thermalProbe:
        // Not an answer the gate accepts: it polls again, with a fresh launch.
        try? PerfFiles.write(
          ThermalProbe.Reading(
            state: "timeout", at: Int64(Date().timeIntervalSince1970 * 1_000),
            nonce: launch.nonce),
          to: PerfFiles.thermal)
      case .verifyModel(let file, let bytes, let sha256):
        try? PerfFiles.write(
          ModelCheck.Report(
            nonce: launch.nonce, path: resolveContainerPath(file), expectedBytes: bytes,
            expectedSha256: sha256, bytes: nil, sha256: nil, ok: false, error: message),
          to: PerfFiles.verifyModel)
      case .measure(let perfCase, let index, _):
        try? FileManager.default.removeItem(at: PerfFiles.record(perfCase.rawValue, index))
        try? PerfFiles.write(
          PerfErrorReport(
            case: perfCase.rawValue, repeat: index, nonce: launch.nonce, error: message,
            metrics: [:], labels: [:]),
          to: PerfFiles.error(perfCase.rawValue, index))
      }
    }
  }

  enum PerfCase: String, CaseIterable, Sendable {
    case bridgedTurn
    case bridgedToolCall
    case bridgedCheckpoint
    case embedded
  }

  /// A perf launch's arguments.
  struct PerfLaunch: Sendable {
    static let perf = "-pizco.perf"
    static let repeatIndex = "-pizco.perfRepeat"
    static let warmUp = "-pizco.perfWarmUp"
    static let nonce = "-pizco.perfNonce"
    static let model = "-pizco.perfModel"
    static let scenario = "-pizco.perfScenario"
    static let prompt = "-pizco.perfPrompt"
    static let verifyModel = "-pizco.perfVerifyModel"
    static let modelBytes = "-pizco.perfModelBytes"
    static let modelSha256 = "-pizco.perfModelSha256"

    enum Mode: Sendable {
      case thermalProbe
      case verifyModel(file: String, bytes: Int64, sha256: String)
      case measure(PerfCase, index: Int, warmUp: Bool)
    }

    let mode: Mode
    let nonce: String?
    private let arguments: [String]

    /// Whether this launch is a perf launch at all; otherwise the example runs as it ships.
    static func isRequested(_ arguments: [String]) -> Bool {
      arguments.contains(perf) || arguments.contains(ThermalProbe.argument)
        || arguments.contains(verifyModel)
    }

    /// The value following `flag`, or nil when it is absent or empty.
    func value(_ flag: String) -> String? { Self.value(flag, in: arguments) }

    private static func value(_ flag: String, in arguments: [String]) -> String? {
      guard let index = arguments.firstIndex(of: flag), index + 1 < arguments.count else {
        return nil
      }
      let next = arguments[index + 1]
      return next.isEmpty ? nil : next
    }

    /// A malformed perf launch throws rather than measuring something other than what was asked.
    static func parse(_ arguments: [String]) throws -> PerfLaunch {
      func value(_ flag: String) -> String? { Self.value(flag, in: arguments) }
      let nonce = value(nonce)
      if arguments.contains(ThermalProbe.argument) {
        return PerfLaunch(mode: .thermalProbe, nonce: nonce, arguments: arguments)
      }
      if let file = value(verifyModel) {
        guard let bytes = value(modelBytes).flatMap({ Int64($0) }), let sha256 = value(modelSha256)
        else {
          throw PerfFailure("\(verifyModel) needs \(modelBytes) and \(modelSha256)")
        }
        return PerfLaunch(
          mode: .verifyModel(file: file, bytes: bytes, sha256: sha256), nonce: nonce,
          arguments: arguments)
      }
      guard let name = value(perf), let perfCase = PerfCase(rawValue: name) else {
        throw PerfFailure(
          "\(perf) must be one of " + PerfCase.allCases.map(\.rawValue).joined(separator: ", "))
      }
      guard let index = value(repeatIndex).flatMap({ Int($0) }), index >= 0 else {
        throw PerfFailure("\(repeatIndex) is required: perf.sh passes it on every launch")
      }
      let warm: Bool
      switch value(warmUp) {
      case "1": warm = true
      case "0": warm = false
      default: throw PerfFailure("\(warmUp) must be 0 or 1: perf.sh passes it on every launch")
      }
      guard nonce != nil else {
        throw PerfFailure("\(Self.nonce) is required: perf.sh passes it on every launch")
      }
      return PerfLaunch(
        mode: .measure(perfCase, index: index, warmUp: warm), nonce: nonce, arguments: arguments)
    }
  }

  struct PerfFailure: Error, CustomStringConvertible {
    let message: String
    var metrics: [String: Double] = [:]
    var labels: [String: String] = [:]

    init(_ message: String, metrics: [String: Double] = [:], labels: [String: String] = [:]) {
      self.message = message
      self.metrics = metrics
      self.labels = labels
    }

    var description: String { message }
  }

  struct PerfFigures {
    var metrics: [String: Double]
    var labels: [String: String]
  }

  func perfCheck(_ condition: Bool, _ message: @autoclosure () -> String) throws {
    if !condition { throw PerfFailure(message()) }
  }

  extension Duration {
    var nanoseconds: Int64 {
      components.seconds * 1_000_000_000 + components.attoseconds / 1_000_000_000
    }

    var milliseconds: Double { Double(nanoseconds) / 1_000_000 }
  }

  enum PerfRunner {
    static func run(_ arguments: [String]) async -> Int32 {
      let launch: PerfLaunch
      do {
        launch = try PerfLaunch.parse(arguments)
      } catch {
        print("pizco.perf: \(error)")
        return 1
      }
      switch launch.mode {
      case .thermalProbe:
        do {
          try ThermalProbe.write(nonce: launch.nonce)
          return 0
        } catch {
          print("pizco.perf: could not write \(PerfFiles.thermal.path): \(error)")
          return 1
        }
      case .verifyModel(let file, let bytes, let sha256):
        return ModelCheck.run(file: file, bytes: bytes, sha256: sha256, nonce: launch.nonce)
      case .measure(let perfCase, let index, let warmUp):
        return await measure(perfCase, index: index, warmUp: warmUp, launch: launch)
      }
    }

    /// Runs one case and writes its record, or its error report and no record. A record left by an
    /// earlier launch under the same name is removed first, so a launch that fails leaves none.
    private static func measure(
      _ perfCase: PerfCase, index: Int, warmUp: Bool, launch: PerfLaunch
    ) async -> Int32 {
      let recordURL = PerfFiles.record(perfCase.rawValue, index)
      let errorURL = PerfFiles.error(perfCase.rawValue, index)
      try? FileManager.default.removeItem(at: recordURL)
      try? FileManager.default.removeItem(at: errorURL)
      let thermalAtStart = ThermalProbe.current()
      do {
        var figures: PerfFigures
        switch perfCase {
        case .bridgedTurn: figures = try await BridgedPerf.turn()
        case .bridgedToolCall: figures = try await BridgedPerf.toolCall()
        case .bridgedCheckpoint: figures = try await BridgedPerf.checkpoint()
        case .embedded: figures = try await EmbeddedPerf.run(launch)
        }
        figures.labels["nonce"] = launch.nonce
        let record = PerfRecord(
          case: perfCase.rawValue,
          device: DeviceInfo.machine,
          os: DeviceInfo.os,
          repeat: index,
          warmUp: warmUp,
          pid: ProcessInfo.processInfo.processIdentifier,
          thermalAtStart: thermalAtStart,
          thermalAtEnd: ThermalProbe.current(),
          metrics: figures.metrics,
          labels: figures.labels)
        try PerfFiles.write(record, to: recordURL)
        print("perf record: \(recordURL.path)")
        return 0
      } catch {
        let failure = error as? PerfFailure
        let report = PerfErrorReport(
          case: perfCase.rawValue, repeat: index, nonce: launch.nonce, error: "\(error)",
          metrics: failure?.metrics ?? [:], labels: failure?.labels ?? [:])
        try? PerfFiles.write(report, to: errorURL)
        print("pizco.perf: \(perfCase.rawValue) repeat \(index) failed: \(error)")
        return 1
      }
    }
  }

  /// A scratch directory under Application Support, removed after the case.
  struct PerfWorkspace {
    let url: URL

    init() throws {
      url = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("perf-\(UUID().uuidString)", isDirectory: true)
      try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
    }

    func remove() { try? FileManager.default.removeItem(at: url) }
  }

  // MARK: - The bridged runtime cases

  /// What the runtime costs a Swift host on the device with the model taken out: core, the Apple
  /// facade and the Swift bridge, driven by `ScriptedHostAdapter` through `ModelAdapter.host` and
  /// persisting through the app's own `FileSessionStore`. Every send is the app's shape: start the
  /// run, drain its event stream, await its outcome. The overhead is the send's wall time minus the
  /// adapter's own time. Every metric is in microseconds; the evidence README's "Runtime overhead —
  /// bridged (iOS)" defines each one.
  enum BridgedPerf {
    static let turns = 50
    static let calls = 10
    static let boundary = "core + Apple facade + Swift bridge (ScriptedHostAdapter via ModelAdapter.host)"

    /// `bridgedHarnessOverheadPerTurnMicros`: `turns` text-only sends over one session, the sum of
    /// (send wall time − adapter time) divided by `turns`. The fresh process's first send is
    /// included.
    static func turn() async throws -> PerfFigures {
      let workspace = try PerfWorkspace()
      defer { workspace.remove() }
      let scripted = ScriptedHostAdapter(.text("ok"))
      let adapter = scripted.makeAdapter()
      let session = try await openSession(
        "perf-turn", adapter: adapter, store: FileSessionStore(directory: workspace.url), tools: [])

      var wall: Int64 = 0
      for index in 0..<turns { wall += try await timedSend(session, "turn \(index)").wall }
      await session.close()
      adapter.close()

      let adapterNanos = await scripted.finish()
      try perfCheck(
        adapterNanos.count == turns, "one model request per send: \(adapterNanos.count)")
      let harness = wall - adapterNanos.reduce(0, +)
      return PerfFigures(
        metrics: ["bridgedHarnessOverheadPerTurnMicros": Double(harness) / 1_000 / Double(turns)],
        labels: ["turns": "\(turns)", "store": "FileSessionStore", "boundary": boundary])
    }

    /// `bridgedHarnessOverheadPerToolCallMicros`: (t(k) − t(0)) / k, where t(n) is the harness time
    /// of one send whose script makes n READ no-op calls, one per model turn, and then answers. Each
    /// shape runs once untimed in this process first, so neither side of the subtraction alone pays
    /// first-use costs.
    static func toolCall() async throws -> PerfFigures {
      let workspace = try PerfWorkspace()
      defer { workspace.remove() }

      func timed(_ name: String, calls: Int) async throws -> Int64 {
        let scripted = ScriptedHostAdapter(
          .readCallsThenText(calls: calls, toolName: NoOpReadTool.name, text: "done"))
        let adapter = scripted.makeAdapter()
        let tool = NoOpReadTool()
        let session = try await openSession(
          "perf-\(name)", adapter: adapter,
          store: FileSessionStore(directory: workspace.url.appendingPathComponent(name)),
          tools: [tool])
        let send = try await timedSend(session, "call the no-op \(calls) times")
        await session.close()
        adapter.close()
        let adapterNanos = await scripted.finish()
        let executed = await tool.finish()
        try perfCheck(
          adapterNanos.count == calls + 1,
          "\(name): one model request per scripted step, saw \(adapterNanos.count)")
        try perfCheck(executed == calls, "\(name): every call dispatched once, saw \(executed)")
        try perfCheck(
          send.outcome.usage?.toolCalls == calls,
          "\(name): core counted \(String(describing: send.outcome.usage?.toolCalls)) tool calls")
        return send.wall - adapterNanos.reduce(0, +)
      }

      _ = try await timed("prime-0", calls: 0)
      _ = try await timed("prime-\(calls)", calls: calls)
      let t0 = try await timed("measured-0", calls: 0)
      let tk = try await timed("measured-\(calls)", calls: calls)
      return PerfFigures(
        metrics: [
          "bridgedHarnessOverheadPerToolCallMicros": Double(tk - t0) / 1_000 / Double(calls),
          "bridgedHarnessSendK0Micros": Double(t0) / 1_000,
          "bridgedHarnessSendKMicros": Double(tk) / 1_000,
        ],
        labels: [
          "k": "\(calls)",
          "tool": "READ no-op, one call per model turn",
          "primed": "one untimed send of each shape in this process before the measured pair",
          "boundary": boundary,
        ])
    }

    /// `bridgedPersistenceCheckpointMicros`: the mean duration of the app's
    /// `FileSessionStore.compareAndSet`, called through the facade's store bridge, over the
    /// checkpoints of `turns` text-only sends, timed by a decorator around the store;
    /// `bridgedCheckpointCount` is how many there were.
    static func checkpoint() async throws -> PerfFigures {
      let workspace = try PerfWorkspace()
      defer { workspace.remove() }
      let scripted = ScriptedHostAdapter(.text("ok"))
      let adapter = scripted.makeAdapter()
      let store = TimedStore(FileSessionStore(directory: workspace.url))
      let session = try await openSession("perf-checkpoint", adapter: adapter, store: store, tools: [])

      for index in 0..<turns { _ = try await timedSend(session, "turn \(index)") }
      await session.close()
      adapter.close()
      _ = await scripted.finish()

      let count = await store.count
      let nanos = await store.nanos
      try perfCheck(count >= turns, "at least one checkpoint per send; saw \(count)")
      return PerfFigures(
        metrics: [
          "bridgedPersistenceCheckpointMicros": Double(nanos) / 1_000 / Double(count),
          "bridgedCheckpointCount": Double(count),
        ],
        labels: ["turns": "\(turns)", "store": "FileSessionStore", "boundary": boundary])
    }

    private static func openSession(
      _ id: String, adapter: ModelAdapter, store: any PizcoSessionStore, tools: [any PizcoTool]
    ) async throws -> Session {
      let session = try Session(
        id: id,
        config: SessionConfig(
          instructions: "Answer briefly.",
          budgets: Budgets(maxTurns: calls + 1, maxToolCalls: calls)),
        adapter: adapter,
        tools: tools,
        store: store)
      let opened = await session.open()
      guard case .opened = opened.result else {
        throw PerfFailure("\(id): the session did not open: \(opened.result)")
      }
      return session
    }

    /// One send in the app's shape, its wall time in nanoseconds, and its outcome, which must be
    /// `completed`.
    private static func timedSend(
      _ session: Session, _ text: String
    ) async throws -> (wall: Int64, outcome: RunOutcome) {
      let started = ContinuousClock.now
      let stream = await session.run(text)
      for try await _ in stream {}
      let outcome = await stream.outcome
      let wall = (ContinuousClock.now - started).nanoseconds
      guard case .completed = outcome.result else {
        throw PerfFailure("the scripted send must complete: \(outcome.result)")
      }
      return (wall, outcome)
    }
  }

  /// Times every `compareAndSet` of the app's store; `load` passes through untimed.
  actor TimedStore: PizcoSessionStore {
    private let inner: FileSessionStore
    private(set) var nanos: Int64 = 0
    private(set) var count = 0

    init(_ inner: FileSessionStore) { self.inner = inner }

    func load(_ sessionId: String) async throws -> LoadResult {
      try await inner.load(sessionId)
    }

    func compareAndSet(
      _ sessionId: String, expectedRevision: Int64?, state: String
    ) async throws -> CasResult {
      let started = ContinuousClock.now
      defer {
        nanos += (ContinuousClock.now - started).nanoseconds
        count += 1
      }
      return try await inner.compareAndSet(sessionId, expectedRevision: expectedRevision, state: state)
    }
  }

  /// A READ tool that does nothing: what a tool call costs the runtime, with no tool work in it.
  final class NoOpReadTool: PizcoTool {
    static let name = "noop"

    private let executions: AsyncStream<Void>.Continuation
    private let recorded: AsyncStream<Void>

    init() { (recorded, executions) = AsyncStream<Void>.makeStream() }

    let definition = ToolDefinition(
      name: NoOpReadTool.name,
      version: 1,
      description: "Does nothing and returns an empty object.",
      kind: .read,
      inputSchema: .object([
        "type": .string("object"),
        "properties": .object([:]),
        "required": .array([]),
      ])
    )

    func validate(_ input: JSONValue) -> ValidationResult { .valid }

    func operationKey(_ input: JSONValue) -> String? { nil }

    func execute(_ input: JSONValue, context: ToolContext) async throws -> JSONValue {
      executions.yield(())
      return .object([:])
    }

    /// Ends the count and returns how many times `execute` ran.
    func finish() async -> Int {
      executions.finish()
      var count = 0
      for await _ in recorded { count += 1 }
      return count
    }
  }

  // MARK: - The embedded case

  /// The embedded engine in the Perf build: one fresh process, one load of the pinned GGUF, one
  /// generation, one close.
  ///
  /// The request is the one the app would send for the first `evaluation/device-scenarios` case's
  /// prompt (perf.sh passes it): the app's instructions, its two tools and its policy, in a
  /// `Session` whose host adapter only captures what core hands it. That request then goes straight
  /// to the engine's adapter in constrained mode, the app's default, with an emitter that timestamps
  /// what arrives. It is one generation, not a session turn: no tool runs and nothing is persisted.
  /// A figure that was not observed is left out of `metrics` and named in `labels`, and a
  /// generation that does not complete fails the launch, with its figures kept in the error report
  /// and never in a record.
  enum EmbeddedPerf {
    static func run(_ launch: PerfLaunch) async throws -> PerfFigures {
      guard let file = launch.value(PerfLaunch.model) else {
        throw PerfFailure("\(PerfLaunch.model) is required for embedded: perf.sh passes it")
      }
      guard let prompt = launch.value(PerfLaunch.prompt) else {
        throw PerfFailure("\(PerfLaunch.prompt) is required for embedded: perf.sh passes it")
      }
      let modelPath = resolveContainerPath(file)
      guard FileManager.default.isReadableFile(atPath: modelPath) else {
        throw PerfFailure("\(PerfLaunch.model)=\(file) names no readable file (\(modelPath))")
      }
      let workspace = try PerfWorkspace()
      defer { workspace.remove() }
      let request = try await appRequest(prompt: prompt, workspace: workspace.url)

      var metrics: [String: Double] = [:]
      var labels: [String: String] = [
        "scenario": launch.value(PerfLaunch.scenario) ?? "unnamed",
        "modelPath": modelPath,
        "constrained": "true",
        "footprintWindow":
          "load plus generation, sampled every \(FootprintSampler.intervalMillis) ms",
        "load": "LlamaEngine.load: the model file's SHA-256 digest, then the native open",
      ]
      if let bytes = PhysFootprint.currentBytes() {
        metrics["physFootprintPreloadKb"] = PhysFootprint.kb(bytes)
      }

      let sampler = FootprintSampler()
      let loadStarted = ContinuousClock.now
      let engine: LlamaEngine
      do {
        engine = try await LlamaEngine.load(LlamaConfig(modelPath: modelPath))
      } catch {
        _ = await sampler.stop()
        throw PerfFailure(
          "the engine did not load \(modelPath): \(error)", metrics: metrics, labels: labels)
      }
      metrics["freshProcessModelLoadMs"] = (ContinuousClock.now - loadStarted).milliseconds
      let llama = await engine.adapter(constrained: true)

      let timeline = GenerationTimeline()
      let generateStarted = ContinuousClock.now
      await llama.generate(request, emitter: TimelineEmitter(timeline: timeline))
      if let maximum = await sampler.stop() {
        metrics["physFootprintSampledMaxKb"] = PhysFootprint.kb(maximum)
      }

      let firstDelta = await timeline.firstDelta
      let terminal = await timeline.terminal
      let stats = llama.diagnostics.lastGeneration
      labels["terminal"] = terminal?.kind ?? "none"
      labels["cancelled"] = String(stats?.cancelled == true)
      if let firstDelta {
        metrics["firstVisibleOutputMs"] = (firstDelta - generateStarted).milliseconds
      } else {
        labels["firstVisibleOutputMs"] = "no TextDelta was delivered"
      }
      if let terminal { metrics["endToEndMs"] = (terminal.at - generateStarted).milliseconds }
      if let firstToken = stats?.firstTokenNanos {
        metrics["nativeFirstTokenMs"] = Double(firstToken) / 1_000_000
      } else {
        labels["nativeFirstTokenMs"] = "no token was sampled"
      }
      if let stats, let decode = stats.decodeNanos, decode > 0, stats.tokensGenerated > 0 {
        metrics["decodeTokensPerSecond"] =
          Double(stats.tokensGenerated) * 1_000_000_000 / Double(decode)
      } else {
        labels["decodeTokensPerSecond"] = "no decode wall time was measured"
      }
      if let stats {
        labels["promptTokens"] = "\(stats.promptTokens)"
        labels["tokensGenerated"] = "\(stats.tokensGenerated)"
        labels["stop"] = stats.stop.rawValue
      }

      do {
        try await engine.close()
      } catch {
        throw PerfFailure("the engine did not close: \(error)", metrics: metrics, labels: labels)
      }
      if let bytes = PhysFootprint.currentBytes() {
        metrics["physFootprintAfterCloseKb"] = PhysFootprint.kb(bytes)
      }
      guard let terminal, terminal.kind.hasPrefix("complete") else {
        throw PerfFailure(
          "the generation did not complete: \(terminal?.kind ?? "no terminal event")",
          metrics: metrics, labels: labels)
      }
      return PerfFigures(metrics: metrics, labels: labels)
    }

    /// The request the app's session hands its adapter for `prompt`: the app's instructions, tools
    /// and policy, captured by a host adapter that answers nothing.
    private static func appRequest(prompt: String, workspace: URL) async throws -> HostModelRequest
    {
      let (requests, capture) = AsyncStream<HostModelRequest>.makeStream()
      let adapter = ModelAdapter.host(
        RequestCapture(capture: capture), identity: "perf-request-capture", structuredActions: true,
        streaming: true, reservedToolNames: [])
      let list = try await ShoppingList.open(directory: workspace)
      let session = try Session(
        id: "perf-embedded",
        config: SessionConfig(instructions: ShoppingInstructions.text),
        adapter: adapter,
        tools: [AddItemTool(list: list), ListItemsTool(list: list)],
        policy: ShoppingPolicy())
      let opened = await session.open()
      guard case .opened = opened.result else {
        throw PerfFailure("the request-capture session did not open: \(opened.result)")
      }
      _ = await session.run(prompt, sink: { _ in })
      await session.close()
      adapter.close()
      capture.finish()
      for await request in requests { return request }
      throw PerfFailure("the app's session handed its adapter no request for the prompt")
    }
  }

  /// Hands core's request to the caller and ends the generation without answering.
  struct RequestCapture: PizcoModelAdapter {
    let capture: AsyncStream<HostModelRequest>.Continuation

    func generate(_ request: HostModelRequest, emitter: any Emitter) async {
      capture.yield(request)
      _ = await emitter.fail(
        code: "perf_request_captured", message: "captured for the embedded case, not answered",
        retryable: false)
    }
  }

  /// When the first text delta and the terminal event arrived. Each instant is read before the hop
  /// onto this actor, so the hop is not in the figure.
  actor GenerationTimeline {
    private(set) var firstDelta: ContinuousClock.Instant?
    private(set) var terminal: (at: ContinuousClock.Instant, kind: String)?

    func delta(at instant: ContinuousClock.Instant) {
      if firstDelta == nil { firstDelta = instant }
    }

    func end(at instant: ContinuousClock.Instant, kind: String) {
      if terminal == nil { terminal = (instant, kind) }
    }
  }

  /// The emitter the embedded case hands the engine's adapter directly: it accepts everything and
  /// timestamps the first delta and the terminal.
  struct TimelineEmitter: Emitter {
    let timeline: GenerationTimeline

    func textDelta(_ text: String) async -> EmitResult {
      let now = ContinuousClock.now
      await timeline.delta(at: now)
      return .accepted
    }

    func complete(_ response: ModelResponse) async -> EmitResult {
      let now = ContinuousClock.now
      await timeline.end(at: now, kind: "complete: \(response.finishReason.rawValue)")
      return .accepted
    }

    func completeRaw(_ responseJson: String) async -> EmitResult {
      let now = ContinuousClock.now
      let reason =
        (try? JSONValue(jsonString: responseJson))?["finishReason"]?.stringValue ?? "unreadable"
      await timeline.end(at: now, kind: "complete: \(reason)")
      return .accepted
    }

    func fail(code: String, message: String, retryable: Bool) async -> EmitResult {
      let now = ContinuousClock.now
      await timeline.end(at: now, kind: "failed: \(code)")
      return .accepted
    }

    func cancelled() async -> EmitResult {
      let now = ContinuousClock.now
      await timeline.end(at: now, kind: "cancelled")
      return .accepted
    }
  }

  /// `task_info`'s `phys_footprint`, the figure the evidence README names on iOS.
  enum PhysFootprint {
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

    /// Kibibytes, as the Android keys' kernel figures are.
    static func kb(_ bytes: Int64) -> Double { Double(bytes) / 1_024 }
  }

  /// Samples `phys_footprint` every `intervalMillis` until stopped and returns the maximum. The
  /// maximum lives in the sampling task alone and comes back as its value, so nothing is shared.
  struct FootprintSampler {
    static let intervalMillis = 500

    private let task: Task<Int64?, Never>

    init() {
      task = Task.detached(priority: .utility) {
        var maximum: Int64?
        while !Task.isCancelled {
          if let sample = PhysFootprint.currentBytes() { maximum = max(maximum ?? 0, sample) }
          try? await Task.sleep(for: .milliseconds(FootprintSampler.intervalMillis))
        }
        return maximum
      }
    }

    func stop() async -> Int64? {
      task.cancel()
      return await task.value
    }
  }

  // MARK: - The app-side model check

  /// Not a measurement: opens the model perf.sh copied into the container, from the Perf build's
  /// own process, and checks its size and SHA-256 against what perf.sh passed (pinned.properties').
  /// perf.sh runs it right after its container checksum and before the first gated case, so a model
  /// this build cannot read stops the run at setup. The Perf build is Release, so device.sh's
  /// debug-only `-pizco.checksum` launch is not in it.
  enum ModelCheck {
    struct Report: Encodable {
      let nonce: String?
      let path: String
      let expectedBytes: Int64
      let expectedSha256: String
      let bytes: Int64?
      let sha256: String?
      let ok: Bool
      let error: String?
    }

    static func run(file: String, bytes: Int64, sha256: String, nonce: String?) -> Int32 {
      let path = resolveContainerPath(file)
      var actualBytes: Int64?
      var digest: String?
      var problem: String?
      do {
        let attributes = try FileManager.default.attributesOfItem(atPath: path)
        actualBytes = (attributes[.size] as? NSNumber)?.int64Value
        digest = try sha256Hex(path)
      } catch {
        problem = "\(error)"
      }
      let ok = problem == nil && actualBytes == bytes && digest == sha256.lowercased()
      let report = Report(
        nonce: nonce, path: path, expectedBytes: bytes, expectedSha256: sha256,
        bytes: actualBytes, sha256: digest, ok: ok, error: problem)
      do {
        try PerfFiles.write(report, to: PerfFiles.verifyModel)
      } catch {
        print("pizco.perf: could not write \(PerfFiles.verifyModel.path): \(error)")
        return 1
      }
      print(
        "pizco.perf model check: \(ok ? "ok" : "MISMATCH") \(path) "
          + "\(actualBytes.map(String.init) ?? "?") bytes, sha256 \(digest ?? "?")")
      return ok ? 0 : 1
    }

    /// Streamed in chunks: the pinned GGUF is about a gigabyte and must not be read into memory.
    private static func sha256Hex(_ path: String) throws -> String {
      let handle = try FileHandle(forReadingFrom: URL(fileURLWithPath: path))
      defer { try? handle.close() }
      var hasher = SHA256()
      while true {
        let more = try autoreleasepool {
          guard let chunk = try handle.read(upToCount: 1 << 20), !chunk.isEmpty else {
            return false
          }
          hasher.update(data: chunk)
          return true
        }
        if !more { break }
      }
      return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }
  }

#endif
