import Foundation

//
//  DeviceAttempt.swift — one attempt of one device scenario, in one mode, on one device
//  (design §6.3).
//
//  The authority for this shape is `evaluation/device-scenarios/device-attempt.schema.json`, the
//  very file the Android suite validates against. `DeviceAttemptSchemaTests` validates a record
//  produced here against it with the same structural check the Android suite uses, so the two
//  cannot drift.
//
//  Every optional field is encoded explicitly, including as `null`. Swift's synthesised `Codable`
//  omits a nil optional, and the schema *requires* `cancellation`, `thermalState` and
//  `loadCloseCycles` to be present — so the encoding is written out rather than synthesised.
//

enum AttemptMode: String, Codable, CaseIterable, Sendable {
  case constrained
  case unconstrained
}

enum AttemptOutcome: String, Codable, Sendable {
  case passed
  case failed
  case cancelled
  /// The generation completed before cancellation took effect: evidence neither way (§6.3).
  case inconclusive
}

enum EnvelopeGrade: String, Codable, Sendable {
  case valid
  case invalid
  case notEvaluated = "not_evaluated"
}

enum ArgumentGrade: String, Codable, Sendable {
  case valid
  case schemaInvalid = "schema_invalid"
  case na
}

/// A term from the design §6.4 table, verbatim. The Android memory rows are in the vocabulary too:
/// the schema is one contract for both platforms (R-190), and this suite writes the iOS half.
enum MeasureTerm: String, Codable, Sendable {
  case modelLoad = "fresh-process model load"
  case nativeFirstToken = "native first token"
  case firstVisibleOutput = "first visible output"
  case endToEnd = "end to end"
  case tokensGenerated = "tokens generated"
  case decodeRate = "decode rate"
  case preLoadBaselineRss = "pre-load baseline VmRSS"
  case preLoadBaselinePss = "pre-load baseline PSS"
  case promptTokens = "prompt token count"
  case contextOccupancy = "context occupancy"
  case rssHighWater = "android RSS lifetime high-water"
  case pssSampled = "android PSS (sampled)"
  case afterCloseRss = "after close current VmRSS"
  case afterClosePss = "after close current PSS"
  case preLoadBaselineFootprint = "pre-load baseline phys_footprint"
  case footprintSampled = "ios physical footprint (sampled)"
  case afterCloseFootprint = "after close current phys_footprint"
}

enum MeasureUnit: String, Codable, Sendable {
  case milliseconds = "ms"
  case bytes
  case tokens
  case tokensPerSecond = "tokens/s"
  /// Prompt tokens over the engine's `nCtx`: context occupancy, between 0 and 1.
  case ratio
}

enum BuildConfiguration: String, Codable, Sendable {
  case debug
  case release
}

/// Design §6.2's three independent facts, aggregated over the attempt's responses.
struct AttemptGrades: Encodable, Sendable {
  var envelope: EnvelopeGrade
  var arguments: ArgumentGrade
  var envelopeReason: String?
  var argumentViolations: [String] = []
  /// Policy outcome and store-predicate verdicts, one line each.
  var effect: [String] = []

  enum CodingKeys: String, CodingKey {
    case envelope, arguments, envelopeReason, argumentViolations, effect
  }

  func encode(to encoder: any Encoder) throws {
    var container = encoder.container(keyedBy: CodingKeys.self)
    try container.encode(envelope, forKey: .envelope)
    try container.encode(arguments, forKey: .arguments)
    try container.encode(envelopeReason, forKey: .envelopeReason)
    try container.encode(argumentViolations, forKey: .argumentViolations)
    try container.encode(effect, forKey: .effect)
  }
}

/// The five facts §6.3 requires of a cancellation. Any missing one fails the scenario.
struct CancellationContract: Encodable, Sendable {
  var started: Bool
  var requested: Bool
  var nativeExitedWithinBound: Bool
  var boundMillis: Int64
  /// Cancel call to native loop exit (design §6.4).
  var latencyMillis: Int64?
  var noEventsAfterExit: Bool
  /// A following generation on the same engine succeeded.
  var engineReusable: Bool

  enum CodingKeys: String, CodingKey {
    case started, requested, nativeExitedWithinBound, boundMillis, latencyMillis,
      noEventsAfterExit, engineReusable
  }

