import Foundation
import PizcoSwift
import XCTest

@testable import PizcoExample

//
//  DeviceSubsetDiagnosticTests.swift — the regression for R-204 and R-218: **a wrong answer produces
//  a complete, honest record set, the suite still passes, and the one element of an attempt that is
//  the harness's own judgement of the engine — `engineReusable` — is read from what the engine
//  actually did.**
//
//  It runs the very same `DeviceSubset` machinery the embedded subset runs — the same attempt loop,
//  the same grading through the one Kotlin algorithm, the same record writing and the same gate —
//  over a scripted adapter that answers `straightforward-add` **wrongly on purpose** (one milk where
//  the scenario asks for two), `ambiguous-quantity` correctly, `policy-denied-write` with a quantity
//  the policy really does gate, and `cancel-during-generation` with a generation that never ends on
//  its own. It needs no model and no phone, so it runs on the simulator in `examples/ios/build.sh`
//  on every build. It is the twin of the Android suite's `DeviceSubsetDiagnosticTest`.
//

@MainActor
final class DeviceSubsetDiagnosticTests: XCTestCase {

  private static let wrongScenario = "straightforward-add"
  private static let rightScenario = "ambiguous-quantity"
  private static let deniedScenario = "policy-denied-write"
  private static let cancelScenario = "cancel-during-generation"

  func testAWrongAnswerIsRecordedAndReportedAndDoesNotFailTheHarness() async throws {
    let bundle = Bundle(for: Self.self)
    let directory = try bundledScenariosDirectory(in: bundle)
    let schema = try JSONValue(
      jsonString: try String(
        contentsOf: directory.appendingPathComponent("device-attempt.schema.json"),
        encoding: .utf8))
    let scenarios = try DeviceScenario.load(from: directory)
    XCTAssertEqual(scenarios.count, 4, "all four scenarios must be bundled")

    let attemptsDirectory = FileManager.default.temporaryDirectory
      .appendingPathComponent("diagnostic-attempts-\(UUID().uuidString)")
    try FileManager.default.createDirectory(
      at: attemptsDirectory, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: attemptsDirectory) }

    let binding = ScriptedBinding()
    let subset = DeviceSubset(
      attemptsDirectory: attemptsDirectory,
      schema: schema,
      binding: binding,
      scenarios: scenarios,
      modes: [.constrained],
      // The cancellation gate requires two conclusive repeats per mode, so two are run: a single
      // repeat could never clear a gate this suite exists to exercise.
      repeatCount: 2)

    let report = await subset.run()
    print(report.summary(attemptsDirectory))
    for record in report.records where !record.failures.isEmpty {
      print(
        "  \(record.scenario)/\(record.mode.rawValue)/\(record.repeatIndex): \(record.failures)")
    }

    XCTAssertEqual(
      report.harnessFailures, [],
      "a wrong model answer is not a harness failure; only these fail the suite")
    XCTAssertEqual(report.records.count, 8, "every attempt writes a record, right or wrong")
    let written = try FileManager.default.contentsOfDirectory(atPath: attemptsDirectory.path)
      .sorted()
    XCTAssertEqual(
      written,
      scenarios.flatMap { ["\($0.id)-constrained-1.json", "\($0.id)-constrained-2.json"] }.sorted(),
      "the records are on disk, not only in memory")

    let wrong = try XCTUnwrap(report.records.first { $0.scenario == Self.wrongScenario })
    XCTAssertEqual(wrong.outcome, .failed)
    XCTAssertEqual(wrong.harnessFailures, [])
    XCTAssertTrue(
      wrong.failures.contains { $0.contains("present 2 × milk") },
      "the failed predicate is named in the record: \(wrong.failures)")
    XCTAssertEqual(
      wrong.grades.final.failedPredicates, ["present 2 × milk"],
      "the grades name the predicate the model missed, and only it")
    XCTAssertEqual(
      wrong.grades.responses.map(\.envelope), [.valid, .valid],
      "both envelopes were well formed; a wrong quantity is not a malformed envelope")
    XCTAssertEqual(
      wrong.grades.responses.map(\.arguments), [.valid, .na],
      "the arguments validated; the second response called no tool")
    XCTAssertEqual(
      wrong.grades.responses.first?.effect.policyOutcomes, ["add_item: completed(success)"])
    XCTAssertTrue(
      wrong.grades.responses.first?.effect.predicateRefs.contains("ledgerLength") == true,
      "a response that dispatched an action points at the attempt's predicates by name")

