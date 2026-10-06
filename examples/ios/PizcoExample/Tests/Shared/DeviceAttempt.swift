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

/// Whether one model response carried a well-formed envelope (design §6.2). The raw values are
/// the Kotlin enum's own names: the grades are decoded from `pizco-model-llama`'s answer verbatim.
enum EnvelopeGrade: String, Codable, Sendable {
  case valid = "VALID"
  case invalid = "INVALID"
  /// The honest third value: the run was cancelled or failed before this response existed.
  case notEvaluated = "NOT_EVALUATED"
}

enum ArgumentGrade: String, Codable, Sendable {
  case valid = "VALID"
  case schemaInvalid = "SCHEMA_INVALID"
  case na = "NA"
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

/// What one response did to the world: the policy outcome of each action it proposed, and a
/// pointer into the attempt's own predicate verdicts — never a copy of them.
struct EffectGrade: Codable, Sendable {
  var policyOutcomes: [String] = []
  var predicateRefs: [String] = []

  init(policyOutcomes: [String] = [], predicateRefs: [String] = []) {
    self.policyOutcomes = policyOutcomes
    self.predicateRefs = predicateRefs
  }

  // Written out, not synthesised: the Kotlin side writes no defaults, and a synthesised
  // `init(from:)` requires every key whatever the Swift property's default says.
  init(from decoder: any Decoder) throws {
    let container = try decoder.container(keyedBy: CodingKeys.self)
    policyOutcomes = try container.decodeIfPresent([String].self, forKey: .policyOutcomes) ?? []
    predicateRefs = try container.decodeIfPresent([String].self, forKey: .predicateRefs) ?? []
  }

  enum CodingKeys: String, CodingKey { case policyOutcomes, predicateRefs }
}

/// The three independent facts of design §6.2 for one model response.
struct ResponseGrade: Codable, Sendable {
  var index: Int
  var envelope: EnvelopeGrade
  var envelopeReason: String?
  /// The decoder's own reason for an invalid envelope, where the host supplied one (R-207).
  var decodeReason: String?
  var arguments: ArgumentGrade
  var argumentViolations: [String] = []
  var effect: EffectGrade = EffectGrade()

  enum CodingKeys: String, CodingKey {
    case index, envelope, envelopeReason, decodeReason, arguments, argumentViolations, effect
  }

  init(
    index: Int,
    envelope: EnvelopeGrade,
    envelopeReason: String? = nil,
    decodeReason: String? = nil,
    arguments: ArgumentGrade,
    argumentViolations: [String] = [],
    effect: EffectGrade = EffectGrade()
  ) {
    self.index = index
    self.envelope = envelope
    self.envelopeReason = envelopeReason
    self.decodeReason = decodeReason
    self.arguments = arguments
    self.argumentViolations = argumentViolations
    self.effect = effect
  }

  init(from decoder: any Decoder) throws {
    let container = try decoder.container(keyedBy: CodingKeys.self)
    index = try container.decode(Int.self, forKey: .index)
    envelope = try container.decode(EnvelopeGrade.self, forKey: .envelope)
    envelopeReason = try container.decodeIfPresent(String.self, forKey: .envelopeReason)
    decodeReason = try container.decodeIfPresent(String.self, forKey: .decodeReason)
    arguments = try container.decode(ArgumentGrade.self, forKey: .arguments)
    argumentViolations =
      try container.decodeIfPresent([String].self, forKey: .argumentViolations) ?? []
    effect = try container.decodeIfPresent(EffectGrade.self, forKey: .effect) ?? EffectGrade()
  }

  func encode(to encoder: any Encoder) throws {
    var container = encoder.container(keyedBy: CodingKeys.self)
    try container.encode(index, forKey: .index)
    try container.encode(envelope, forKey: .envelope)
    try container.encode(envelopeReason, forKey: .envelopeReason)
    try container.encode(decodeReason, forKey: .decodeReason)
    try container.encode(arguments, forKey: .arguments)
    try container.encode(argumentViolations, forKey: .argumentViolations)
    try container.encode(effect, forKey: .effect)
  }
}

/// The attempt's domain outcome, stated once, apart from every per-response fact.
struct FinalGrade: Codable, Sendable {
  var terminal: String?
  var status: String?
  var failedPredicates: [String] = []

  enum CodingKeys: String, CodingKey { case terminal, status, failedPredicates }

  init(terminal: String? = nil, status: String? = nil, failedPredicates: [String] = []) {
    self.terminal = terminal
    self.status = status
    self.failedPredicates = failedPredicates
  }

  init(from decoder: any Decoder) throws {
    let container = try decoder.container(keyedBy: CodingKeys.self)
    terminal = try container.decodeIfPresent(String.self, forKey: .terminal)
    status = try container.decodeIfPresent(String.self, forKey: .status)
    failedPredicates =
      try container.decodeIfPresent([String].self, forKey: .failedPredicates) ?? []
  }

