import Foundation

/// A JSON document, as a value.
///
/// The facade's boundary is JSON text in `String`s: tool arguments and results, store state,
/// snapshots and model responses all cross it encoded. `JSONValue` is what a Swift tool, store or
/// policy reads and writes instead of parsing that text itself.
///
/// Integers and fractional numbers are distinct cases because core's schema subset distinguishes
/// `integer` from `number`, and a tool that answers `1.0` where the schema says `integer` is
/// rejected by core, not by the bridge.
public enum JSONValue: Sendable, Equatable {
  case null
  case bool(Bool)
  case integer(Int64)
  case number(Double)
  case string(String)
  case array([JSONValue])
  case object([String: JSONValue])
}

/// Why a JSON string could not be read or written.
public struct JSONError: Error, Sendable, Equatable, CustomStringConvertible {
  public let message: String
  public init(_ message: String) { self.message = message }
  public var description: String { message }
}

extension JSONValue {
  /// Parses JSON text. Accepts a top-level fragment, which the facade never sends but a tool may.
  public init(jsonString: String) throws {
    guard let data = jsonString.data(using: .utf8) else {
      throw JSONError("not UTF-8")
    }
    let object: Any
    do {
      object = try JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed])
    } catch {
      throw JSONError("not JSON: \(error.localizedDescription)")
    }
    self = try JSONValue(foundation: object)
  }

  /// The JSON text of this value, with object keys sorted so two equal values render identically.
  public var jsonString: String {
    guard
      let data = try? JSONSerialization.data(
        withJSONObject: foundationObject,
        options: [.sortedKeys, .fragmentsAllowed, .withoutEscapingSlashes]
      ),
      let text = String(data: data, encoding: .utf8)
    else {
      return "null"
    }
    return text
  }

  init(foundation object: Any) throws {
    switch object {
    case is NSNull:
      self = .null
    case let number as NSNumber:
      if CFGetTypeID(number) == CFBooleanGetTypeID() {
        self = .bool(number.boolValue)
      } else if let integer = JSONValue.exactInteger(number) {
        self = .integer(integer)
      } else {
        self = .number(number.doubleValue)
      }
    case let string as String:
      self = .string(string)
    case let array as [Any]:
      self = .array(try array.map { try JSONValue(foundation: $0) })
    case let dictionary as [String: Any]:
      var members: [String: JSONValue] = [:]
      for (key, value) in dictionary { members[key] = try JSONValue(foundation: value) }
      self = .object(members)
    default:
      throw JSONError("unsupported JSON value \(type(of: object))")
    }
  }

  private static func exactInteger(_ number: NSNumber) -> Int64? {
    // `JSONSerialization` hands back an `NSNumber` whose Objective-C type tells integers from
    // doubles; `1.0` in the text is a double and must not become an `integer`.
    switch String(cString: number.objCType) {
    case "c", "C", "s", "S", "i", "I", "l", "L", "q", "Q": return number.int64Value
    default: return nil
    }
  }

  var foundationObject: Any {
    switch self {
    case .null: return NSNull()
    case .bool(let value): return NSNumber(value: value)
    case .integer(let value): return NSNumber(value: value)
    case .number(let value): return NSNumber(value: value)
    case .string(let value): return value
    case .array(let values): return values.map(\.foundationObject)
    case .object(let members): return members.mapValues(\.foundationObject)
    }
  }
}

extension JSONValue {
  public subscript(key: String) -> JSONValue? {
    guard case .object(let members) = self else { return nil }
    return members[key]
  }

  public var stringValue: String? {
    guard case .string(let value) = self else { return nil }
    return value
  }

  public var integerValue: Int64? {
    switch self {
    case .integer(let value): return value
    case .number(let value) where value == value.rounded(): return Int64(value)
    default: return nil
    }
  }

  public var boolValue: Bool? {
    guard case .bool(let value) = self else { return nil }
    return value
  }

  public var arrayValue: [JSONValue]? {
    guard case .array(let values) = self else { return nil }
    return values
  }

  public var objectValue: [String: JSONValue]? {
    guard case .object(let members) = self else { return nil }
    return members
  }
}
