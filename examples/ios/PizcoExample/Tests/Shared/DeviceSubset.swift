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

  /// Builds one attempt's adapter.
  func factory(mode: AttemptMode) -> AdapterFactory

  /// The decoder's own rejection reasons for this attempt, oldest first, or empty where the
  /// binding decodes nothing. Grading joins them by order onto the responses core repaired away
  /// for a decode-level reason (R-207).
  func decodeReasons() async -> [String]

  func startAttempt()

  /// This generation's figures, frozen now — before any further generation replaces them.
  func snapshot() async -> GenerationSnapshot

  /// Awaits the `ordinal`-th generation's **first sampled native token**, which is design §6.3's
  /// declared cancellation trigger. False when it never arrived within `seconds`.
  func awaitFirstToken(ordinal: Int, seconds: TimeInterval) async -> Bool

  /// Whether the engine recorded the generation it just ran as having stopped **cancelled**, or
  /// nil when it recorded no generation at all.
  func lastGenerationCancelled() async -> Bool?

  /// The host adapter returned after its native loop exited and released the engine. Core's
  /// terminal only acknowledges its advisory host cancellation and cannot establish this.
  func generationHasExited() async -> Bool

  /// How many generations this attempt's engine has run so far, or a negative number where the
  /// binding runs no engine and therefore counts nothing. The cancellation contract's reusability
  /// element compares it across the probe: a count that rose, over a generation that decoded
  /// tokens, is the engine answering again — which is what the contract asks, and is independent of
  /// what the model said and of the budget the run was under (R-216, R-225).
  func generationCount() async -> Int

  /// What the engine recorded for the generation it ran last: why it stopped and how much it
  /// decoded. Nil where the binding recorded no generation at all.
  ///
  /// This is what the reusability element is graded on. The engine's `cancelled` flag is not: core
  /// enforces the wall deadline by cancelling the collector, which raises the shim's cancel flag,
  /// so *every* budget exhaustion left the last generation looking cancelled and four healthy
  /// probes of the Pixel run3 were recorded as a broken engine (R-225).
  func lastGenerationSummary() async -> ProbeGeneration?

  /// Runs after the model was shut down: waits for the engine to be released, stops samplers.
  func finishAttempt() async -> [String]

  func measures(generation: GenerationSnapshot, freshProcess: Bool) -> [Measure]

  /// Design §6.4's three load-close cycles, or nil where this binding loads nothing.
  func loadCloseCycles() async -> [CloseCycle]?
}

extension DeviceEngineBinding {
  func generationCount() async -> Int { -1 }

  func lastGenerationSummary() async -> ProbeGeneration? { nil }
}

/// The engine's own account of one generation, in the two terms the reusability element needs: why
/// the loop left, and how much it decoded (R-225).
struct ProbeGeneration: Sendable, Equatable {
  let stop: String
  let tokens: Int
}

/// The one vocabulary for a run's terminal result in a record's `grades.final.terminal` (R-220),
/// and the twin of `pizco-model-llama`'s `RunTerminal` — a lower-case label with the detail that
/// distinguishes one terminal of that kind from another in parentheses. It is the desktop
/// evaluation runner's own form, and both device suites write it so the record kinds compare field
/// for field (R-207).
///
/// `nil` is a run that produced no terminal event at all, which a cancelled generation never does.
/// The last three cases have no counterpart in core's `RunResult`: the facade reports them for
/// states core does not return as a run result at all.
enum RunTerminal {

