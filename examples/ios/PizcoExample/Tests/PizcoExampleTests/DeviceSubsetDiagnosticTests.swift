import Foundation
import PizcoSwift
import XCTest

@testable import PizcoExample

//
//  DeviceSubsetDiagnosticTests.swift — the regression for R-204: **a wrong answer produces a
//  complete, honest record set, and the suite still passes.**
//
//  It runs the very same `DeviceSubset` machinery the embedded subset runs — the same attempt loop,
//  the same grading through the one Kotlin algorithm, the same record writing and the same gate —
//  over a scripted adapter that answers `straightforward-add` **wrongly on purpose** (one milk
//  where the scenario asks for two) and `ambiguous-quantity` correctly. It needs no model and no
//  phone, so it runs on the simulator in `examples/ios/build.sh` on every build.
//

@MainActor
final class DeviceSubsetDiagnosticTests: XCTestCase {

  private static let wrongScenario = "straightforward-add"
  private static let rightScenario = "ambiguous-quantity"

  func testAWrongAnswerIsRecordedAndReportedAndDoesNotFailTheHarness() async throws {
    let bundle = Bundle(for: Self.self)
    let directory = try bundledScenariosDirectory(in: bundle)
    let schema = try JSONValue(
      jsonString: try String(
        contentsOf: directory.appendingPathComponent("device-attempt.schema.json"),
        encoding: .utf8))
    let scenarios = try DeviceScenario.load(from: directory)
      .filter { [Self.wrongScenario, Self.rightScenario].contains($0.id) }
    XCTAssertEqual(scenarios.count, 2, "the two scripted scenarios must both be bundled")

    let attemptsDirectory = FileManager.default.temporaryDirectory
      .appendingPathComponent("diagnostic-attempts-\(UUID().uuidString)")
    try FileManager.default.createDirectory(
      at: attemptsDirectory, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: attemptsDirectory) }

    let subset = DeviceSubset(
      attemptsDirectory: attemptsDirectory,
      schema: schema,
      binding: ScriptedBinding(),
      scenarios: scenarios,
      modes: [.constrained],
      repeatCount: 1)

    let report = await subset.run()
    print(report.summary(attemptsDirectory))

    XCTAssertEqual(
      report.harnessFailures, [],
      "a wrong model answer is not a harness failure; only these fail the suite")
    XCTAssertEqual(report.records.count, 2, "every attempt writes a record, right or wrong")
    let written = try FileManager.default.contentsOfDirectory(atPath: attemptsDirectory.path)
      .sorted()
    XCTAssertEqual(
      written, scenarios.map { "\($0.id)-constrained-1.json" }.sorted(),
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
  }
}

/// `DeviceEngineBinding` over the scripted adapter: no engine, no native loop, and therefore no
/// §6.4 figures at all — a harness that measured nothing would be the wrong kind of silence, so
/// this one states nothing rather than inventing it.
@MainActor
private final class ScriptedBinding: DeviceEngineBinding {
  let backend = "scripted"

  func configuration(for mode: AttemptMode) -> AdapterConfiguration { .none }

  func factory(mode: AttemptMode) -> AdapterFactory {
    { _ in
      AdapterHandle(
        adapter: ModelAdapter.host(
          DiagnosticAdapter(), identity: "scripted:device-diagnostic"),
        identity: "scripted:device-diagnostic",
        close: {})
    }
  }

  func startAttempt() {}

  func snapshot() async -> GenerationSnapshot { GenerationSnapshot() }

  func awaitFirstToken(ordinal: Int, seconds: TimeInterval) async -> Bool { false }

  func decodeReasons() async -> [String] { [] }

  func lastGenerationCancelled() async -> Bool? { nil }

  func finishAttempt() async -> [String] { [] }

  func measures(generation: GenerationSnapshot, freshProcess: Bool) -> [Measure] { [] }

  func loadCloseCycles() async -> [CloseCycle]? { nil }
}

/// Answers the two scripted scenarios from the prompt alone, so one adapter serves every attempt:
/// `straightforward-add` gets **one** milk where the scenario asks for two — a wrong answer, on
/// purpose — and `ambiguous-quantity` gets the `ask_user` the scenario expects.
private struct DiagnosticAdapter: PizcoModelAdapter {
  func generate(_ request: HostModelRequest, emitter: any Emitter) async {
    let transcript = request.messages.map(\.jsonString).joined(separator: " ")
    let response: ModelResponse
    if transcript.range(of: "apples", options: .caseInsensitive) != nil {
      response = ModelResponse(text: "How many apples would you like?", finishReason: .askUser)
    } else if transcript.contains("add_item") {
      response = ModelResponse(text: "Added.", finishReason: .stop)
    } else {
      let arguments =
        (try? JSONValue(
          // Deliberately wrong: the scenario's predicate asks for two.
          jsonString: #"{"name":"milk","quantity":1,"request_id":"diagnostic-milk"}"#))
        ?? JSONValue.null
      response = ModelResponse(
        text: "",
        actions: [ModelAction(id: "act-diagnostic-1", toolName: "add_item", arguments: arguments)],
        finishReason: .toolCalls)
    }
    _ = await emitter.complete(response)
  }
}
