import Foundation

//
//  CancellationGate.swift — the harness gate for the cancellation scenario (R-205), apart from the
//  machinery that runs it.
//
//  At least `conclusiveRequired` of a mode's repeats must be **conclusive** and hold the whole
//  five-element contract of design §6.3. A generation that finished before the cancel took effect is
//  honest evidence of nothing, so it neither passes nor fails on its own; a mode in which most
//  repeats are inconclusive has not demonstrated the contract, and that is a harness failure rather
//  than a quiet pass.
//
//  It is a pure function over the records the suite has already written, which is what lets
//  `CancellationGateTests` feed it synthetic record matrices on the simulator — no device, no model,
//  no engine. It is the twin of the Android suite's `CancellationGate`.
//

enum CancellationGate {

  /// How many of the repeats **per mode** must be conclusive and hold the whole contract.
  static let conclusiveRequired = 2

  /// Every element of design §6.3's cancellation contract, and nothing else.
  static func holds(_ record: DeviceAttempt) -> Bool {
    guard let contract = record.cancellation else { return false }
    return contract.started && contract.requested && contract.nativeExitedWithinBound
      && contract.noEventsAfterExit && contract.engineReusable
  }

  /// The harness failures this record set produces, one per mode that did not clear the gate.
  static func failures(
    _ records: [DeviceAttempt],
    modes: [AttemptMode],
    required: Int = CancellationGate.conclusiveRequired
  ) -> [String] {
    let cancellation = records.filter { $0.cancellation != nil }
    guard !cancellation.isEmpty else { return [] }
    var out: [String] = []
    for mode in modes {
      let ofMode = cancellation.filter { $0.mode == mode }
      if ofMode.isEmpty { continue }
      let conclusive = ofMode.filter { $0.outcome != .inconclusive && holds($0) }.count
      if conclusive < required {
        out.append(
          "the cancellation contract held on \(conclusive) of \(ofMode.count) "
            + "\(mode.rawValue) repeats; the gate requires \(required)")
      }
    }
    return out
  }
}