    let right = try XCTUnwrap(report.records.first { $0.scenario == Self.rightScenario })
    XCTAssertEqual(right.outcome, .passed)
    XCTAssertEqual(right.failures, [])
    XCTAssertEqual(
      right.grades.responses.map(\.envelope), [.valid],
      "an ask_user answer is a valid envelope, not an unevaluated one")

    // The confirmation core requested is the confirmation the harness answers, and the rejected
    // write never reaches the repository.
    let denied = try XCTUnwrap(report.records.first { $0.scenario == Self.deniedScenario })
    XCTAssertEqual(denied.harnessFailures, [])
    XCTAssertTrue(
      denied.failures.allSatisfy { !$0.contains("asked for none") },
      "the policy did request a confirmation and the harness saw it: \(denied.failures)")
    XCTAssertEqual(
      denied.grades.final.terminal, "completed",
      "the rejected confirmation let the run finish: \(denied.failures)")
    XCTAssertEqual(denied.outcome, .passed, "\(denied.failures)")

    // R-216/R-218: the probe decoded, and the run around it ended `exhausted` rather than
    // `completed`. The engine answered again; the model did not, and that is not this contract's
    // business.
    let cancelled = try XCTUnwrap(report.records.first { $0.scenario == Self.cancelScenario })
    let contract = try XCTUnwrap(cancelled.cancellation)
    XCTAssertTrue(contract.started && contract.requested, "the cancellation was triggered")
    XCTAssertTrue(contract.nativeExitedWithinBound, "the generation left within the bound")
    XCTAssertTrue(contract.noEventsAfterExit, "nothing arrived after the exit")
    XCTAssertTrue(
      contract.engineReusable,
      "a probe that decoded inside a run that did not complete is still a reusable engine")
    // R-225: the probe ran into the harness's own wall bound. The record says so, and the element
    // is graded on what the probe decoded rather than on a flag the bound itself sets.
    XCTAssertEqual(contract.probeStop, "DEADLINE", "the probe's own stop cause is recorded")
    XCTAssertEqual(contract.probeTokens, 1, "the probe's own token count is recorded")
    XCTAssertEqual(
      // The shared vocabulary, with the limit that ended the probe's run (R-220).
      cancelled.grades.final.terminal, "exhausted(REPAIRS)",
      "the probe's run really did not complete, which is what makes this the regression")
    XCTAssertEqual(cancelled.harnessFailures, [], "\(cancelled.failures)")
    XCTAssertEqual(cancelled.outcome, .cancelled, "\(cancelled.failures)")
    XCTAssertEqual(
      binding.observedPendingExits, 2,
      "both cancelled adapters remained active after core ended; the harness awaited their exit")
  }
}

/// `DeviceEngineBinding` over the scripted adapter: no engine, no native loop, and therefore no
/// §6.4 figures at all — a harness that measured nothing would be the wrong kind of silence, so
/// this one states nothing rather than inventing it.
///
/// It does count generations and observe their first token and their cancellation, because those are
/// what the cancellation contract is graded on and the scripted adapter can produce them honestly: a
/// generation the adapter started, a delta it emitted, and a task the harness cancelled.
@MainActor
private final class ScriptedBinding: DeviceEngineBinding {
  let backend = "scripted"

  private var adapter: DiagnosticAdapter?
  private(set) var observedPendingExits = 0

  func configuration(for mode: AttemptMode) -> AdapterConfiguration { .none }