  func encode(to encoder: any Encoder) throws {
    var container = encoder.container(keyedBy: CodingKeys.self)
    try container.encode(started, forKey: .started)
    try container.encode(requested, forKey: .requested)
    try container.encode(nativeExitedWithinBound, forKey: .nativeExitedWithinBound)
    try container.encode(boundMillis, forKey: .boundMillis)
    try container.encode(latencyMillis, forKey: .latencyMillis)
    try container.encode(noEventsAfterExit, forKey: .noEventsAfterExit)
    try container.encode(engineReusable, forKey: .engineReusable)
  }
}

/// One §6.4 figure. `value` is nil when the figure was not available on this attempt, and `label`
/// then says why; a figure whose meaning depends on a window carries that window in `label`.
struct Measure: Encodable, Sendable {
  var term: MeasureTerm
  var value: Double?
  var unit: MeasureUnit
  var label: String?

  enum CodingKeys: String, CodingKey { case term, value, unit, label }

  func encode(to encoder: any Encoder) throws {
    var container = encoder.container(keyedBy: CodingKeys.self)
    try container.encode(term, forKey: .term)
    try container.encode(value, forKey: .value)
    try container.encode(unit, forKey: .unit)
    try container.encode(label, forKey: .label)
  }
}

/// One load-close cycle's current footprint after the close. Never a high-water mark.
struct CloseCycle: Encodable, Sendable {
  var cycle: Int
  var rssBytes: Int64?
  var pssBytes: Int64?
  var label: String?
  /// The iOS figure: `task_info`'s `phys_footprint`, current, after `close()`.
  var footprintBytes: Int64?

  enum CodingKeys: String, CodingKey { case cycle, rssBytes, pssBytes, label, footprintBytes }

  func encode(to encoder: any Encoder) throws {
    var container = encoder.container(keyedBy: CodingKeys.self)
    try container.encode(cycle, forKey: .cycle)
    try container.encode(rssBytes, forKey: .rssBytes)
    try container.encode(pssBytes, forKey: .pssBytes)
    try container.encode(label, forKey: .label)
    try container.encode(footprintBytes, forKey: .footprintBytes)
  }
}

struct DeviceIdentity: Encodable, Sendable {
  var model: String
  var os: String
  var backend: String
  var build: BuildConfiguration
}

struct DeviceAttempt: Encodable, Sendable {
  static let format = 1

  var format: Int = DeviceAttempt.format
  var scenario: String
  var mode: AttemptMode
  var repeatIndex: Int
  /// The first attempt of each mode. Reported, never excluded (design §6.4).
  var warmUp: Bool
  var outcome: AttemptOutcome
  var grades: AttemptGrades
  /// Present only for the cancellation scenario, which is graded as a contract, not an outcome.
  var cancellation: CancellationContract?
  var device: DeviceIdentity
  /// `ProcessInfo.thermalState`'s name. Design §6.4 asks every record to state it: a throttled
  /// device's latencies are not the device's latencies.
  var thermalState: String?
  /// Current `phys_footprint` after `close()` for each of three load-close cycles. Measured once
  /// per suite run and carried on the first attempt; nil on every other (R-175).
  var loadCloseCycles: [CloseCycle]?
  var measures: [Measure] = []
  /// Why the outcome is not `passed`. Empty when it is.
  var failures: [String] = []

  enum CodingKeys: String, CodingKey {
    case format, scenario, mode
    case repeatIndex = "repeat"
    case warmUp, outcome, grades, cancellation, device, thermalState, loadCloseCycles, measures,
      failures
  }

  func encode(to encoder: any Encoder) throws {
    var container = encoder.container(keyedBy: CodingKeys.self)
    try container.encode(format, forKey: .format)
    try container.encode(scenario, forKey: .scenario)
    try container.encode(mode, forKey: .mode)
    try container.encode(repeatIndex, forKey: .repeatIndex)
    try container.encode(warmUp, forKey: .warmUp)
    try container.encode(outcome, forKey: .outcome)
    try container.encode(grades, forKey: .grades)
    try container.encode(cancellation, forKey: .cancellation)
    try container.encode(device, forKey: .device)
    try container.encode(thermalState, forKey: .thermalState)
    try container.encode(loadCloseCycles, forKey: .loadCloseCycles)
    try container.encode(measures, forKey: .measures)
    try container.encode(failures, forKey: .failures)
  }

  /// `sortedKeys` and `prettyPrinted`, because these files are pulled off a device and read in a
  /// diff.
  static let encoder: JSONEncoder = {
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]
    return encoder
  }()

  func jsonText() throws -> String {
    String(decoding: try DeviceAttempt.encoder.encode(self), as: UTF8.self)
  }
}
