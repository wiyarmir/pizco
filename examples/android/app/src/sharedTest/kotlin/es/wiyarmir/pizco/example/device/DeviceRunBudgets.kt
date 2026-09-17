package es.wiyarmir.pizco.example.device

import es.wiyarmir.pizco.budget.Budgets
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * The budgets the device subset runs its attempts under, and the harness bound derived from them.
 *
 * `Budgets.wallDeadline` defaults to 60 s, which is the library's default for a hosted model over a
 * network — not a figure measured on a phone running the pinned GGUF on its CPU. The first embedded
 * run on the Pixel 11 Pro measured what this device actually needs: the one attempt that completed
 * end to end took **36.9 s** (`straightforward-add/constrained/1`, `elapsedMillis=36867` in
 * `docs/evidence/2026-09-17-pixel-11-pro/`), with **14.2 s** of that spent in prompt processing for
 * a 471-token prompt before the first token was sampled; 11 of the other 23 attempts were cut off
 * at 60.0 s by the deadline itself, several of them mid-second-turn after a tool call had already
 * committed. A deadline that truncates the median run is a harness parameter set wrong, not a
 * property of the device, so it is set here from that measurement with headroom for a slower,
 * thermally throttled or longer-prompted run: **five minutes**, roughly eight times the measured
 * end-to-end (R-214).
 *
 * A run that still exhausts this deadline is a recorded outcome — `Exhausted(WALL_DEADLINE)` in the
 * record, graded as the miss it is — and never a harness failure. What the deadline must not do is
 * decide the outcome of runs that were going to finish.
 *
 * [ATTEMPT_BOUND] is the harness's own wait. It must be strictly longer than [WALL_DEADLINE], or
 * the harness reports "the run did not finish" for runs core is still legitimately running; the two
 * are derived here together so they cannot drift apart.
 */
object DeviceRunBudgets {

  /** The measured end-to-end of the one completed attempt of the first embedded Pixel run. */
  val MEASURED_END_TO_END: Duration = 36_867.milliseconds

  val WALL_DEADLINE: Duration = 5.minutes

  /** How much longer than the run's own deadline the harness waits before calling it stuck. */
  val HARNESS_HEADROOM: Duration = 1.minutes

  val ATTEMPT_BOUND: Duration = WALL_DEADLINE + HARNESS_HEADROOM

  /** The budget set every device attempt's session runs under. */
  fun budgets(): Budgets = Budgets(wallDeadline = WALL_DEADLINE)
}