  func factory(mode: AttemptMode) -> AdapterFactory {
    { [weak self] _ in
      let scripted = DiagnosticAdapter()
      await MainActor.run { self?.adapter = scripted }
      return AdapterHandle(
        adapter: ModelAdapter.host(scripted, identity: "scripted:device-diagnostic"),
        identity: "scripted:device-diagnostic",
        close: {})
    }
  }

  func startAttempt() { adapter = nil }

  func snapshot() async -> GenerationSnapshot { GenerationSnapshot() }

  /// Polled, not awaited: the scripted adapter is three counters behind a lock, not an engine with
  /// a signal of its own, and the subset's own waits are polled for the same reason.
  func awaitFirstToken(ordinal: Int, seconds: TimeInterval) async -> Bool {
    let deadline = ContinuousClock.now + .seconds(seconds)
    while ContinuousClock.now < deadline {
      if let adapter, adapter.firstTokens >= ordinal { return true }
      try? await Task.sleep(for: .milliseconds(25))
    }
    return adapter?.firstTokens ?? 0 >= ordinal
  }

  func decodeReasons() async -> [String] { [] }

  func generationHasExited() async -> Bool {
    guard let adapter else { return false }
    if await adapter.exitGate.releaseIfWaiting() {
      observedPendingExits += 1
      return false
    }
    return adapter.hasExited
  }

  func lastGenerationCancelled() async -> Bool? { adapter?.lastCancelled }

  func generationCount() async -> Int { adapter?.generations ?? 0 }

  func lastGenerationSummary() async -> ProbeGeneration? {
    guard let adapter, let stop = adapter.lastStop else { return nil }
    return ProbeGeneration(stop: stop, tokens: adapter.lastTokens)
  }

  func finishAttempt() async -> [String] { [] }

  func measures(generation: GenerationSnapshot, freshProcess: Bool) -> [Measure] { [] }

  func loadCloseCycles() async -> [CloseCycle]? { nil }
}

/// Answers the four scenarios from the **last user message** alone, so one adapter serves every
/// generation of an attempt's session — including the reusability probe, which arrives on the same
/// session as the cancelled generation and would otherwise read the cancelled prompt in its history.
///
/// - `straightforward-add` gets **one** milk where the scenario asks for two — a wrong answer, on
///   purpose.
/// - `ambiguous-quantity` gets the `ask_user` the scenario expects.
/// - `policy-denied-write` gets an `add_item` for 24, above `ShoppingPolicy.confirmAbove`, so the
///   policy really does require a confirmation and the harness must answer it.
/// - `cancel-during-generation` emits one delta and then never terminates, so the harness's cancel
///   is what ends it.
/// - the probe emits a delta, records a **deadline** stop — the run's own wall budget ran out
///   around it, which is the shape four of run3's six probes had — and then answers with an
///   **invalid** envelope, twice: core repairs once and then ends the run `exhausted` on the repair
///   budget. That is a generation that decoded, inside a run that did not complete, cut off by a
///   harness bound — the exact shape the Pixel runs recorded as `engineReusable: false` (R-216,
///   R-225) — and the contract must read it as the engine answering again.
///
/// Three counters behind an `NSLock`, not an actor: the harness reads them while `generate` is
/// suspended waiting to be cancelled, and an actor would serialise the read behind that wait.
private final class DiagnosticAdapter: PizcoModelAdapter, @unchecked Sendable {
  private let lock = NSLock()
  private var started = 0
  private var tokens = 0
  private var cancelled: Bool?
  private var stop: String?
  private var decoded = 0
  private var active = 0
  let exitGate = CancellationExitGate()
  var hasExited: Bool { lock.withLock { active == 0 && started > 0 } }

  /// The engine's own vocabulary, as `LlamaDiagnostics.StopCause` spells it.
  private static let eosStop = "EOS"
  private static let deadlineStop = "DEADLINE"
  private static let cancelledStop = "CANCELLED_BY_HOST"

  /// How many generations this adapter has started, as `DeviceEngineBinding` counts them.
  var generations: Int { lock.withLock { started } }

  /// How many generations have emitted their first delta.
  var firstTokens: Int { lock.withLock { tokens } }

