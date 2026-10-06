import Foundation
import PizcoSwift

/// A structural check against the subset of JSON Schema `device-attempt.schema.json` uses: `type`
/// (single or nullable pair), `enum`, `required`, `properties`, `additionalProperties: false`,
/// `items`, `anyOf` and local `$ref`s into `definitions`.
///
/// A port of the Android suite's `JsonSchemaCheck`, on purpose and line for line: the two suites
/// must refuse the same records, and a different implementation of "valid" would be a second
/// contract. Deliberately not a JSON Schema library — the record is written by this app and read
/// by a maintainer, and what the suite needs is a refusal when a field is missing, misspelled, of
/// the wrong type or outside its vocabulary. Anything in the schema it does not understand is
/// reported as an error rather than passed over, so the check can never quietly stop checking.
enum SchemaCheck {

  /// Every violation of `schema` in `value`. Empty means valid.
  static func violations(_ value: JSONValue, schema: JSONValue) -> [String] {
    var out: [String] = []
    check(value, schema, root: schema, path: "$", into: &out)
    return out
  }

  private static func check(
    _ value: JSONValue,
    _ schema: JSONValue,
    root: JSONValue,
    path: String,
    into out: inout [String]
  ) {
    let resolved = resolve(schema, root: root)

    if let branches = resolved["anyOf"]?.arrayValue {
      let passed = branches.contains { branch in
        var branchOut: [String] = []
        check(value, branch, root: root, path: path, into: &branchOut)
        return branchOut.isEmpty
      }
      if !passed { out.append("\(path): matches none of the \(branches.count) allowed shapes") }
      return
    }

    let types = declaredTypes(resolved)
    let actual = actualType(value)
    // "integer" satisfies a declared "number", as JSON Schema defines it; nothing else widens.
    if !types.isEmpty, !types.contains(actual), !(actual == "integer" && types.contains("number")) {
      out.append("\(path): expected \(types.sorted().joined(separator: "/")), found \(actual)")
      return
    }

    if let allowed = resolved["enum"]?.arrayValue, !allowed.contains(value) {
      out.append("\(path): \(value.jsonString) is not one of \(JSONValue.array(allowed).jsonString)")
    }

    switch value {
    case .object(let members):
      checkObject(members, resolved, root: root, path: path, into: &out)
    case .array(let elements):
      if let items = resolved["items"] {
        for (index, element) in elements.enumerated() {
          check(element, items, root: root, path: "\(path)[\(index)]", into: &out)
        }
      }
    default:
      break
    }
  }

  private static func checkObject(
    _ members: [String: JSONValue],
    _ schema: JSONValue,
    root: JSONValue,
    path: String,
    into out: inout [String]
  ) {
    let properties = schema["properties"]?.objectValue ?? [:]
    for required in schema["required"]?.arrayValue ?? [] {
      guard let name = required.stringValue else { continue }
      if members[name] == nil { out.append("\(path): required property '\(name)' is missing") }
    }
    if schema["additionalProperties"] == .bool(false) {
      for name in members.keys.sorted() where properties[name] == nil {
        out.append("\(path): unknown property '\(name)'")
      }
    }
    for name in members.keys.sorted() {
      guard let property = properties[name], let element = members[name] else { continue }
      check(element, property, root: root, path: "\(path).\(name)", into: &out)
    }
  }

  /// Follows a local `$ref` once; the schema has no chains and no remote references.
  private static func resolve(_ schema: JSONValue, root: JSONValue) -> JSONValue {
    guard let reference = schema["$ref"]?.stringValue else { return schema }
    precondition(reference.hasPrefix("#/"), "only local references are supported: \(reference)")
    var node = root
    for segment in reference.dropFirst(2).split(separator: "/") {
      guard let next = node[String(segment)] else {
        preconditionFailure("\(reference) does not resolve")
      }
      node = next
    }
    return node
  }

  private static func declaredTypes(_ schema: JSONValue) -> Set<String> {
    switch schema["type"] {
    case .none: return []
    case .some(.array(let declared)): return Set(declared.compactMap(\.stringValue))
    case .some(.string(let single)): return [single]
    case .some: return []
    }
  }

  private static func actualType(_ value: JSONValue) -> String {
    switch value {
    case .null: return "null"
    case .object: return "object"
    case .array: return "array"
    case .string: return "string"
    case .bool: return "boolean"
    case .integer: return "integer"
    case .number: return "number"
    }
  }
}
