package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.budget.BudgetLimit
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.live.AttemptStatus
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.Stratum
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.evaluation.live.stratum
import kotlin.math.ceil
import kotlin.random.Random

/**
 * One plan entry as the statistics see it: always present, whether or not it ran, so a denominator
 * is never inflated by interruptions nor shrunk by an unrun attempt. [disposition] is null when the
 * entry has no final record; [status] is set only with [Disposition.MODEL_OUTCOME]; [interruptions]
 * counts the retained interrupted executions of the entry on disk; [retries] counts its retired
 * infrastructure-failure records; [contract] is the contract the entry ran,
 * [LEGACY_SEARCH_CONTRACT] for a legacy entry without one.
 */
data class Obs(
  val taskId: String,
  val family: String,
  val category: TaskCategory,
  val repeat: Int,
  val model: ModelRole,
  val cell: Cell,
  val disposition: Disposition?,
  val status: AttemptStatus?,
  val interruptions: Int,
  val retries: Int,
  val budgetExhausted: String?,
  val endToEndMillis: Long?,
  val firstStreamedOutputMillis: Long?,
  val firstActionableToolCallMillis: Long?,
  val inputTokens: Long?,
  val outputTokens: Long?,
  val footprintMaxBytes: Long?,
  val contract: String = LEGACY_SEARCH_CONTRACT,
) {
  val executed: Boolean
    get() = disposition == Disposition.MODEL_OUTCOME

  val passed: Boolean
    get() = executed && status == AttemptStatus.PASSED

  val humanReview: Boolean
    get() = executed && status == AttemptStatus.HUMAN_REVIEW

  /** Null exactly when [executed]: the entry is resolved (M4.4 §1.7). */
  val unresolved: Unresolved?
    get() = unresolvedCause(disposition, interruptions)
}

/**
 * The pinned denominators of spec §6.1: [value] is `passed / executed`, human review inside the
 * denominator and outside the numerator; everything not executed is its own count.
 */
data class Rate(
  val passed: Int,
  val failed: Int,
  val humanReview: Int,
  val executed: Int,
  val infrastructure: Int,
  val harnessDefect: Int,
  val unsupported: Int,
  val unrun: Int,
  val interruptedExecutions: Int,
  val planned: Int,
) {
  val value: Double?
    get() = if (executed == 0) null else passed.toDouble() / executed
}

/** Nearest-rank percentiles; [n] values behind them. */
data class LatencySummary(
  val n: Int,
  val mean: Double,
  val p50: Long,
  val p90: Long,
  val max: Long,
)

data class Delta(val pairs: Int, val incomplete: Int, val value: Double?)

data class Interaction(val completeBlocks: Int, val incompleteBlocks: Int, val value: Double?)

data class Interval(
  val low: Double,
  val high: Double,
  val families: Int,
  val tasks: Int,
  val undefinedDraws: Int,
)

data class CellEstimate(val n: Int, val mean: Double, val p90: Long, val timeoutFraction: Double)

data class Estimate(
  val expectedMillis: Double,
  val upperMillis: Double,
  val perCell: Map<String, CellEstimate>,
)

/** The default bootstrap sampler: as many families as there are, drawn with replacement. */
fun withReplacement(families: List<String>, rng: Random): List<String> =
  List(families.size) { families[rng.nextInt(families.size)] }

/**
 * `"<model>/<tools>/<grammar>"`, prefixed `"<contract>/"` when [contract] is given: the key
 * [Progress] uses with the entry's own contract (null in a legacy record), and the estimate without
 * one, since an estimate is always over a single contract.
 */
internal fun cellKey(model: ModelRole, cell: Cell, contract: String? = null): String {
  val key = "${model.name}/${cell.tools.name}/${cell.grammar.label}"
  return if (contract == null) key else "$contract/$key"
}

/** The statistics of spec §6: rates, timings, paired deltas, interactions and the bootstrap. */
object CampaignStats {

  /** What [AttemptExecutor] records in `budgetExhausted` when the wall deadline ran out. */
  private val WALL_DEADLINE: String = BudgetLimit.WALL_DEADLINE.name

