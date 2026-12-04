import PizcoKotlin
import PizcoSwift
import XCTest

/// Every committed `pizco-model-llama` fixture, replayed through the exported Kotlin bridge.
///
/// The fixtures are the shared contract (R-153): the same files the Kotlin common suite replays on
/// jvm, android, js, iosArm64, iosSimulatorArm64 and macosArm64, and the JVM adapter replays again.
/// Replaying them from Swift is what makes "one action protocol across platforms" checkable rather
/// than asserted — and it is why the bridge answers `prepare` in exactly a fixture's `expected`
/// shape, so this compares JSON with JSON and carries no second expectation.
///
/// This suite lives in `PizcoSwiftTests`, not in `PizcoLlamaTests`, deliberately: the bridge is
/// pure Kotlin inside `Pizco.xcframework` and links no engine, so it runs on the iOS Simulator,
/// where nothing that links llama.cpp can be built (R-152).
final class BridgeParityTests: XCTestCase {

  // MARK: prepare

  func testEveryPrepareFixtureMatches() throws {
    for (file, fixture) in try group("prepare") {
      let input = try XCTUnwrap(fixture["input"], file)
      let answer = try JSONValue(
        jsonString: KLlamaBridge.shared.prepare(
          hostRequestJson: try hostRequest(try XCTUnwrap(input["request"], file)),
          constrained: try XCTUnwrap(input["constrained"]?.boolValue, file)))
      XCTAssertEqual(answer["prepared"], fixture["expected"], file)
    }
  }

  // MARK: decode

  func testEveryDecodeFixtureMatches() throws {
    for (file, fixture) in try group("decode") {
      let input = try XCTUnwrap(fixture["input"], file)
      let expected = try XCTUnwrap(fixture["expected"], file)
      let answer = try JSONValue(
        jsonString: KLlamaBridge.shared.decode(
          output: try XCTUnwrap(input["output"]?.stringValue, file),
          hostRequestJson: decodeRequest(named: input["tools"]?.arrayValue ?? []),
          stoppedOnLength: input["stoppedOnLength"]?.boolValue ?? false))

      switch try XCTUnwrap(expected["kind"]?.stringValue, file) {
      case "response":
        let response = try XCTUnwrap(answer["response"], file)
        XCTAssertEqual(
          try mintedIdsReplaced(in: response, with: input["actionIds"]?.arrayValue ?? [], file),
          expected["response"],
          file)
      case "invalid":
        XCTAssertEqual(answer["invalid"], expected["reason"], file)
      case "truncated":
        XCTAssertEqual(answer["truncated"], expected["reason"], file)
      case let kind:
        XCTFail("\(file): unknown expected kind \(kind)")
      }
    }
  }

  /// The ids the bridge mints are its own — the fixture's are the ids the Kotlin suite's injected
  /// minter hands out. They are compared by shape and position: the value cannot be the fixture's,
  /// and a decode that minted no id, minted the same id twice or minted one for the wrong action
  /// still fails.
  private func mintedIdsReplaced(
    in response: JSONValue,
    with expected: [JSONValue],
    _ file: String
  ) throws -> JSONValue {
    guard let actions = response["actions"]?.arrayValue, !actions.isEmpty else { return response }
    XCTAssertEqual(actions.count, expected.count, "\(file): one minted id per action")
    var seen = Set<String>()
    let replaced = try zip(actions, expected).map { action, want -> JSONValue in
      var members = try XCTUnwrap(action.objectValue, file)
      let minted = try XCTUnwrap(members["id"]?.stringValue, file)
      XCTAssertTrue(minted.hasPrefix("act_"), "\(file): \(minted) is not a minted action id")
      XCTAssertTrue(seen.insert(minted).inserted, "\(file): \(minted) was minted twice")
      members["id"] = want
      return .object(members)
    }
    var members = try XCTUnwrap(response.objectValue, file)
    members["actions"] = .array(replaced)
    return .object(members)
  }

