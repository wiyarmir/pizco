import Foundation
import PizcoSwift

//
//  DeviceGrading.swift — the event trace design §6.2's grading reads, built on this side and
//  graded on the other (R-202).
//
//  There is **one** grading algorithm, in `pizco-model-llama`, and this suite does not own a second
//  one: it translates **core's own events** into the `GradeEvent` sequence the JVM and Android
//  suites record, hands it to `Grading.grade(traceJson:)` as JSON, and writes the answer into the
//  record verbatim. A device record and an evaluation record therefore say the same thing about the
//  same events.
//
//  Nothing of this host's own goes into the trace (R-207). Response boundaries are core's: an
//  accepted response is its `ASSISTANT_MESSAGE`, a repaired one is the `REPAIR_REQUESTED` core
//  emitted instead of an assistant message, and an engine failure is the run's own failed outcome.
//  There is therefore no marker to place, no count of applied events to place it against, and no
//  hop onto the main actor to record it — the order in `collectedEvents` is core's order.
//

/// One event the grading reads, in the vocabulary the Kotlin `GradeEvent` declares.
enum GradeEvent: Encodable, Sendable, Equatable {
  case turnStarted
  case assistantMessage(actions: Int)
  case runFailed(code: String)
  case repairRequested(reason: String)
  case actionRejected(toolName: String, code: String, message: String)
  case actionCompleted(toolName: String, outcome: String)
  case actionDeduplicated(toolName: String)

  private enum CodingKeys: String, CodingKey {
    case type, actions, code, reason, toolName, message, outcome
  }

  func encode(to encoder: any Encoder) throws {
    var container = encoder.container(keyedBy: CodingKeys.self)
    switch self {
    case .turnStarted:
      try container.encode("turn_started", forKey: .type)
    case .assistantMessage(let actions):
      try container.encode("assistant_message", forKey: .type)
      try container.encode(actions, forKey: .actions)
    case .runFailed(let code):
      try container.encode("run_failed", forKey: .type)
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
  /// The decoder's own rejection reasons, oldest first; grading joins them by order onto the
  /// responses core repaired away for a decode-level reason (R-207).
  var decodeReasons: [String] = []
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

/// Core's events, in the vocabulary design §6.2's grading reads.
///
/// A pure translation, in place: core emitted these in the order it produced them and the facade
/// delivers them in that order, so there is nothing to interleave and nothing to stamp. Anything
/// grading does not read is left out. It is the twin of the Kotlin `GradingRecorder`.
enum EventTrace {

  static func of(_ events: [Event]) -> [GradeEvent] {
    var out: [GradeEvent] = []
    var names: [String: String] = [:]
    for event in events {
      if let translated = translate(event, names: &names) { out.append(translated) }
    }
    return out
  }

  private static func translate(_ event: Event, names: inout [String: String]) -> GradeEvent? {
    switch event.kind {
    case .turnStarted:
      return .turnStarted
    case .assistantMessage(_, let actions):
      return .assistantMessage(actions: actions)
    case .repairRequested(let reason):
      return .repairRequested(reason: reason)
    case .runFinished(let outcome):
      // Only a failed run is a response the engine never produced; every other terminal result is
      // the attempt's own outcome and is stated once, in the final grade.
      guard case .failed(let failure)? = outcome?.result else { return nil }
      return .runFailed(code: failure?.code ?? unavailable)
    case .actionValidated(_, let actionKey, let toolName, _):
      if let actionKey, let toolName { names[actionKey] = toolName }
      return nil
    case .actionStarted(_, let actionKey, let toolName):
      if let actionKey, let toolName { names[actionKey] = toolName }
      return nil
    case .actionRejected(_, _, let toolName, let reason):
      // The facade's rejection carries one free-text field, `"<code>: <message>"`, code first.
      // `ActionRejectedFormatTest` in `pizco-interop-apple` pins that format on the other side, so
      // this split cannot silently diverge from it.
      let parts = reason.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
      let code = parts.first.map(String.init)?.trimmingCharacters(in: .whitespaces) ?? reason
      let message =
        parts.count > 1 ? String(parts[1]).trimmingCharacters(in: .whitespaces) : ""
      return .actionRejected(toolName: toolName ?? unavailable, code: code, message: message)
    case .actionDeduplicated(_, let actionKey, _):
      return .actionDeduplicated(toolName: name(of: actionKey, names))
    case .actionCompleted(_, let actionKey, let resultJson):
      return .actionCompleted(
        toolName: name(of: actionKey, names), outcome: outcome(resultJson))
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
