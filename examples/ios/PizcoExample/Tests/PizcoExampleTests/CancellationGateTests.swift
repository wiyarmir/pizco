import Foundation
import XCTest

@testable import PizcoExample

//
//  CancellationGateTests.swift — the cancellation gate of R-205, over synthetic record matrices.
//
//  The gate is what decides whether a device run demonstrated design §6.3's cancellation contract,
//  and it used to be reachable only through a phone, a model and a native decode loop. It is a pure
//  function over records, so this suite feeds it the matrices that matter — all inconclusive, two
//  conclusive and one not, one conclusive, and an attempt that failed a single element of the
//  contract — and asserts the verdict each one deserves. It is the twin of the Android suite's
//  `CancellationGateTest` and runs on the simulator.
//

final class CancellationGateTests: XCTestCase {

  private let modes: [AttemptMode] = [.constrained, .unconstrained]

  private func contract(
    started: Bool = true,
    requested: Bool = true,
    nativeExitedWithinBound: Bool = true,
    noEventsAfterExit: Bool = true,
    engineReusable: Bool = true
  ) -> CancellationContract {
    CancellationContract(
      started: started,
      requested: requested,
      nativeExitedWithinBound: nativeExitedWithinBound,
      boundMillis: 500,
      latencyMillis: 42,
      noEventsAfterExit: noEventsAfterExit,
      engineReusable: engineReusable,
      probeStop: "EOS",
      probeTokens: 4)
  }

  private func record(
    mode: AttemptMode,
    repeatIndex: Int,
    outcome: AttemptOutcome,
    cancellation: CancellationContract?
  ) -> DeviceAttempt {
    DeviceAttempt(
      scenario: "cancel-mid-generation",
      mode: mode,
      repeatIndex: repeatIndex,
      warmUp: repeatIndex == 1,
      outcome: outcome,
      grades: AttemptGrades(),
      cancellation: cancellation,
      device: DeviceIdentity(model: "model", os: "os", backend: "backend", build: .debug),
      thermalState: nil,
      loadCloseCycles: nil)
  }

  /// Three repeats per mode, each described by its outcome and its contract.
  private func matrix(
    _ attempts: [(AttemptOutcome, CancellationContract?)]
  ) -> [DeviceAttempt] {
    modes.flatMap { mode in
      attempts.enumerated().map { index, attempt in
        record(
          mode: mode, repeatIndex: index + 1, outcome: attempt.0, cancellation: attempt.1)
      }
    }
  }

  func testARecordSetWithNoCancellationAttemptIsNotGated() {
    let records = [
      record(mode: .constrained, repeatIndex: 1, outcome: .passed, cancellation: nil)
    ]

    XCTAssertEqual(CancellationGate.failures(records, modes: modes), [])
  }

  func testEveryRepeatInconclusiveFailsTheGate() {
    let records = matrix(Array(repeating: (AttemptOutcome.inconclusive, contract()), count: 3))

    let failures = CancellationGate.failures(records, modes: modes)
    XCTAssertEqual(failures.count, 2, "one failure per mode: \(failures)")
    XCTAssertTrue(
      failures.allSatisfy { $0.contains("held on 0 of 3") },
      "an inconclusive attempt is evidence neither way, so it counts for nothing: \(failures)")
  }

  func testTwoConclusivePassingRepeatsAndOneInconclusiveClearTheGate() {
    let records = matrix([
      (.cancelled, contract()),
      (.cancelled, contract()),
      (.inconclusive, contract()),
    ])

    XCTAssertEqual(CancellationGate.failures(records, modes: modes), [])
  }

  func testOneConclusiveRepeatPerModeFailsTheGate() {
    let records = matrix([
      (.cancelled, contract()),
      (.inconclusive, contract()),
      (.inconclusive, contract()),
    ])

    let failures = CancellationGate.failures(records, modes: modes)
    XCTAssertEqual(failures.count, 2, "\(failures)")
    XCTAssertTrue(failures.allSatisfy { $0.contains("held on 1 of 3") }, "\(failures)")
    XCTAssertTrue(failures.allSatisfy { $0.contains("requires 2") }, "\(failures)")
  }

  func testAConclusiveAttemptThatMissedOneContractElementDoesNotCount() {
    let broken = [
      contract(started: false),
      contract(requested: false),
      contract(nativeExitedWithinBound: false),
      contract(noEventsAfterExit: false),
      contract(engineReusable: false),
    ]
    for element in broken {
      XCTAssertFalse(
        CancellationGate.holds(
          record(
            mode: .constrained, repeatIndex: 1, outcome: .cancelled, cancellation: element)),
        "the contract is graded element by element")
      let records = matrix([
        (.cancelled, contract()),
        (.cancelled, element),
        (.cancelled, contract(started: false)),
      ])
      let failures = CancellationGate.failures(records, modes: modes)
      XCTAssertEqual(failures.count, 2, "\(failures)")
      XCTAssertTrue(failures.allSatisfy { $0.contains("held on 1 of 3") }, "\(failures)")
    }
  }

  func testAModeWithNoCancellationAttemptOfItsOwnIsNotGatedOnTheOthers() {
    let records = (1...3).map {
      record(mode: .constrained, repeatIndex: $0, outcome: .cancelled, cancellation: contract())
    }

    XCTAssertEqual(CancellationGate.failures(records, modes: modes), [])
  }
}