  /// Decoding needs the tool *names* and nothing else, which is what a decode fixture records. The
  /// schema below is what `Schema.Obj(emptyMap()).toJsonSchema()` renders.
  private func decodeRequest(named tools: [JSONValue]) -> String {
    JSONValue.object([
      "format": .integer(2),
      "instructions": .string("decode fixture"),
      "messages": .array([]),
      "tools": .array(
        tools.map { name in
          .object([
            "name": name,
            "version": .integer(1),
            "description": .string("the \(name.stringValue ?? "") tool"),
            "inputSchemaJson": .string(
              #"{"additionalProperties":false,"properties":{},"required":[],"type":"object"}"#),
          ])
        }),
      "limits": .object([:]),
    ]).jsonString
  }

  // MARK: images

  /// The llama protocol takes no image input (P-12): a format-2 request with an image part, or
  /// with resolved `images`, is an `invalid` answer from Swift too, never a throw.
  func testARequestCarryingAnImageIsRefused() throws {
    let ref: JSONValue = .object([
      "id": .string("img-1"),
      "mediaType": .string("image/png"),
      "byteCount": .integer(4),
      "sha256": .string(String(repeating: "c", count: 64)),
    ])
    let imagePart: JSONValue = .object([
      "type": .string("user"),
      "content": .array([.object(["type": .string("image"), "ref": ref])]),
    ])
    let image: JSONValue = .object([
      "id": .string("img-1"), "mediaType": .string("image/png"), "byteCount": .integer(4),
      "sha256": .string(String(repeating: "c", count: 64)), "data": .string("AAECAw=="),
    ])
    for (label, messages, images) in [
      ("image part", [imagePart], [JSONValue]()),
      ("images", [JSONValue](), [image]),
    ] {
      let request = JSONValue.object([
        "format": .integer(2),
        "instructions": .string("x"),
        "messages": .array(messages),
        "tools": .array([]),
        "limits": .object([:]),
        "images": .array(images),
      ]).jsonString
      let answer = try JSONValue(
        jsonString: KLlamaBridge.shared.prepare(hostRequestJson: request, constrained: true))
      XCTAssertTrue(
        answer["invalid"]?.stringValue?.contains("image input") == true, "\(label): \(answer)")
    }
  }

  // MARK: extract

  func testEveryExtractFixtureMatches() throws {
    for (file, fixture) in try group("extract") {
      let extractor = KLlamaExtractor()
      let chunks = try XCTUnwrap(fixture["input"]?["chunks"]?.arrayValue, file)
      let emissions = chunks.map { chunk in
        extractor.feed(text: chunk.stringValue ?? "").map(JSONValue.string) ?? .null
      }
      let expected = try XCTUnwrap(fixture["expected"], file)
      XCTAssertEqual(.array(emissions), expected["emissions"], file)
      XCTAssertEqual(
        extractor.finish().map(JSONValue.string) ?? .null, expected["finish"] ?? .null, file)
    }
  }

  // MARK: - the fixtures, and the host request they become

  /// `pizco-model-llama/fixtures`, read from the source tree.
  ///
  /// Not a SwiftPM resource: the files live in the Kotlin module that owns them and a `.copy`
  /// resource must sit inside the target's own directory, which would mean a second copy that can
  /// drift. The path is `#filePath`-relative, which the iOS Simulator reads as readily as the Mac
  /// because a simulator test process is an ordinary process on this file system.
  private static let fixtures = URL(filePath: #filePath)
    .deletingLastPathComponent()  // PizcoSwiftTests
    .deletingLastPathComponent()  // Tests
    .deletingLastPathComponent()  // PizcoSwift
    .deletingLastPathComponent()  // swift
    .deletingLastPathComponent()  // <repository root>
    .appending(path: "pizco-model-llama/fixtures")

  private func group(_ name: String) throws -> [(String, JSONValue)] {
    let directory = BridgeParityTests.fixtures.appending(path: name)
    let files = try FileManager.default
      .contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
      .filter { $0.pathExtension == "json" }
      .sorted { $0.lastPathComponent < $1.lastPathComponent }
    XCTAssertFalse(files.isEmpty, "no fixtures under \(directory.path)")
    return try files.map { url in
      let fixture = try JSONValue(jsonString: try String(contentsOf: url, encoding: .utf8))
      XCTAssertEqual(
        fixture["name"]?.stringValue,
        url.deletingPathExtension().lastPathComponent,
        "\(name)/\(url.lastPathComponent): name does not match the file name")
      return ("\(name)/\(url.lastPathComponent)", fixture)
    }
  }

  /// A fixture's request as the facade's `HostModelRequest`, which is what the bridge takes.
  ///
  /// The one real conversion is the tool schema: a fixture records core's `Schema` encoding, while
  /// every host adapter — this one included — is shown the JSON Schema `Schema.toJsonSchema()`
  /// renders. Nothing else moves: the instructions, the message transcript and the limits are the
  /// same shapes on both sides.
  private func hostRequest(_ request: JSONValue) throws -> String {
    var members: [String: JSONValue] = [
      "format": .integer(2),
      "instructions": request["instructions"] ?? .string(""),
      "messages": request["messages"] ?? .array([]),
      "tools": .array(
        try (request["tools"]?.arrayValue ?? []).map { spec in
          .object([
            "name": try XCTUnwrap(spec["name"]),
            "version": try XCTUnwrap(spec["version"]),
            "description": try XCTUnwrap(spec["description"]),
            "inputSchemaJson": .string(
              try jsonSchema(try XCTUnwrap(spec["inputSchema"]), isObjectSchema: true).jsonString),
          ])
        }),
      "limits": request["limits"] ?? .object([:]),
    ]
    if let hint = request["repairHint"] { members["repairHint"] = hint }
    return JSONValue.object(members).jsonString
  }

  /// Core's `Schema` encoding rendered as the JSON Schema subset, mirroring `Schema.toJsonSchema()`.
  ///
  /// Test-only, and it cannot drift silently: a prepare fixture's expected system message embeds the
  /// very text this produces, so a wrong rendering fails `testEveryPrepareFixtureMatches` naming the
  /// fixture.
  ///
  /// `isObjectSchema` is the top level, where a fixture carries no `"type"` because `ToolSpec`
  /// declares the concrete `Schema.Obj` and a concrete class needs no discriminator.
  private func jsonSchema(_ schema: JSONValue, isObjectSchema: Bool = false) throws -> JSONValue {
    var out: [String: JSONValue] = [:]
    if let description = schema["description"] { out["description"] = description }

    switch isObjectSchema ? "object" : (schema["type"]?.stringValue ?? "") {
    case "object":
      let properties = try XCTUnwrap(schema["properties"]?.objectValue)
      // `JSONValue` holds an object as a dictionary and renders it with sorted keys, so the
      // property order this produces is alphabetical whatever the fixture's own order was. That is
      // fine while the fixtures declare them alphabetically, and it is not assumed: the rendered
      // schema is part of the system message a prepare fixture pins, so a fixture that declared
      // them in any other order fails `testEveryPrepareFixtureMatches` naming that fixture.
      let names = properties.keys.sorted()
      out["type"] = .string("object")
      out["properties"] = .object(try properties.mapValues { try jsonSchema($0) })
      out["required"] = schema["required"] ?? .array(names.map(JSONValue.string))
      out["additionalProperties"] = .bool(false)
    case "nullable":
      out["anyOf"] = .array([
        try jsonSchema(try XCTUnwrap(schema["inner"])), .object(["type": .string("null")]),
      ])
    case "array":
      out["type"] = .string("array")
      out["items"] = try jsonSchema(try XCTUnwrap(schema["items"]))
      copy(["minItems", "maxItems"], from: schema, into: &out)
    case "string":
      out["type"] = .string("string")
      copy(["enum", "minLength", "maxLength"], from: schema, into: &out)
    case "integer", "number":
      out["type"] = try XCTUnwrap(schema["type"])
      copy(["minimum", "maximum"], from: schema, into: &out)
    case "boolean":
      out["type"] = .string("boolean")
    case let type:
      XCTFail("unsupported schema type \(type); extend this helper to match Schema.toJsonSchema()")
    }
    return .object(out)
  }

  private func copy(
    _ keys: [String],
    from schema: JSONValue,
    into out: inout [String: JSONValue]
  ) {
    for key in keys where schema[key] != nil { out[key] = schema[key] }
  }
}