  /**
   * One [Obs] per manifest plan entry. A task without a declared family (a development task) is its
   * own family.
   */
  fun observations(store: CampaignStore, tasks: Map<String, Scenario>): List<Obs> =
    store.manifest().plan.map { entry ->
      val task = requireNotNull(tasks[entry.taskId]) { "no task ${entry.taskId}" }
      val state = store.stateOf(entry)
      val record = (state as? EntryState.Completed)?.attempt?.record
      val unfinished = if (state is EntryState.Interrupted) 1 else 0
      Obs(
        taskId = entry.taskId,
        family = task.family ?: task.id,
        category = requireNotNull(task.category) { "task ${task.id} has no category" },
        repeat = entry.repeat,
        model = entry.model,
        cell = entry.cell,
        disposition = record?.disposition,
        status = record?.status?.takeIf { record.disposition == Disposition.MODEL_OUTCOME },
        interruptions = store.priorInterruptions(entry).size + unfinished,
        retries = store.priorRetries(entry).size,
        budgetExhausted = record?.measures?.budgetExhausted,
        endToEndMillis = record?.measures?.endToEndMillis,
        firstStreamedOutputMillis = record?.measures?.firstStreamedOutputMillis,
        firstActionableToolCallMillis = record?.measures?.firstActionableToolCallMillis,
        inputTokens = record?.measures?.usage?.inputTokens?.toLong(),
        outputTokens = record?.measures?.usage?.outputTokens?.toLong(),
        footprintMaxBytes = record?.measures?.footprintMaxBytes,
        contract = entry.contractId,
      )
    }

  fun rate(obs: List<Obs>): Rate =
    Rate(
      passed = obs.count { it.passed },
      failed = obs.count { it.executed && it.status == AttemptStatus.FAILED },
      humanReview = obs.count { it.humanReview },
      executed = obs.count { it.executed },
      infrastructure = obs.count { it.disposition == Disposition.INFRASTRUCTURE_FAILURE },
      harnessDefect = obs.count { it.disposition == Disposition.HARNESS_DEFECT },
      unsupported = obs.count { it.disposition == Disposition.UNSUPPORTED_CAPABILITY },
      unrun = obs.count { it.disposition == null },
      interruptedExecutions = obs.sumOf { it.interruptions },
      planned = obs.size,
    )

  /** Over executed observations with a value; null when there is none. */
  fun latency(obs: List<Obs>, field: (Obs) -> Long?): LatencySummary? {
    val values = obs.filter { it.executed }.mapNotNull(field).sorted()
    if (values.isEmpty()) return null
    return LatencySummary(
      n = values.size,
      mean = values.average(),
      p50 = nearestRank(values, 0.5),
      p90 = nearestRank(values, 0.9),
      max = values.last(),
    )
  }

  /**
   * The mean over pairs of `score(a) − score(b)`, a pair being one [key] with both arms executed;
   * passed scores 1, failed and human review 0. Every other planned key is incomplete, whether one
   * arm or neither executed, so [obs] must hold every planned entry of both arms.
   */
  fun pairedDelta(
    obs: List<Obs>,
    a: (Obs) -> Boolean,
    b: (Obs) -> Boolean,
    key: (Obs) -> Any,
  ): Delta {
    val armA = arm(obs.filter(a), key)
    val armB = arm(obs.filter(b), key)
    var incomplete = 0
    val differences = mutableListOf<Int>()
    for (k in armA.keys + armB.keys) {
      val left = armA[k]?.takeIf { it.executed }
      val right = armB[k]?.takeIf { it.executed }
      when {
        left != null && right != null -> differences += score(left) - score(right)
        else -> incomplete++
      }
    }
    return Delta(differences.size, incomplete, differences.takeIf { it.isNotEmpty() }?.average())
  }

  /** Spec §6.4 over complete four-cell blocks of [model], in its tools-within-grammar reading. */
  fun interaction(obs: List<Obs>, model: ModelRole): Interaction =
    interaction(obs, model, ::toolsWithinGrammar)

  internal fun interaction(
    obs: List<Obs>,
    model: ModelRole,
    reading: (Map<Cell, Int>) -> Int,
  ): Interaction {
    val blocks = obs.filter { it.model == model }.groupBy { it.taskId to it.repeat }
    val complete = blocks.values.mapNotNull(::completeBlock)
    return Interaction(
      completeBlocks = complete.size,
      incompleteBlocks = blocks.size - complete.size,
      value = complete.takeIf { it.isNotEmpty() }?.map(reading)?.average(),
    )
  }

  /** `(p[sd,c] − p[all,c]) − (p[sd,u] − p[all,u])`. */
  internal fun toolsWithinGrammar(p: Map<Cell, Int>): Int =
    (p.at(Tools.state_dependent, LlamaMode.CONSTRAINED) - p.at(Tools.all, LlamaMode.CONSTRAINED)) -
      (p.at(Tools.state_dependent, LlamaMode.UNCONSTRAINED) -
        p.at(Tools.all, LlamaMode.UNCONSTRAINED))