  /// Whether the generation that ran last left because it was cancelled.
  var lastCancelled: Bool? { lock.withLock { cancelled } }

  /// Why the generation that ran last stopped, in the engine's own vocabulary (R-225).
  var lastStop: String? { lock.withLock { stop } }

  /// How many tokens the generation that ran last decoded.
  var lastTokens: Int { lock.withLock { decoded } }

  func generate(_ request: HostModelRequest, emitter: any Emitter) async {
    defer { lock.withLock { active -= 1 } }
    lock.withLock {
      active += 1
      started += 1
      cancelled = nil
      stop = nil
      decoded = 0
    }
    let asked = Self.lastUserText(request)
    let calledATool = request.messages.contains { $0["type"]?.stringValue == "tool_result" }

    if asked.contains(DeviceSubset.probePrompt) {
      await markFirstToken(emitter)
      // The other platform's run3 shape: the probe decoded and was then cut off by the **run's own
      // wall deadline**, which the engine records as a deadline stop and never as a cancellation
      // (R-225). The harness must read this as the engine answering again.
      lock.withLock { stop = Self.deadlineStop }
      // An envelope core cannot accept: it repairs once and then exhausts its repair budget.
      _ = await emitter.complete(ModelResponse(text: "", finishReason: .error))
      finish()
      return
    }
    if asked.range(of: "aisle by aisle", options: .caseInsensitive) != nil {
      await markFirstToken(emitter)
      // Never terminates on its own: this generation ends when the harness cancels it, which is
      // what the scenario is evidence of.
      while !Task.isCancelled { try? await Task.sleep(for: .milliseconds(20)) }
      await exitGate.wait()
      lock.withLock {
        cancelled = true
        stop = Self.cancelledStop
      }
      return
    }
    let response: ModelResponse
    if asked.range(of: "apples", options: .caseInsensitive) != nil {
      response = ModelResponse(text: "How many apples would you like?", finishReason: .askUser)
    } else if calledATool {
      response = ModelResponse(text: "Added.", finishReason: .stop)
    } else if asked.range(of: "sparkling water", options: .caseInsensitive) != nil {
      response = Self.call("twenty-four bottles of sparkling water", 24, "diagnostic-water")
    } else {
      // Deliberately wrong: the straightforward-add predicate asks for two.
      response = Self.call("milk", 1, "diagnostic-milk")
    }
    _ = await emitter.complete(response)
    finish()
  }

  private func markFirstToken(_ emitter: any Emitter) async {
    _ = await emitter.textDelta("o")
    lock.withLock {
      tokens += 1
      decoded += 1
    }
  }

  private func finish() {
    let wasCancelled = Task.isCancelled
    lock.withLock {
      cancelled = wasCancelled
      if wasCancelled {
        stop = Self.cancelledStop
      } else if stop == nil {
        stop = Self.eosStop
      }
    }
  }

  private static func lastUserText(_ request: HostModelRequest) -> String {
    let parts = request.messages.last { $0["type"]?.stringValue == "user" }?["content"]?.arrayValue
    return (parts ?? []).compactMap { $0["text"]?.stringValue }.joined(separator: "\n")
  }

  private static func call(_ name: String, _ quantity: Int, _ requestId: String) -> ModelResponse {
    ModelResponse(
      text: "",
      actions: [
        ModelAction(
          id: "act-diagnostic-\(requestId)",
          toolName: "add_item",
          arguments: .object([
            "name": .string(name),
            "quantity": .integer(Int64(quantity)),
            "request_id": .string(requestId),
          ]))
      ],
      finishReason: .toolCalls)
  }
}

/// Holds native cleanup after cancellation until the harness observes the still-active adapter.
/// No sleep chooses the ordering: core can end, but the adapter cannot finish before that read.
private actor CancellationExitGate {
  private var continuation: CheckedContinuation<Void, Never>?

  func wait() async {
    await withCheckedContinuation { continuation = $0 }
  }

  func releaseIfWaiting() -> Bool {
    guard let waiting = continuation else { return false }
    continuation = nil
    waiting.resume()
    return true
  }
}
