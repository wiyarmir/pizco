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
 * run on the Pixel 11 Pro measured what this device actually needs, and every figure below is a
 * named record in `docs/evidence/2026-09-17-pixel-11-pro-diagnostic/` (the record beside it,
 * `docs/evidence/2026-09-17-pixel-11-pro-llama-diagnostic.md`, says how they were produced):
 *
 * - the longest run that reached a terminal of its own rather than the deadline took **55.3 s**
 *   (`policy-denied-write/constrained/1`, `elapsedMillis=55260`) — and that is a **lower bound**:
 *   the run stopped at `AwaitingConfirmation` on its first turn, which the harness of the day never
 *   answered, and under R-215 the same scenario now answers the confirmation and runs on, so its
 *   real end-to-end is longer than the figure this deadline was derived from;
 * - the one attempt that passed took **15.4 s** just to its first sampled token, for a 536-token
 *   prompt (`straightforward-add/constrained/1`, generation end to end 19.6 s);
 * - the worst first token observed was **48.1 s** (`policy-denied-write/unconstrained/2`);
 * - **13 of the 24 attempts** ended `Exhausted(WALL_DEADLINE)` at 60.0–60.1 s.
 *
 * So the default sat *below* the longest run this device finished on its own and 12 s above the
 * worst single first-token latency: it was deciding outcomes rather than bounding them. It is set
 * here from that measurement with headroom for a slower, thermally throttled or longer-prompted
 * run: **five minutes**, **at least** 5.4 times the longest run observed — at least, because that
 * run was a partial one (R-214).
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

  /**
   * The longest run of the first embedded Pixel run that ended on its own rather than at the
   * deadline: `policy-denied-write/constrained/1`, `elapsedMillis=55260`. It is the figure the
   * deadline below has to clear, which the one *passing* attempt's shorter generation is not — and
   * it is a lower bound, because that run stopped at a confirmation the harness of the day never
   * answered and the scenario now runs past (R-215).
   */
  val MEASURED_END_TO_END: Duration = 55_260.milliseconds

  val WALL_DEADLINE: Duration = 5.minutes

  /** How much longer than the run's own deadline the harness waits before calling it stuck. */
  val HARNESS_HEADROOM: Duration = 1.minutes

  val ATTEMPT_BOUND: Duration = WALL_DEADLINE + HARNESS_HEADROOM

  /**
   * The output-token bound every device generation runs under.
   *
   * Left null — core's default — the adapter forwards `0` to the shim, which means *no token cap*
   * there, and a generation is then bounded only by the engine's `n_ctx` (about 3 600 further
   * tokens on the pinned 4 096-token context) and by [WALL_DEADLINE]. That is how run3's reuse
   * probes spent the whole five minutes on the prompt "Say ok." — `turns=1, toolCalls=0,
   * repairs=0`, `elapsedMillis` 300 013 to 300 022 — and a deadline is a poor bound on a model
   * that will not stop talking (R-225).
   *
   * The figure is derived from what the scenarios actually need. The largest **complete**
   * generation in any committed device record is 31 tokens (`policy-denied-write`, a single `call`
   * envelope, in both `docs/evidence/2026-09-17-pixel-11-pro-diagnostic/` and
   * `docs/evidence/2026-09-18-pixel-11-pro-run3/`); the largest envelope any scenario asks for is
   * one `call` or one short `respond`. 512 is that envelope with sixteen times its observed size in
   * headroom, and it is the repository's own working figure for an envelope — every prepare fixture
   * under `pizco-model-llama/fixtures/prepare` carries `maxOutputTokens: 512`. It also stays well
   * clear of the shim's context-overflow refusal, which needs the rendered prompt to fit in
   * `n_ctx - maxOutputTokens`: 3 584 tokens of prompt against the 471–536 the scenarios render.
   */
  const val MAX_OUTPUT_TOKENS: Int = 512

  /** The budget set every device attempt's session runs under. */
  fun budgets(): Budgets =
    Budgets(maxOutputTokens = MAX_OUTPUT_TOKENS, wallDeadline = WALL_DEADLINE)
}