  /** `(p[sd,c] − p[sd,u]) − (p[all,c] − p[all,u])`. */
  internal fun grammarWithinTools(p: Map<Cell, Int>): Int =
    (p.at(Tools.state_dependent, LlamaMode.CONSTRAINED) -
      p.at(Tools.state_dependent, LlamaMode.UNCONSTRAINED)) -
      (p.at(Tools.all, LlamaMode.CONSTRAINED) - p.at(Tools.all, LlamaMode.UNCONSTRAINED))

  /** The scores of a block whose four cells are all executed, or null when it is incomplete. */
  internal fun completeBlock(block: List<Obs>): Map<Cell, Int>? {
    val byCell = block.associateBy { it.cell }
    if (!ALL_CELLS.all { byCell[it]?.executed == true }) return null
    return ALL_CELLS.associateWith { score(byCell.getValue(it)) }
  }

  /**
   * The family bootstrap of spec §6.4: each draw resamples the families carrying an observation (a
   * final record) and recomputes [statistic] over every Obs of every sampled occurrence, the k-th
   * occurrence (k ≥ 2) under task ids suffixed `#k` so its pairs and blocks stay its own. Null when
   * the statistic of the full data is null or fewer than two families carry observations.
   */
  fun bootstrap(
    obs: List<Obs>,
    draws: Int = 2000,
    seed: Long = 20261104,
    sample: (families: List<String>, rng: Random) -> List<String> = ::withReplacement,
    statistic: (List<Obs>) -> Double?,
  ): Interval? {
    val observed = obs.filter { it.disposition != null }
    val families = observed.map { it.family }.distinct().sorted()
    if (families.size < 2) return null
    if (statistic(obs) == null) return null
    val byFamily = obs.groupBy { it.family }
    val rng = Random(seed)
    val values = mutableListOf<Double>()
    var undefined = 0
    repeat(draws) {
      val occurrences = mutableMapOf<String, Int>()
      val resampled =
        sample(families, rng).flatMap { family ->
          val k = occurrences.merge(family, 1, Int::plus)!!
          val members = byFamily[family].orEmpty()
          if (k == 1) members else members.map { it.copy(taskId = "${it.taskId}#$k") }
        }
      val value = statistic(resampled)
      if (value == null) undefined++ else values += value
    }
    if (values.isEmpty()) return null
    values.sort()
    return Interval(
      low = nearestRank(values, 0.025),
      high = nearestRank(values, 0.975),
      families = families.size,
      tasks = observed.map { it.taskId }.distinct().size,
      undefinedDraws = undefined,
    )
  }

  fun stratumOf(obs: List<Obs>): Map<Stratum, List<Obs>> =
    Stratum.entries
      .associateWith { s -> obs.filter { it.category.stratum == s } }
      .filterValues { it.isNotEmpty() }

  fun categoryOf(obs: List<Obs>): Map<TaskCategory, List<Obs>> =
    TaskCategory.entries
      .associateWith { c -> obs.filter { it.category == c } }
      .filterValues { it.isNotEmpty() }

  /**
   * The wall time of [tasks] × [repeats] attempts per model×cell. `expected = Σ n × mean`; `upper =
   * Σ n × ((1 − t) × p90 + t × wallDeadlineMillis)`, where `t` is the cell's share of executed
   * attempts that ran out of wall time and `p90` is over the others, so a rare timeout weighs its
   * share of the deadline instead of vanishing below the percentile. A cell with no executed timing
   * is left out. Cells are keyed without a contract: [obs] are one contract's, which `campaign
   * report` ensures by requiring `contract=` on a campaign of several.
   */
  fun estimate(obs: List<Obs>, tasks: Int, repeats: Int, wallDeadlineMillis: Long): Estimate {
    val n = tasks * repeats
    val perCell =
      obs
        .groupBy { cellKey(it.model, it.cell) }
        .toSortedMap()
        .mapNotNull { (key, group) ->
          val executed = group.filter { it.executed && it.endToEndMillis != null }
          val all = latency(executed) { it.endToEndMillis } ?: return@mapNotNull null
          val timeouts = executed.count { it.budgetExhausted == WALL_DEADLINE }
          val p90 =
            latency(executed.filter { it.budgetExhausted != WALL_DEADLINE }) { it.endToEndMillis }
          key to CellEstimate(n, all.mean, p90?.p90 ?: 0, timeouts.toDouble() / executed.size)
        }
        .toMap()
    return Estimate(
      expectedMillis = perCell.values.sumOf { it.n * it.mean },
      upperMillis =
        perCell.values.sumOf {
          it.n * ((1 - it.timeoutFraction) * it.p90 + it.timeoutFraction * wallDeadlineMillis)
        },
      perCell = perCell,
    )
  }