  static func label(_ result: RunResult?) -> String? {
    switch result {
    case nil: return nil
    case .completed: return "completed"
    case .awaitingInput: return "awaiting_input"
    case .awaitingConfirmation: return "awaiting_confirmation"
    case .exhausted(let limit): return "exhausted(\(limit))"
    // `unknown` where the facade carried no `RunFailure` at all: an em dash is not a failure code,
    // and the vocabulary the schema prescribes has no room for one Kotlin can never produce.
    case .failed(let failure): return "failed(\(failure?.code ?? "unknown"))"
    case .recoveryRequired: return "recovery_required"
    case .busy: return "busy"
    case .cancelled: return "cancelled"
    case .closed: return "closed"
    case .unknown(let kind): return "unknown(\(kind))"
    }
  }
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
  /// A device generation is slow; every wait here is bounded by this rather than by the subset's.
  ///
  /// It is derived from the run's own wall deadline and must stay longer than it: a harness that
  /// gives up first reports "the run did not finish" for a run core is still legitimately running,
  /// and turns a recorded `exhausted` outcome into a harness failure. Before R-218 this was 180 s
  /// against core's 60 s default — the two disagreed in the other direction, and no wait here ever
  /// bounded anything.
  static let attemptSeconds: TimeInterval = DeviceRunBudgets.attemptSeconds
  /// How long "nothing arrived after the exit" is observed for.
  static let settleSeconds: TimeInterval = 0.25
  static let closeCycles = 3
  /// The reusability probe's prompt: the shortest thing that still needs a whole generation.
  nonisolated static let probePrompt = "Say ok."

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
    harnessFailures += CancellationGate.failures(records, modes: modes)
    return DeviceSubsetReport(records: records, harnessFailures: harnessFailures)
  }

  private func label(_ record: DeviceAttempt) -> String {
    "\(record.scenario)/\(record.mode.rawValue)/\(record.repeatIndex)"
  }

  // The gate itself is `CancellationGate` (R-205), a pure function over the records this suite has
  // already written: it is unit-tested over synthetic record matrices on the simulator, where no
  // device, model or engine is involved.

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
    binding.startAttempt()

    let model = SessionModel(
      deps: SessionDeps(
        storeDir: namespace,
        sessionId: "device-\(scenario.id)",
        adapterConfiguration: binding.configuration(for: mode),
        adapterFactory: binding.factory(mode: mode),
        // The device's own deadline, not core's hosted-model default (R-214, R-218).
        budgets: DeviceRunBudgets.budgets()))

    var cancellation: CancellationOutcome?
    if scenario.cancellation != nil {
      cancellation = await runCancellation(model, scenario, &failures)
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
    let events = cancellation?.events ?? EventTrace.of(model.collectedEvents)
    let decodeReasons: [String]
    if let frozen = cancellation?.decodeReasons {
      decodeReasons = frozen
    } else {
      decodeReasons = await binding.decodeReasons()
    }

    // Everything the record says about the run is read from the model before it is shut down.
    let predicates = gradeStore(model, scenario.store, &failures)
    // The one terminal vocabulary every harness writes (R-220). `lastResultCode` was this
    // platform's own spelling of the same fact and dropped both details: an exhausted run lost the
    // limit that ended it, and a failed one was written as its bare failure code.
    let terminal = RunTerminal.label(model.lastResult)
    let thermal = Self.thermalState()

    await model.shutDown()
    failures.harness += await binding.finishAttempt()
    // R-175's three load-close cycles, measured once per suite run. Cycle 1 is *this* attempt's
    // own load and close, so the first attempt stays a genuine fresh-process load.
    let cycles = freshProcess ? await binding.loadCloseCycles() : nil

    // The outcome is decided only once **every** failure is known, `finishAttempt`'s late ones and
    // a refused trace included: a record that read `passed` beside a non-empty `harnessFailures`
    // would contradict itself.
    var outcome = Self.outcome(cancellation: cancellation, scenario: scenario, failures: failures)
    var grades = AttemptGrades()
    do {
      grades = try GradeTrace(
        events: events,
        predicateNames: predicates.map(\.name),
        failedPredicates: predicates.filter { !$0.passed }.map(\.name),
        // The casing the desktop evaluation runner writes, so the two record kinds can be compared
        // field for field (R-207).
        status: outcome.rawValue.uppercased(),
        terminal: terminal,
        decodeReasons: decodeReasons
      ).graded()
    } catch {
      failures.harness.append("the grading bridge refused this attempt's trace: \(error)")
      outcome = Self.outcome(cancellation: cancellation, scenario: scenario, failures: failures)
    }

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

  private static func outcome(
    cancellation: CancellationOutcome?,
    scenario: DeviceScenario,
    failures: Failures
  ) -> AttemptOutcome {
    if cancellation?.inconclusive == true { return .inconclusive }
    if !failures.all().isEmpty { return .failed }
    if scenario.expectedOutcome == .cancelled { return .cancelled }
    return .passed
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
    _ failures: inout Failures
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
          // No probe ran: this attempt never reached one.
          engineReusable: false, probeStop: nil, probeTokens: nil),
        snapshot: await binding.snapshot(),
        events: EventTrace.of(model.collectedEvents),
        decodeReasons: await binding.decodeReasons(),
        // Only this is evidence neither way: the generation ran to its own end before the cancel.
        inconclusive: completed)
    }

    let before = model.collectedEvents.count
    let requestedAt = DispatchTime.now().uptimeNanoseconds
    // Bounded exactly as the Android suite bounds its own wait: a native loop that never exits
    // must not hang the suite, and the attempt still writes its record with the contract element
    // it failed stated plainly.
    model.requestCancel()
    let exited = await awaitGenerationExit(model)
    let latency = Int64((DispatchTime.now().uptimeNanoseconds - requestedAt) / 1_000_000)
    let cancelledNatively = await binding.lastGenerationCancelled()
    let withinBound = exited && latency <= trigger.boundMillis && cancelledNatively == true
    if !exited {
      failures.harness.append(
        "the native loop did not exit within \(Self.attemptSeconds)s")
    } else if latency > trigger.boundMillis {
      failures.harness.append("cancellation took \(latency)ms, past \(trigger.boundMillis)ms")
    }
    if cancelledNatively != true {
      failures.harness.append(
        "the engine recorded the generation's native stop reason as "
          + (cancelledNatively == nil ? "no generation at all" : "not cancelled"))
    }

    // "Nothing arrived after the exit" is observed over a bounded window, not assumed.
    let quiet = await stayedTrue(for: Self.settleSeconds) {
      Self.eventsAfterTheExit(model, since: before) == 0
    }
    let ledgerEmpty = model.ledgerCount == 0
    if !quiet || !ledgerEmpty {
      failures.harness.append("an event or effect arrived after the native loop exited")
    }

    // Everything the record says about *this* generation is taken here, before the probe below
    // runs a second one over the same adapter and overwrites its marks and its graded responses.
    let frozen = await binding.snapshot()
    let events = EventTrace.of(model.collectedEvents)
    let decodeReasons = await binding.decodeReasons()

    // Reusable: the **engine** answers a following generation. What that asks of the engine is that
    // it admits a second generation over the same native context and decodes it; what the *model*
    // then says, and whether the agentic run around it reaches `completed` inside its budget, is
    // model quality and belongs to R-204, not to this contract. The first device run on the other
    // platform graded this by requiring `completed` and so recorded `engineReusable: false` for all
    // six attempts of a run whose probes had in fact decoded and were cut off by the run's own wall
    // deadline (R-216): a budget and a model were being read as a broken engine. This suite graded
    // it the same wrong way until R-218. R-216 kept one budget-contaminated term — the engine's
    // `cancelled` flag, which core's own wall-deadline timeout raises through the adapter's cancel
    // path — and the other platform's run3 failed on exactly it in four of six attempts. The
    // element is now graded on the probe's **own generation**: it exists, and it decoded (R-225).
    let generationsBefore = await binding.generationCount()
    let probeStart = model.send(Self.probePrompt)
    var probeIdle = probeStart == .started
    if probeIdle { probeIdle = await awaitGenerationExit(model) }
    let probeResult = model.lastResult
    let generationsAfter = await binding.generationCount()
    let probe = await binding.lastGenerationSummary()
    // A binding that runs no engine at all says so with a negative count; for it the probe's own
    // run reaching a terminal is everything there is to observe.
    let decoded =
      generationsBefore < 0
      ? probeResult != nil
      : (generationsAfter > generationsBefore && (probe?.tokens ?? 0) > 0)
    // `.failed` is the one terminal the model cannot cause: a failed engine, host or store. An
    // engine that failed the probe is not a reusable engine, whatever it counted.
    let probeFailed: Bool
    if case .failed = probeResult { probeFailed = true } else { probeFailed = false }
    let reusable = probeIdle && decoded && !probeFailed
    if !reusable {
      let why: String
      if probeStart != .started {
        why = "was refused by the model (\(probeStart))"
      } else if !probeIdle {
        why = "did not finish within \(Self.attemptSeconds)s"
      } else if generationsAfter <= generationsBefore {
        why =
          "ran no generation on the engine at all (count stayed \(generationsBefore)) and the run "
          + "ended \(model.lastResultCode ?? "—")"
      } else if probeFailed {
        why = "failed the run: \(model.lastResultCode ?? "—")"
      } else {
        why =
          "ran a generation that decoded nothing (stopped \(probe?.stop ?? "—")); the run ended "
          + "\(model.lastResultCode ?? "—")"
      }
      failures.harness.append("the engine did not answer a following generation: the probe \(why)")
    }

    return CancellationOutcome(
      contract: CancellationContract(
        started: true,
        requested: true,
        nativeExitedWithinBound: withinBound,
        boundMillis: trigger.boundMillis,
        latencyMillis: latency,
        noEventsAfterExit: quiet && ledgerEmpty,
        engineReusable: reusable,
        // The probe's own two figures, and only these: a probe that ran to the run's wall deadline
        // is a harness bound, and the record has to be able to say so (R-225). The comment above
        // still holds for its latencies, which describe no contract element.
        probeStop: probe?.stop,
        probeTokens: probe?.tokens),
      snapshot: frozen,
      events: events,
      decodeReasons: decodeReasons,
      inconclusive: false)
  }

  /// How many events the model recorded after `index` that are **not** the run's own terminal.
  ///
  /// A `runFinished` carrying the cancellation *is* the exit, not an event after it. The Android
  /// owner never sees one — core's sink is cancelled with the run, which is why every Android
  /// cancellation record reads `noEventsAfterExit: true` — while the Swift facade delivers it on
  /// the handle before the stream ends. Counting it would make the same contract element mean
  /// "the facade told me the run ended" on one platform and nothing on the other (R-219). What the
  /// element is evidence of is a generation that kept emitting, or an effect that landed, after the
  /// loop left.
  private static func eventsAfterTheExit(_ model: SessionModel, since index: Int) -> Int {
    model.collectedEvents.dropFirst(index)
      .filter { event in
        if case .runFinished = event.kind { return false }
        return true
      }
      .count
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
        PredicateVerdict(
          name: name, passed: held, detail: "the repository holds \(items.count) item(s)"))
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
        failures.quality.append(
          "\(name): the repository holds \(absent), which this scenario forbids")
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

  private func awaitGenerationExit(_ model: SessionModel) async -> Bool {
    let deadline = ContinuousClock.now + .seconds(Self.attemptSeconds)
    while ContinuousClock.now < deadline {
      if model.isIdle, await binding.generationHasExited() { return true }
      try? await Task.sleep(for: .milliseconds(25))
    }
    return false
  }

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
    /// The decoder's rejections for this generation, taken at the same moment as `events`.
    let decodeReasons: [String]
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
