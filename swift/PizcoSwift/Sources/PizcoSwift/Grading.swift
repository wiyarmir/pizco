import Foundation
import PizcoKotlin

//
//  Grading.swift — design §6.2's grading, reached through the one Kotlin algorithm (R-202).
//
//  There is one grading implementation, in `pizco-model-llama`, and the desktop evaluation runner,
//  both device suites and this call all use it. A device record and an evaluation record therefore
//  say the same thing about the same event sequence, and neither infers a response's envelope from
//  the run's final outcome.
//

public enum Grading {

  /// The trace format ``grade(traceJson:)`` reads. Bumped when the event vocabulary changes shape.
  public static let format = 1

  /// Grades one attempt from its event trace.
  ///
  /// `traceJson` is `{"format":1,"events":[…],"predicateNames":[…],"failedPredicates":[…],
  /// "status":…,"terminal":…}`, where each event carries a `type` discriminator: `turn_started`,
  /// `response_completed` (`finishReason`, `actions`), `response_failed` (`code`),
  /// `repair_requested` (`reason`), `action_rejected` (`toolName`, `code`, `message`),
  /// `action_completed` (`toolName`, `outcome`) and `action_deduplicated` (`toolName`).
  ///
  /// Returns `{"grades": …}` or `{"invalid": <reason>}`. Nothing throws: a trace the bridge cannot
  /// read is a value, because a Kotlin exception out of this boundary would end the process.
  public static func grade(traceJson: String) -> String {
    KLlamaGradingBridge.shared.grade(traceJson: traceJson)
  }
}