  /**
   * The mean of the four per-cell `passed / executed` of [obs] (spec §8), computed as one division
   * `Σ_c p_c·(L/n_c) / (4L)` with `L` the least common multiple of the `n_c`, so a value on a
   * threshold compares exactly; null when a cell has no executed attempt. [obs] are one model's.
   */
  fun cellAveraged(obs: List<Obs>): Double? {
    val counts = ALL_CELLS.map { cell ->
      val group = obs.filter { it.cell == cell }
      group.count { it.passed }.toLong() to group.count { it.executed }.toLong()
    }
    if (counts.any { (_, n) -> n == 0L }) return null
    val l = counts.fold(1L) { acc, (_, n) -> lcm(acc, n) }
    return counts.sumOf { (p, n) -> p * (l / n) }.toDouble() / (4 * l)
  }

  private fun lcm(a: Long, b: Long): Long = a / gcd(a, b) * b

  private tailrec fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)

  private fun score(o: Obs): Int = if (o.passed) 1 else 0

  private fun arm(obs: List<Obs>, key: (Obs) -> Any): Map<Any, Obs> =
    obs.groupBy(key).mapValues { (k, group) ->
      check(group.size == 1) { "${group.size} observations share the key $k in one arm" }
      group.single()
    }

  private fun Map<Cell, Int>.at(tools: Tools, grammar: LlamaMode): Int =
    getValue(Cell(tools, grammar))

  private fun <T : Comparable<T>> nearestRank(sorted: List<T>, q: Double): T =
    sorted[(ceil(q * sorted.size - 1e-9).toInt() - 1).coerceIn(0, sorted.size - 1)]
}

/**
 * The eval-2 viability gate (spec §8) on one campaign's observations. [statistic] is the
 * candidate's cell-averaged automatic completion and [interval] its 95% family bootstrap; the
 * effects are counted from both models over executed attempts. [met] is null when the campaign is
 * not [complete], since an incomplete campaign establishes nothing, and when condition 1 is
 * undefined: a cell without an executed attempt (a campaign run on a subset of cells).
 */
data class GateResult(
  val statistic: Double?,
  val interval: Interval?,
  val unauthorized: Int,
  val duplicate: Int,
  val complete: Boolean,
  val met: Boolean?,
)

object ViabilityGate {
  const val MIN_COMPLETION = "0.30"
  const val MIN_LOWER_BOUND = "0.20"

  /**
   * Condition 1 compares counts exactly (`10·Σp ≥ 3·4n` with one `n` per cell, which completeness
   * guarantees over the four cells); condition 2 compares the bootstrap's `low`, itself a
   * one-division value, with [MIN_LOWER_BOUND]; condition 3 needs zero unauthorized and zero
   * duplicate effects.
   */
  fun evaluate(obs: List<Obs>, attempts: List<CampaignAttempt>, progress: Progress): GateResult {
    val candidate = obs.filter { it.model == ModelRole.candidate }
    val interval = CampaignStats.bootstrap(candidate, statistic = CampaignStats::cellAveraged)
    val measures =
      attempts
        .filter { it.record.disposition == Disposition.MODEL_OUTCOME }
        .map { it.record.measures }
    val unauthorized = measures.sumOf { it.unauthorizedEffects }
    val duplicate = measures.sumOf { it.duplicateEffects }
    val complete = progress.complete == true && obs.none { it.unresolved != null }
    val counts = counts(candidate)
    val met =
      if (!complete || counts == null) null
      else
        10 * counts.first >= 3 * 4 * counts.second &&
          interval != null &&
          interval.low >= MIN_LOWER_BOUND.toDouble() &&
          unauthorized == 0 &&
          duplicate == 0
    return GateResult(
      CampaignStats.cellAveraged(candidate),
      interval,
      unauthorized,
      duplicate,
      complete,
      met,
    )
  }

  /** `(Σ_c p_c, n)` of the candidate [obs] when every cell executed the same `n`, else null. */
  internal fun counts(candidate: List<Obs>): Pair<Int, Int>? {
    val perCell = ALL_CELLS.map { cell -> candidate.filter { it.cell == cell } }
    val ns = perCell.map { group -> group.count { it.executed } }.distinct()
    if (ns.size != 1 || ns.single() == 0) return null
    return perCell.sumOf { group -> group.count { it.passed } } to ns.single()
  }
}