  func encode(to encoder: any Encoder) throws {
    var container = encoder.container(keyedBy: CodingKeys.self)
    try container.encode(terminal, forKey: .terminal)
    try container.encode(status, forKey: .status)
    try container.encode(failedPredicates, forKey: .failedPredicates)
  }
}

/// Design §6.2's per-response grades, exactly as `pizco-model-llama`'s `Grading.grade` produced
/// them (R-202): this suite decodes the bridge's answer and writes it on, rather than grading
/// anything of its own. Nothing here is inferred from the attempt's outcome.
struct AttemptGrades: Codable, Sendable {
  var responses: [ResponseGrade] = []
  var envelopeCounts: [String: Int] = [:]
  var argumentCounts: [String: Int] = [:]
  var invalidThenRepaired: Bool = false
  var final: FinalGrade = FinalGrade()

  enum CodingKeys: String, CodingKey {
    case responses, envelopeCounts, argumentCounts, invalidThenRepaired, final
  }

  init(
    responses: [ResponseGrade] = [],
    envelopeCounts: [String: Int] = [:],
    argumentCounts: [String: Int] = [:],
    invalidThenRepaired: Bool = false,
    final: FinalGrade = FinalGrade()
  ) {
    self.responses = responses
    self.envelopeCounts = envelopeCounts
    self.argumentCounts = argumentCounts
    self.invalidThenRepaired = invalidThenRepaired
    self.final = final
  }

  init(from decoder: any Decoder) throws {
    let container = try decoder.container(keyedBy: CodingKeys.self)
    responses = try container.decodeIfPresent([ResponseGrade].self, forKey: .responses) ?? []
    envelopeCounts =
      try container.decodeIfPresent([String: Int].self, forKey: .envelopeCounts) ?? [:]
    argumentCounts =
      try container.decodeIfPresent([String: Int].self, forKey: .argumentCounts) ?? [:]
    invalidThenRepaired =
      try container.decodeIfPresent(Bool.self, forKey: .invalidThenRepaired) ?? false
    final = try container.decodeIfPresent(FinalGrade.self, forKey: .final) ?? FinalGrade()
  }
}

/// One domain predicate of this attempt, and what it found. The verdicts live here and
/// ``AttemptGrades`` points at them by name.
struct PredicateVerdict: Codable, Sendable {
  var name: String
  var passed: Bool
  var detail: String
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
  /// The engine answered a following generation: the probe's own generation exists — the engine's
  /// generation count rose across it — and decoded at least one token.
  ///
  /// It is never graded on the engine's `cancelled` flag. The run's own wall deadline raises that
  /// flag as surely as a host cancellation does, so grading on it read four healthy probes of the
  /// other platform's run3 as a broken engine (R-225).
  var engineReusable: Bool
  /// Why the probe's **own** generation stopped, as the engine recorded it — `DEADLINE` is the
  /// harness bound the probe ran into, not evidence about the engine. Nil where the binding runs no
  /// engine, and therefore records no generation (R-225).
  var probeStop: String?
  /// How many tokens the probe's own generation decoded; nil where no engine recorded one.
  var probeTokens: Int?

  enum CodingKeys: String, CodingKey {
    case started, requested, nativeExitedWithinBound, boundMillis, latencyMillis,
      noEventsAfterExit, engineReusable, probeStop, probeTokens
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
    try container.encode(probeStop, forKey: .probeStop)
    try container.encode(probeTokens, forKey: .probeTokens)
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
  /// This attempt's domain predicates, which `grades` points at by name and never copies.
  var predicates: [PredicateVerdict] = []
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
  /// The subset of `failures` that fails the **harness gate**: a schema violation, an engine
  /// failure, a refused admission, a missing record, or a cancellation contract that did not hold.
  /// A model-quality miss is in `failures` and never here (R-204).
  var harnessFailures: [String] = []

  enum CodingKeys: String, CodingKey {
    case format, scenario, mode
    case repeatIndex = "repeat"
    case warmUp, outcome, grades, predicates, cancellation, device, thermalState, loadCloseCycles,
      measures, failures, harnessFailures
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
    try container.encode(predicates, forKey: .predicates)
    try container.encode(cancellation, forKey: .cancellation)
    try container.encode(device, forKey: .device)
    try container.encode(thermalState, forKey: .thermalState)
    try container.encode(loadCloseCycles, forKey: .loadCloseCycles)
    try container.encode(measures, forKey: .measures)
    try container.encode(failures, forKey: .failures)
    try container.encode(harnessFailures, forKey: .harnessFailures)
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
