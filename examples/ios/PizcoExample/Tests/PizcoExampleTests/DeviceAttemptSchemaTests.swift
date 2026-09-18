import PizcoSwift
import XCTest

@testable import PizcoExample

/// `device-attempt.schema.json` is one contract in two languages: the Android suite writes Kotlin
/// records against it and this suite writes Swift ones. The parity test is that a record this
/// suite produces validates against **that same file**, checked by a port of the Android suite's
/// own structural check (R-190).
final class DeviceAttemptSchemaTests: XCTestCase {

  private var schema: JSONValue!

  override func setUpWithError() throws {
    let directory = try bundledScenariosDirectory(in: Bundle(for: Self.self))
    let text = try String(
      contentsOf: directory.appendingPathComponent("device-attempt.schema.json"), encoding: .utf8)
    schema = try JSONValue(jsonString: text)
  }

  /// The terminal vocabulary the schema prescribes (R-220), pinned here so neither writer can
  /// drift back to a platform's own spelling: this suite wrote `exhausted` with the limit dropped
  /// and a bare failure code, and Android wrote the Kotlin class's simple name, for the same run.
  func testTheTerminalVocabularyIsTheOneTheSchemaDescribes() throws {
    XCTAssertNil(RunTerminal.label(nil))
    XCTAssertEqual(RunTerminal.label(.completed(text: "ok")), "completed")
    XCTAssertEqual(RunTerminal.label(.awaitingInput(question: "?")), "awaiting_input")
    XCTAssertEqual(RunTerminal.label(.awaitingConfirmation(nil)), "awaiting_confirmation")
    XCTAssertEqual(
      RunTerminal.label(.exhausted(limit: "WALL_DEADLINE")), "exhausted(WALL_DEADLINE)")
    XCTAssertEqual(RunTerminal.label(.exhausted(limit: "REPAIRS")), "exhausted(REPAIRS)")
    XCTAssertEqual(
      RunTerminal.label(.failed(RunFailure(code: "model_error", message: "boom"))),
      "failed(model_error)")
    // The facade can report a failed run without the failure; `unknown` is the code then, because
    // the vocabulary has no place for a value Kotlin can never write.
    XCTAssertEqual(RunTerminal.label(.failed(nil)), "failed(unknown)")
    XCTAssertEqual(RunTerminal.label(.busy), "busy")

    // And the schema says so, in the field the record carries it in.
    guard
      case .object(let root) = schema!,
      case .object(let definitions)? = root["definitions"],
      case .object(let finalGrade)? = definitions["finalGrade"],
      case .object(let properties)? = finalGrade["properties"],
      case .object(let terminal)? = properties["terminal"],
      case .string(let described)? = terminal["description"]
    else {
      return XCTFail("the schema's finalGrade.terminal carries no description")
    }
    for form in ["completed", "awaiting_confirmation", "exhausted(<limit>)", "failed(<code>)"] {
      XCTAssertTrue(
        described.contains(form), "the schema's terminal description must name \(form)")
    }
  }

  func testTheSchemaDeclaresFormatOne() throws {
    XCTAssertEqual(
      schema["properties"]?["format"]?["enum"],
      .array([.integer(Int64(DeviceAttempt.format))]))
  }

  /// A complete record — including the iOS memory terms and the `phys_footprint` close cycles —
  /// validates against the shared schema.
  func testAWrittenRecordValidatesAgainstTheSharedSchema() throws {
    let record = DeviceAttempt(
      scenario: "straightforward-add",
      mode: .constrained,
      repeatIndex: 1,
      warmUp: true,
      outcome: .passed,
      grades: AttemptGrades(
        responses: [
          ResponseGrade(
            index: 0,
            envelope: .valid,
            arguments: .valid,
            effect: EffectGrade(
              policyOutcomes: ["add_item: completed(success)"],
              predicateRefs: ["present 2 × milk", "ledgerLength"]))
        ],
        envelopeCounts: ["VALID": 1],
        argumentCounts: ["VALID": 1],
        final: FinalGrade(terminal: "completed", status: "passed")),
      predicates: [
        PredicateVerdict(name: "present 2 × milk", passed: true, detail: "the repository holds 1 item(s)"),
        PredicateVerdict(name: "ledgerLength", passed: true, detail: "1, expected 1"),
      ],
      cancellation: nil,
      device: DeviceIdentity(
        model: "iPhone 13 mini", os: "iOS 18.2", backend: "metal", build: .release),
      thermalState: "nominal",
      loadCloseCycles: [
        CloseCycle(
          cycle: 1, rssBytes: nil, pssBytes: nil, label: "after close, cycle 1 of 3",
          footprintBytes: 412_000_000),
        CloseCycle(
          cycle: 2, rssBytes: nil, pssBytes: nil, label: "after close, cycle 2 of 3",
          footprintBytes: 414_000_000),
        CloseCycle(
          cycle: 3, rssBytes: nil, pssBytes: nil,
          label: "after close, cycle 3 of 3; the figure was not available",
          footprintBytes: nil),
      ],
      measures: [
        Measure(term: .modelLoad, value: 812, unit: .milliseconds, label: nil),
        Measure(
          term: .footprintSampled, value: 1.43e9, unit: .bytes,
          label: "sampled every 500 ms over load plus generation"),
        Measure(term: .decodeRate, value: 18.4, unit: .tokensPerSecond, label: nil),
        Measure(term: .promptTokens, value: 412, unit: .tokens, label: nil),
        Measure(term: .contextOccupancy, value: 0.1, unit: .ratio, label: "412 of nCtx 4096"),
        Measure(term: .nativeFirstToken, value: nil, unit: .milliseconds, label: "no token"),
      ])

    let encoded = try JSONValue(jsonString: record.jsonText())
    XCTAssertEqual(SchemaCheck.violations(encoded, schema: schema), [])
  }

