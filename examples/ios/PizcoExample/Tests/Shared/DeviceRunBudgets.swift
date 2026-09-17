import Foundation
import PizcoSwift

//
//  DeviceRunBudgets.swift — the budgets the device subset runs its attempts under, and the harness
//  bound derived from them. The twin of the Android suite's `DeviceRunBudgets` (R-214), with the
//  same figures, so one `DeviceAttempt` record means the same thing whichever platform wrote it.
//

/// `Budgets.wallDeadlineMillis` defaults to 60 s, which is the library's default for a hosted model
/// over a network — not a figure measured on a phone running the pinned GGUF on its own silicon.
/// The first embedded run on the Pixel 11 Pro measured what a phone actually needs: the one attempt
/// that completed end to end took **36.9 s** (`straightforward-add/constrained/1`,
/// `elapsedMillis=36867` in `docs/evidence/2026-09-17-pixel-11-pro/`), with **14.2 s** of that spent
/// in prompt processing for a 471-token prompt before the first token was sampled; 11 of the other
/// 23 attempts were cut off at 60.0 s by the deadline itself. A deadline that truncates the median
/// run is a harness parameter set wrong, so it is set here from that measurement with headroom for a
/// slower, thermally throttled or longer-prompted run: **five minutes**, roughly eight times the
/// measured end-to-end (R-214).
///
/// The figure is the Android measurement because that is the only device measurement this
/// repository holds; the iPhone has never run the subset. It is **not** an iOS measurement and does
/// not claim to be. What it replaces is core's hosted-model default, which is not a device figure
/// either, and the record it produces can be read against the Android one because the two suites now
/// bound their attempts by the same number (R-218).
///
/// A run that still exhausts this deadline is a recorded outcome — `exhausted` in the record, graded
/// as the miss it is — and never a harness failure. What the deadline must not do is decide the
/// outcome of runs that were going to finish.
///
/// `attemptSeconds` is the harness's own wait. It must be strictly longer than `wallDeadline`, or
/// the harness reports "the run did not finish" for runs core is still legitimately running; the two
/// are derived here together so they cannot drift apart.
enum DeviceRunBudgets {

  /// The measured end-to-end of the one completed attempt of the first embedded Pixel run.
  static let measuredEndToEndMillis: Int64 = 36_867

  static let wallDeadlineMillis: Int64 = 5 * 60_000

  /// How much longer than the run's own deadline the harness waits before calling it stuck.
  static let harnessHeadroomMillis: Int64 = 60_000

  static let attemptBoundMillis: Int64 = wallDeadlineMillis + harnessHeadroomMillis

  static var attemptSeconds: TimeInterval { TimeInterval(attemptBoundMillis) / 1000 }

  /// The budget set every device attempt's session runs under.
  static func budgets() -> Budgets { Budgets(wallDeadlineMillis: wallDeadlineMillis) }
}
