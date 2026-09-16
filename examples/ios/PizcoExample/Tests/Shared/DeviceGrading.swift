import Foundation
import PizcoSwift

//
//  DeviceGrading.swift — the event trace design §6.2's grading reads, built on this side and
//  graded on the other (R-202).
//
//  There is **one** grading algorithm, in `pizco-model-llama`, and this suite does not own a second
//  one: it records the same `GradeEvent` sequence the JVM and Android suites record, hands it to
//  `Grading.grade(traceJson:)` as JSON, and writes the answer into the record verbatim. A device
//  record and an evaluation record therefore say the same thing about the same events.
//

/// One event the grading reads, in the vocabulary the Kotlin `GradeEvent` declares.
enum GradeEvent: Encodable, Sendable {
  case turnStarted
  case responseCompleted(finishReason: FinishReason, actions: Int)
  case responseFailed(code: String)
  case repairRequested(reason: String)
  case actionRejected(toolName: String, code: String, message: String)
  case actionCompleted(toolName: String, outcome: String)
  case actionDeduplicated(toolName: String)

  private enum CodingKeys: String, CodingKey {
    case type, finishReason, actions, code, reason, toolName, message, outcome
  }

  func encode(to encoder: any Encoder) throws {
    var container = encoder.container(keyedBy: CodingKeys.self)
    switch self {
    case .turnStarted:
      try container.encode("turn_started", forKey: .type)
    case .responseCompleted(let finishReason, let actions):
      try container.encode("response_completed", forKey: .type)
      try container.encode(finishReason.rawValue, forKey: .finishReason)
      try container.encode(actions, forKey: .actions)
    case .responseFailed(let code):
      try container.encode("response_failed", forKey: .type)
      try container.encode(code, forKey: .code)
    case .repairRequested(let reason):
      try container.encode("repair_requested", forKey: .type)
      try container.encode(reason, forKey: .reason)
    case .actionRejected(let toolName, let code, let message):
      try container.encode("action_rejected", forKey: .type)
      try container.encode(toolName, forKey: .toolName)
      try container.encode(code, forKey: .code)
      try container.encode(message, forKey: .message)
    case .actionCompleted(let toolName, let outcome):
      try container.encode("action_completed", forKey: .type)
      try container.encode(toolName, forKey: .toolName)
      try container.encode(outcome, forKey: .outcome)
    case .actionDeduplicated(let toolName):
      try container.encode("action_deduplicated", forKey: .type)
      try container.encode(toolName, forKey: .toolName)
    }
  }
}

/// One attempt's trace, as the bridge reads it.
struct GradeTrace: Encodable, Sendable {
  var format: Int = Grading.format
  var events: [GradeEvent]
  var predicateNames: [String]
  var failedPredicates: [String]
  var status: String?
  var terminal: String?
}

enum GradeTraceError: Error, CustomStringConvertible {
  case refused(String)
  case unreadable(String)

  var description: String {
    switch self {
    case .refused(let reason): return "the grading bridge refused the trace: \(reason)"
    case .unreadable(let answer): return "the grading bridge answered \(answer)"
    }
  }
}

extension GradeTrace {
  /// Grades this trace through the one Kotlin algorithm and decodes its answer.
  func graded() throws -> AttemptGrades {
    let json = String(decoding: try JSONEncoder().encode(self), as: UTF8.self)
    let answer = Grading.grade(traceJson: json)
    guard let data = answer.data(using: .utf8) else { throw GradeTraceError.unreadable(answer) }
    struct Answer: Decodable {
      var grades: AttemptGrades?
      var invalid: String?
    }
    let decoded = try JSONDecoder().decode(Answer.self, from: data)
    if let invalid = decoded.invalid { throw GradeTraceError.refused(invalid) }
    guard let grades = decoded.grades else { throw GradeTraceError.unreadable(answer) }
    return grades
  }
}

/// Collects the model's own terminal responses, each stamped with the number of run events the
/// model had applied when it was recorded.
///
/// The two streams reach this suite through different isolation domains — core's events arrive on
/// the model's event loop, the adapter's responses through the emitter — so a marker is recorded on
/// the main actor, **before** the response is handed on to the facade. Core cannot yet have reacted
/// to it, so every event of that response's own window is stamped later than the marker (R-203).
@MainActor
final class ResponseRecorder {
  private(set) var markers: [(seen: Int, event: GradeEvent)] = []

  func record(seen: Int, _ event: GradeEvent) {
    markers.append((seen, event))
  }

  func reset() { markers.removeAll() }

  /// The whole trace, in order: `events` are the run's, `dropped` is how many the model's bounded
  /// window discarded from the front, so a marker's stamp still lands where it belongs.
  func trace(events: [Event], dropped: Int) -> [GradeEvent] {
    var out: [GradeEvent] = []
    var names: [String: String] = [:]
    var next = 0
    for (offset, event) in events.enumerated() {
      let seen = dropped + offset
      while next < markers.count && markers[next].seen <= seen {
        out.append(markers[next].event)
        next += 1
      }
      if let translated = Self.translate(event, names: &names) { out.append(translated) }
    }
    while next < markers.count {
      out.append(markers[next].event)
      next += 1
    }
    return out
  }

  /// Core's event, in the grading vocabulary. Anything grading does not read is left out.
  private static func translate(_ event: Event, names: inout [String: String]) -> GradeEvent? {
    switch event.kind {
    case .turnStarted:
      return .turnStarted
    case .repairRequested(let reason):
      return .repairRequested(reason: reason)
    case .actionValidated(_, let actionKey, let toolName, _):
      if let actionKey, let toolName { names[actionKey] = toolName }
      return nil
    case .actionStarted(_, let actionKey, let toolName):
      if let actionKey, let toolName { names[actionKey] = toolName }
      return nil
    case .actionRejected(_, _, let toolName, let reason):
      // The facade's rejection carries one free-text field, `"<code>: <message>"`, code first.
      let parts = reason.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
      let code = parts.first.map(String.init)?.trimmingCharacters(in: .whitespaces) ?? reason
      let message =
        parts.count > 1 ? String(parts[1]).trimmingCharacters(in: .whitespaces) : ""
      return .actionRejected(toolName: toolName ?? unavailable, code: code, message: message)
    case .actionDeduplicated(_, let actionKey, _):
      return .actionDeduplicated(toolName: name(of: actionKey, names))
    case .actionCompleted(_, let actionKey, let resultJson):
      return .actionCompleted(
        toolName: name(of: actionKey, names), outcome: Self.outcome(resultJson))
    default:
      return nil
    }
  }

  private static func name(of actionKey: String?, _ names: [String: String]) -> String {
    guard let actionKey else { return unavailable }
    return names[actionKey] ?? unavailable
  }

  /// `ToolOutcome` as the Kotlin recorder words it: `success`, or `failure(<code>)`.
  private static func outcome(_ resultJson: String) -> String {
    guard let value = try? JSONValue(jsonString: resultJson) else { return unavailable }
    let kind = value["type"]?.stringValue ?? unavailable
    if kind == "failure" { return "failure(\(value["code"]?.stringValue ?? unavailable))" }
    return kind
  }

  private static let unavailable = "unavailable"
}