  /// A cancellation record carries the whole contract block, and it validates too.
  func testACancellationRecordValidates() throws {
    let record = DeviceAttempt(
      scenario: "cancel-during-generation",
      mode: .unconstrained,
      repeatIndex: 2,
      warmUp: false,
      outcome: .cancelled,
      grades: AttemptGrades(
        responses: [ResponseGrade(index: 0, envelope: .notEvaluated, arguments: .na)],
        envelopeCounts: ["NOT_EVALUATED": 1],
        argumentCounts: ["NA": 1],
        final: FinalGrade(status: "cancelled")),
      cancellation: CancellationContract(
        started: true,
        requested: true,
        nativeExitedWithinBound: true,
        boundMillis: 2000,
        latencyMillis: 140,
        noEventsAfterExit: true,
        engineReusable: true,
        // The probe's own generation: it decoded, and the run's wall budget is what stopped it —
        // a harness bound, not an engine that failed (R-225).
        probeStop: "DEADLINE",
        probeTokens: 7),
      device: DeviceIdentity(
        model: "iPhone 13 mini", os: "iOS 18.2", backend: "metal", build: .release),
      thermalState: nil,
      loadCloseCycles: nil)

    let encoded = try JSONValue(jsonString: record.jsonText())
    XCTAssertEqual(SchemaCheck.violations(encoded, schema: schema), [])
  }

  /// The check must refuse, or the assertions above prove nothing. The same three refusals the
  /// Android suite asserts: a missing field, an unknown one, and a value outside its vocabulary.
  func testTheCheckRefusesAMissingFieldAnUnknownOneAndAValueOutsideItsVocabulary() throws {
    let record = DeviceAttempt(
      scenario: "s",
      mode: .constrained,
      repeatIndex: 1,
      warmUp: false,
      outcome: .passed,
      grades: AttemptGrades(),
      cancellation: nil,
      device: DeviceIdentity(model: "m", os: "o", backend: "metal", build: .debug),
      thermalState: nil,
      loadCloseCycles: nil)
    let valid = try XCTUnwrap(try JSONValue(jsonString: record.jsonText()).objectValue)

    XCTAssertEqual(
      SchemaCheck.violations(.object(valid.filter { $0.key != "outcome" }), schema: schema),
      ["$: required property 'outcome' is missing"])
    XCTAssertEqual(
      SchemaCheck.violations(
        .object(valid.merging(["extra": .integer(1)]) { _, new in new }), schema: schema),
      ["$: unknown property 'extra'"])
    XCTAssertEqual(
      SchemaCheck.violations(
        .object(valid.merging(["mode": .string("greedy")]) { _, new in new }), schema: schema),
      ["$.mode: \"greedy\" is not one of [\"constrained\",\"unconstrained\"]"])
    XCTAssertEqual(
      SchemaCheck.violations(
        .object(valid.merging(["repeat": .string("one")]) { _, new in new }), schema: schema),
      ["$.repeat: expected integer, found string"])
  }

  /// Every measure term this suite can write is in the schema's vocabulary, and the iOS rows §6.4
  /// names are among them.
  func testEveryIosMeasureTermIsInTheSchemasVocabulary() throws {
    let allowed = Set(
      (schema["definitions"]?["measure"]?["properties"]?["term"]?["enum"]?.arrayValue ?? [])
        .compactMap(\.stringValue))
    for term: MeasureTerm in [
      .preLoadBaselineFootprint, .footprintSampled, .afterCloseFootprint,
      .modelLoad, .nativeFirstToken, .firstVisibleOutput, .endToEnd, .tokensGenerated,
      .decodeRate, .promptTokens, .contextOccupancy,
    ] {
      XCTAssertTrue(allowed.contains(term.rawValue), "\(term.rawValue) is not in the schema")
    }
  }
}
