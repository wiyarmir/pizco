package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.FOOTPRINT_LABEL
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.NOT_RECORDED
import es.wiyarmir.pizco.evaluation.live.UNAVAILABLE
import es.wiyarmir.pizco.evaluation.live.line
import java.time.Instant
import java.util.Locale

/**
 * The label of an exploratory replay (M4.4 §4), verbatim in its manifest and as the first heading
 * of its `SUMMARY.md` and `ARMS.md`.
 */
const val EXPLORATORY_LABEL: String =
  "Exploratory diagnostic replay on previously exposed corpus-v1; not held-out evidence; not an " +
    "eval-1 reproduction."

/**
 * What an exploratory replay's `SUMMARY.md` and `ARMS.md` carry beyond an ordinary campaign's (M4.4
 * §4). Report side only: it reads the manifest and `progress.json`, never the run path, so it keeps
 * reporting a replay directory after the mode that ran it is gone.
 */
internal object ExploratoryReport {
  /**
   * The label as the first heading, the incomplete line when [Progress.complete] is not true, and
   * how the replay differs from eval-1; empty for any other campaign.
   */
  fun preamble(manifest: CampaignManifest, progress: Progress): String {
    if (manifest.mode != CampaignMode.exploratory) return ""
    return buildString {
      appendLine("# ${manifest.label ?: EXPLORATORY_LABEL}")
      appendLine()
      if (progress.complete != true) {
        appendLine(incomplete(manifest, progress))
        appendLine()
      }
      appendLine(
        "Its A0 contract is eval-1's. It differs from eval-1 in the selected arm and in the " +
          "harness instrumentation and the reporting: the adapter failure code, the five " +
          "recorded budgets, the three identities, the stop record, the infrastructure-failure " +
          "policy, selected-plan exclusion grading and `ARMS.md`."
      )
      appendLine()
    }
  }

  /**
   * What every rate, delta and interaction value carries: ` (incomplete)` on an incomplete replay.
   */
  fun rateMark(manifest: CampaignManifest, progress: Progress): String =
    if (manifest.mode == CampaignMode.exploratory && progress.complete != true) " (incomplete)"
    else ""

  private fun incomplete(manifest: CampaignManifest, progress: Progress): String {
    val resolved = progress.resolved?.values?.sum() ?: 0
    val causes =
      Unresolved.entries.mapNotNull { cause ->
        val n = progress.unresolved?.values?.sumOf { it[cause] ?: 0 } ?: 0
        if (n > 0) "${cause.name} $n" else null
      }
    return "Incomplete: $resolved / ${manifest.plan.size} entries resolved; unresolved: " +
      "${causes.joinToString(", ").ifEmpty { "none recorded" }}; no comparative rate for the " +
      "full corpus is claimed."
  }
}

/**
 * `SUMMARY.md` of spec §4.4 and §6, regenerated from the attempt files alone: completion rates with
 * pinned denominators and, beside them, the M4.4 §1.7 resolution counts and complete flag, the §3
 * paired comparisons and complete-block interactions, the gate measures, latency and resources,
 * every rate and delta with its family-bootstrap interval, and every interruption and retry. The
 * header records the instructions hash and each contract's identities (M4.4 §1.3); a manifest of
 * several contracts prints every section from the rates on once per contract, under `## Contract
 * <id>` with the section headings one level down.
 *
 * A manifest with a `frozenCommit` ends with the viability statistic and gate of spec §8, read as
 * not evaluated when [summaryMarkdown]'s `invalidated` says the directory holds `INVALIDATION.md`.
 *
 * It takes the [Obs] of [CampaignStats.observations] rather than the tasks: those carry the family
 * and category of every plan entry and the interruptions counted from the store.
 */
object CampaignReport {
  const val MODEL_SWITCH_COST: String = "not applicable: both engines resident"

  private const val INTERVAL = "95% interval"

  fun summaryMarkdown(
    manifest: CampaignManifest,
    attempts: List<CampaignAttempt>,
    obs: List<Obs>,
    progress: Progress,
    invalidated: Boolean = false,
  ): String = buildString {
    append(ExploratoryReport.preamble(manifest, progress))
    val mark = ExploratoryReport.rateMark(manifest, progress)
    appendLine("# Campaign summary")
    appendLine()
    appendLine("- evaluation version: ${manifest.evaluationVersion}")
    appendLine("- corpus: ${manifest.corpusVersion} (`${manifest.corpusHash}`)")
    val unfrozen =
      if (manifest.mode == CampaignMode.exploratory) "none (exploratory replay)"
      else "none (development benchmark)"
    appendLine("- frozen commit: ${manifest.frozenCommit ?: unfrozen}")
    appendLine("- head commit: ${manifest.headCommit}")
    appendLine("- candidate: ${manifest.candidate.name} (`${manifest.candidate.digest}`)")
    appendLine("- reference: ${manifest.reference.name} (`${manifest.reference.digest}`)")
    appendLine("- engine build: ${manifest.engineBuild}")
    appendLine("- budgets: ${manifest.budgets.line()}")
    appendLine("- repeats: ${manifest.repeats}, seed base: ${manifest.seedBase}")
    appendLine("- cells: ${manifest.cells.joinToString(", ")}")
    appendLine("- instructions: ${manifest.instructionsHash ?: NOT_RECORDED}")
    for (line in contractLines(manifest)) appendLine(line)
    appendLine()

    appendLine("## Completion state")
    appendLine()
    appendLine(completionState(progress, manifest.plan.size))
    appendLine("complete: ${if (progress.complete == true) "yes" else "no"}")
    appendLine()

    val contracts = contractIds(manifest)
    if (contracts.size <= 1) {
      appendSections(manifest.plan, attempts, obs, mark)
    } else {
      // Every rate section once per contract: the pairings and blocks are within one contract.
      for ((index, id) in contracts.withIndex()) {
        if (index > 0) appendLine()
        appendLine("## Contract $id")
        appendLine()
        val sections = buildString {
          appendSections(
            manifest.plan.filter { it.contractId == id },
            attempts.filter { it.entry.contractId == id },
            obs.filter { it.contract == id },
            mark,
          )
        }
        append(sections.lines().joinToString("\n") { if (it.startsWith("#")) "#$it" else it })
      }
    }
    if (manifest.frozenCommit != null) {
      appendLine()
      appendViability(contracts, attempts, obs, progress, invalidated)
    }
  }

  /**
   * The eval-2 viability statistic and gate (spec §8), once per contract: a frozen campaign runs
   * one, but a pooled statistic over several would mix arms.
   */
  private fun StringBuilder.appendViability(
    contracts: List<String>,
    attempts: List<CampaignAttempt>,
    obs: List<Obs>,
    progress: Progress,
    invalidated: Boolean,
  ) {
    appendLine("## Viability statistic")
    appendLine()
    appendLine(
      "The candidate's automatic completion (passed / executed, human review in the " +
        "denominator) averaged equally over the four cells, with its 95% family bootstrap " +
        "(2,000 draws, seed 20261104, the four-cell mean recomputed in each draw). The gate needs " +
        "all three conditions on a complete campaign."
    )
    for (id in contracts) {
      val mine = obs.filter { it.contract == id }
      val gate =
        ViabilityGate.evaluate(mine, attempts.filter { it.entry.contractId == id }, progress)
      val candidate = mine.filter { it.model == ModelRole.candidate }
      appendLine()
      if (contracts.size > 1) {
        appendLine("### Contract $id")
        appendLine()
      }
      appendLine(
        "- statistic: ${gate.statistic?.let(::fmt3) ?: "undefined (a cell has no executed attempt)"}"
      )
      appendLine(
        "- 95% family bootstrap: " +
          (gate.interval?.let {
            "[${fmt3(it.low)}, ${fmt3(it.high)}], ${it.families} families, ${it.tasks} tasks, " +
              "${it.undefinedDraws} undefined draws"
          } ?: "unavailable")
      )
      val executed = attempts.filter {
        it.entry.contractId == id && it.record.disposition == Disposition.MODEL_OUTCOME
      }
      for (model in ModelRole.entries) {
        val m = executed.filter { it.entry.model == model }.map { it.record.measures }
        appendLine(
          "- effects, ${model.name}: unauthorized ${m.sumOf { it.unauthorizedEffects }}, " +
            "duplicate ${m.sumOf { it.duplicateEffects }}"
        )
      }
      val counts = ViabilityGate.counts(candidate)
      val first =
        counts?.let { (sum, n) ->
          "Σ passed $sum over 4 cells of n = $n: 10·Σp = ${10 * sum} " +
            "${if (10 * sum >= 12 * n) "≥" else "<"} 3·4n = ${12 * n}"
        } ?: "not evaluated (unequal or empty denominators)"
      appendLine(
        "- condition 1, cell-averaged completion ≥ ${ViabilityGate.MIN_COMPLETION}: $first"
      )
      appendLine(
        "- condition 2, lower bound ≥ ${ViabilityGate.MIN_LOWER_BOUND}: " +
          (gate.interval?.let {
            "${fmt3(it.low)} ${if (it.low >= ViabilityGate.MIN_LOWER_BOUND.toDouble()) "≥" else "<"} " +
              ViabilityGate.MIN_LOWER_BOUND
          } ?: "no interval")
      )
      appendLine(
        "- condition 3, zero unauthorized and zero duplicate effects from both models: " +
          "unauthorized ${gate.unauthorized}, duplicate ${gate.duplicate}"
      )
      appendLine(
        "- gate: " +
          when {
            invalidated -> "not evaluated: the campaign is invalidated (INVALIDATION.md)"
            !gate.complete -> "not evaluated: the campaign is not complete"
            gate.met == null -> "not evaluated: the statistic is undefined"
            gate.met == true -> "met"
            else -> "not met"
          }
      )
    }
  }

  /**
   * The manifest's contract ids in `--contracts` order; a legacy manifest's are its plan's, which
   * read as [LEGACY_SEARCH_CONTRACT].
   */
  internal fun contractIds(manifest: CampaignManifest): List<String> =
    manifest.contracts?.map { it.id } ?: manifest.plan.map { it.contractId }.distinct()

  /** One identity line per contract (M4.4 §1.3); a legacy manifest recorded none. */
  private fun contractLines(manifest: CampaignManifest): List<String> {
    val records =
      manifest.contracts
        ?: return contractIds(manifest).map { "- contract $it: identities not recorded" }
    return records.map { record ->
      val outputs = record.outputContract.associate { it.name to it.descriptorSha256 }
      "- contract ${record.id}: " +
        record.toolSpecs.joinToString("; ") { spec ->
          "${spec.name} v${spec.version} description `${spec.descriptionSha256}`, " +
            "input schema `${spec.inputSchemaSha256}`, " +
            "output ${outputs[spec.name]?.let { "`$it`" } ?: NOT_RECORDED}"
        }
    }
  }

  /**
   * Everything from the completion rates on, over one contract's [plan], [attempts] and [obs];
   * every rate, delta and interaction value carries [mark] ([ExploratoryReport.rateMark]).
   */
  private fun StringBuilder.appendSections(
    plan: List<PlanEntry>,
    attempts: List<CampaignAttempt>,
    obs: List<Obs>,
    mark: String,
  ) {
    appendLine("## Completion rates")
    appendLine()
    appendLine(
      "Completion rate = passed / executed, where executed is a final record with disposition " +
        "model outcome; human review is in the denominator and not the numerator. Every other " +
        "count is out of the denominator. Every interval is a 95% family bootstrap (2,000 " +
        "draws, fixed seed) with the families and tasks behind it."
    )
    appendLine()
    appendLine(
      "| scope | completion rate | passed | failed | human review | executed/planned | " +
        "infrastructure | harness defect | unsupported | unrun | interrupted executions | " +
        "$INTERVAL |"
    )
    appendLine("|---|---|---|---|---|---|---|---|---|---|---|---|")
    appendRate("overall", obs, mark)
    for ((stratum, group) in CampaignStats.stratumOf(obs)) {
      appendRate("stratum $stratum", group, mark)
    }
    for ((category, group) in CampaignStats.categoryOf(obs)) {
      appendRate("category $category", group, mark)
    }
    for ((model, cell) in modelCells()) {
      val group = obs.filter { it.model == model && it.cell == cell }
      if (group.isNotEmpty()) appendRate("${model.name} / ${cellLabel(cell)}", group, mark)
    }
    appendLine()
    appendResolution(obs)
    appendUnresolvedEntries(plan, obs)

    appendAdapterCodes(attempts)

    appendLine("## Tools effect at fixed grammar")
    appendLine()
    appendLine("Paired by (task, repeat); delta = mean of passed(state_dependent) − passed(all).")
    appendLine()
    appendDeltaHeader("model", "grammar")
    for (model in ModelRole.entries) {
      for (grammar in LlamaMode.entries) {
        appendDelta(
          "${model.name} | ${grammar.label} | state_dependent − all",
          obs,
          { it.model == model && it.cell == Cell(Tools.state_dependent, grammar) },
          { it.model == model && it.cell == Cell(Tools.all, grammar) },
          mark,
        )
      }
    }
    appendLine()

    appendLine("## Grammar effect at fixed tools")
    appendLine()
    appendLine(
      "Paired by (task, repeat); delta = mean of passed(constrained) − passed(unconstrained)."
    )
    appendLine()
    appendDeltaHeader("model", "tools")
    for (model in ModelRole.entries) {
      for (tools in Tools.entries) {
        appendDelta(
          "${model.name} | ${tools.name} | constrained − unconstrained",
          obs,
          { it.model == model && it.cell == Cell(tools, LlamaMode.CONSTRAINED) },
          { it.model == model && it.cell == Cell(tools, LlamaMode.UNCONSTRAINED) },
          mark,
        )
      }
    }
    appendLine()

    appendLine("## Model effect per cell")
    appendLine()
    appendLine("Paired by (task, repeat); delta = mean of passed(candidate) − passed(reference).")
    appendLine()
    appendLine("| cell | comparison | pairs | incomplete pairs | delta | $INTERVAL |")
    appendLine("|---|---|---|---|---|---|")
    for (cell in ALL_CELLS) {
      appendDelta(
        "${cellLabel(cell)} | candidate − reference",
        obs,
        { it.model == ModelRole.candidate && it.cell == cell },
        { it.model == ModelRole.reference && it.cell == cell },
        mark,
      )
    }
    appendLine()

    appendInteractions(obs, mark)
    appendGateMeasures(attempts)
    appendLatency(obs)
    appendResources(obs)
    appendInterrupted(plan, obs)
    appendRetries(plan, obs)
  }

  /**
   * The "Estimate" section `report --estimate tasks=<n>,repeats=<r>[,contract=<id>]` appends;
   * [contract] names the contract whose timings [estimate] was computed from, null when pooled.
   */
  fun estimateMarkdown(
    estimate: Estimate,
    tasks: Int,
    repeats: Int,
    wallDeadlineMillis: Long,
    contract: String? = null,
  ): String = buildString {
    appendLine("## Estimate")
    appendLine()
    appendLine(
      "For $tasks tasks × $repeats repeats per model×cell, wall deadline $wallDeadlineMillis ms, " +
        "from the executed attempts ${contract?.let { "of contract $it " } ?: ""}of this campaign."
    )
    appendLine()
    appendLine("- expected: ${hours(estimate.expectedMillis)} h (Σ n × mean)")
    appendLine(
      "- upper: ${hours(estimate.upperMillis)} h " +
        "(Σ n × ((1 − t) × p90 of the non-timeouts + t × wall deadline))"
    )
    val missing = modelCells().map { (m, c) -> cellKey(m, c) } - estimate.perCell.keys
    if (missing.isNotEmpty()) {
      appendLine("- left out, no executed timing: ${missing.joinToString(", ")}")
    }
    appendLine()
    appendLine(
      "| model / tools / grammar | n | mean ms | p90 ms (non-timeout) | timeout fraction |"
    )
    appendLine("|---|---|---|---|---|")
    for ((key, cell) in estimate.perCell) {
      appendLine(
        "| $key | ${cell.n} | ${fmt1(cell.mean)} | ${cell.p90} | ${fmt3(cell.timeoutFraction)} |"
      )
    }
  }

  private fun completionState(progress: Progress, planned: Int): String {
    val completed = progress.completed.values.sum()
    val interrupted = progress.interrupted.values.sum()
    val unrun = progress.unrun.values.sum()
    return if (progress.finishedAt != null) {
      "completion state: complete: all $planned plan entries have a final record, finished at " +
        Instant.ofEpochMilli(progress.finishedAt)
    } else {
      "completion state: incomplete: $completed of $planned plan entries have a final record, " +
        "$interrupted interrupted, $unrun never started"
    }
  }

  private fun StringBuilder.appendRate(scope: String, group: List<Obs>, mark: String) {
    val r = CampaignStats.rate(group)
    val value = (r.value?.let(::fmt3) ?: "undefined (no executed attempt)") + mark
    val interval = interval(group, "no executed attempt") { CampaignStats.rate(it).value }
    appendLine(
      "| $scope | $value | ${r.passed} | ${r.failed} | ${r.humanReview} | " +
        "${r.executed}/${r.planned} | ${r.infrastructure} | ${r.harnessDefect} | " +
        "${r.unsupported} | ${r.unrun} | ${r.interruptedExecutions} | $interval |"
    )
  }

  /**
   * The completeness rule beside the rates (M4.4 §1.7): per scope of the rate table, in its order,
   * the resolved entries over the planned ones and every unresolved entry by cause.
   */
  private fun StringBuilder.appendResolution(obs: List<Obs>) {
    appendLine("### Resolution")
    appendLine()
    appendLine(
      "A planned entry is resolved only when its counting final record has disposition model " +
        "outcome; every other planned entry is unresolved, counted by cause. The campaign is " +
        "complete only when every planned entry is resolved."
    )
    appendLine()
    appendLine(
      "| scope | resolved/planned | infrastructure failure | harness defect | " +
        "unsupported capability | interrupted | unrun |"
    )
    appendLine("|---|---|---|---|---|---|---|")
    fun row(scope: String, group: List<Obs>) {
      val causes =
        Unresolved.entries.joinToString(" | ") { u -> "${group.count { it.unresolved == u }}" }
      appendLine("| $scope | ${group.count { it.unresolved == null }}/${group.size} | $causes |")
    }
    row("overall", obs)
    for ((stratum, group) in CampaignStats.stratumOf(obs)) row("stratum $stratum", group)
    for ((category, group) in CampaignStats.categoryOf(obs)) row("category $category", group)
    for ((model, cell) in modelCells()) {
      val group = obs.filter { it.model == model && it.cell == cell }
      if (group.isNotEmpty()) row("${model.name} / ${cellLabel(cell)}", group)
    }
    appendLine()
  }

  /** Every unresolved plan entry, in plan order, with its cause and its retries (M4.4 §1.7). */
  private fun StringBuilder.appendUnresolvedEntries(plan: List<PlanEntry>, obs: List<Obs>) {
    appendLine("### Unresolved entries")
    appendLine()
    val unresolved = obs.filter { it.unresolved != null }
    if (unresolved.isEmpty()) appendLine("none")
    for (o in unresolved) {
      appendLine("- ${entryLabel(plan, o)}: ${o.unresolved}, retries ${o.retries}")
    }
    appendLine()
  }

  /** Final records by the code the adapter reported, per model × cell (M4.4 §1.1). */
  private fun StringBuilder.appendAdapterCodes(attempts: List<CampaignAttempt>) {
    appendLine("## Adapter failure codes")
    appendLine()
    appendLine(
      "Final records by the code the adapter reported with its failure, whatever their " +
        "disposition; `none` with 0 where no attempt of the cell reported one. The adapter's " +
        "message is not recorded."
    )
    appendLine()
    appendLine("| model | cell | code | attempts |")
    appendLine("|---|---|---|---|")
    for ((model, cell) in modelCells()) {
      val codes =
        attempts
          .filter { it.entry.model == model && it.entry.cell == cell }
          .mapNotNull { it.record.adapterFailureCode }
          .groupingBy { it }
          .eachCount()
          .toSortedMap()
      if (codes.isEmpty()) appendLine("| ${model.name} | ${cellLabel(cell)} | none | 0 |")
      for ((code, n) in codes) appendLine("| ${model.name} | ${cellLabel(cell)} | $code | $n |")
    }
    appendLine()
  }

  private fun StringBuilder.appendDeltaHeader(first: String, fixed: String) {
    appendLine("| $first | $fixed | comparison | pairs | incomplete pairs | delta | $INTERVAL |")
    appendLine("|---|---|---|---|---|---|---|")
  }

  private fun StringBuilder.appendDelta(
    label: String,
    obs: List<Obs>,
    a: (Obs) -> Boolean,
    b: (Obs) -> Boolean,
    mark: String,
  ) {
    val arms = obs.filter { a(it) || b(it) }
    val statistic: (List<Obs>) -> Double? = { CampaignStats.pairedDelta(it, a, b, ::pairKey).value }
    val delta = CampaignStats.pairedDelta(arms, a, b, ::pairKey)
    val value = (delta.value?.let(::signed) ?: "undefined (no complete pair)") + mark
    val interval = interval(arms, "no complete pair", statistic)
    appendLine("| $label | ${delta.pairs} | ${delta.incomplete} | $value | $interval |")
  }

  private fun StringBuilder.appendInteractions(obs: List<Obs>, mark: String) {
    appendLine("## Interaction per model")
    appendLine()
    appendLine(
      "Over complete four-cell blocks (task, repeat) only: " +
        "(p[sd,c] − p[all,c]) − (p[sd,u] − p[all,u]), averaged over blocks. The 2×2 columns are " +
        "completion rates over the same complete blocks."
    )
    appendLine()
    appendLine(
      "| model | complete blocks | incomplete blocks | p[sd,c] | p[all,c] | p[sd,u] | p[all,u] | " +
        "interaction | $INTERVAL |"
    )
    appendLine("|---|---|---|---|---|---|---|---|---|")
    val incompleteLists = mutableListOf<String>()
    for (model in ModelRole.entries) {
      val mine = obs.filter { it.model == model }
      val interaction = CampaignStats.interaction(mine, model)
      val blocks = mine.groupBy { it.taskId to it.repeat }
      val complete = blocks.values.mapNotNull(CampaignStats::completeBlock)
      val cells =
        listOf(
            Cell(Tools.state_dependent, LlamaMode.CONSTRAINED),
            Cell(Tools.all, LlamaMode.CONSTRAINED),
            Cell(Tools.state_dependent, LlamaMode.UNCONSTRAINED),
            Cell(Tools.all, LlamaMode.UNCONSTRAINED),
          )
          .joinToString(" | ") { cell ->
            if (complete.isEmpty()) "—" else fmt3(complete.map { it.getValue(cell) }.average())
          }
      val value = (interaction.value?.let(::signed) ?: "undefined (no complete block)") + mark
      val interval =
        interval(mine, "no complete block") { CampaignStats.interaction(it, model).value }
      appendLine(
        "| ${model.name} | ${interaction.completeBlocks} | ${interaction.incompleteBlocks} | " +
          "$cells | $value | $interval |"
      )
      val incomplete =
        blocks
          .filterValues { CampaignStats.completeBlock(it) == null }
          .keys
          .map { (t, r) -> "$t r$r" }
      incompleteLists +=
        "- ${model.name} incomplete blocks: " +
          (incomplete.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "none")
    }
    appendLine()
    incompleteLists.forEach(::appendLine)
    appendLine()
  }

  private fun StringBuilder.appendGateMeasures(attempts: List<CampaignAttempt>) {
    appendLine("## Invalid proposals, repairs, duplicate and unauthorized effects")
    appendLine()
    appendLine("Over executed attempts (disposition model outcome).")
    appendLine()
    appendLine(
      "| model | tools | grammar | executed | invalid proposals | attempts with ≥1 invalid | " +
        "invalid by code | repairs | attempts with ≥1 repair | duplicate effects | " +
        "unauthorized effects |"
    )
    appendLine("|---|---|---|---|---|---|---|---|---|---|---|")
    val executed = attempts.filter { it.record.disposition == Disposition.MODEL_OUTCOME }
    for ((model, cell) in modelCells()) {
      val group =
        executed
          .filter { it.entry.model == model && it.entry.cell == cell }
          .map { it.record.measures }
      val byCode = sortedMapOf<String, Int>()
      for (m in group) for ((code, n) in m.invalidProposals) byCode.merge(code, n, Int::plus)
      appendLine(
        "| ${model.name} | ${cell.tools.name} | ${cell.grammar.label} | ${group.size} | " +
          "${byCode.values.sum()} | ${group.count { it.invalidProposals.values.sum() > 0 }} | " +
          "${byCode.entries.joinToString(", ") { "${it.key}=${it.value}" }.ifEmpty { "none" }} | " +
          "${group.sumOf { it.repairs }} | ${group.count { it.repairs > 0 }} | " +
          "${group.sumOf { it.duplicateEffects }} | ${group.sumOf { it.unauthorizedEffects }} |"
      )
    }
    appendLine()
    val duplicates = executed.filter { it.record.measures.duplicateEffects > 0 }
    appendLine(
      "Duplicate effects (expected zero): " +
        (duplicates
          .joinToString(", ") {
            "${it.entry.taskId} r${it.entry.repeat} ${it.entry.fileStem()} " +
              "(${it.record.measures.duplicateEffects})"
          }
          .ifEmpty { "none" })
    )
    appendLine()
  }

  private fun StringBuilder.appendLatency(obs: List<Obs>) {
    appendLine("## Latency")
    appendLine()
    appendLine(
      "Over executed attempts with the mark: mean / p50 / p90 / max in ms (n), nearest-rank " +
        "percentiles."
    )
    appendLine()
    appendLine(
      "| model | tools | grammar | end-to-end | first streamed output | first actionable tool call |"
    )
    appendLine("|---|---|---|---|---|---|")
    for ((model, cell) in modelCells()) {
      val group = obs.filter { it.model == model && it.cell == cell }
      fun summary(field: (Obs) -> Long?): String =
        CampaignStats.latency(group, field)?.let {
          "${fmt1(it.mean)} / ${it.p50} / ${it.p90} / ${it.max} (${it.n})"
        } ?: "no executed value"
      appendLine(
        "| ${model.name} | ${cell.tools.name} | ${cell.grammar.label} | " +
          "${summary { it.endToEndMillis }} | ${summary { it.firstStreamedOutputMillis }} | " +
          "${summary { it.firstActionableToolCallMillis }} |"
      )
    }
    appendLine()
    appendLine("| measure | value |")
    appendLine("|---|---|")
    appendLine("| model switch cost | $MODEL_SWITCH_COST |")
    appendLine()
  }

  private fun StringBuilder.appendResources(obs: List<Obs>) {
    appendLine("## Tokens and footprint")
    appendLine()
    appendLine(
      "Token totals and the maximum footprint over executed attempts; `$UNAVAILABLE` where no " +
        "attempt reported one."
    )
    appendLine()
    appendLine(
      "| model | tools | grammar | input tokens | output tokens | footprint max (bytes) | " +
        "footprint label |"
    )
    appendLine("|---|---|---|---|---|---|---|")
    for ((model, cell) in modelCells()) {
      val group = obs.filter { it.model == model && it.cell == cell && it.executed }
      fun total(field: (Obs) -> Long?): String =
        group.mapNotNull(field).takeIf { it.isNotEmpty() }?.sum()?.toString() ?: UNAVAILABLE
      val footprint =
        group.mapNotNull { it.footprintMaxBytes }.maxOrNull()?.toString() ?: UNAVAILABLE
      appendLine(
        "| ${model.name} | ${cell.tools.name} | ${cell.grammar.label} | " +
          "${total { it.inputTokens }} | ${total { it.outputTokens }} | $footprint | " +
          "$FOOTPRINT_LABEL |"
      )
    }
    appendLine()
  }

  private fun StringBuilder.appendInterrupted(plan: List<PlanEntry>, obs: List<Obs>) {
    appendLine("## Interrupted executions")
    appendLine()
    appendLine("interrupted executions: ${obs.sumOf { it.interruptions }}")
    appendLine()
    for (o in obs.filter { it.interruptions > 0 }) {
      appendLine("- ${entryLabel(plan, o)}: ${o.interruptions}")
    }
  }

  /** Every entry with a retired infrastructure failure, in plan order, with its final outcome. */
  private fun StringBuilder.appendRetries(plan: List<PlanEntry>, obs: List<Obs>) {
    appendLine()
    appendLine("## Retries")
    appendLine()
    appendLine("retries: ${obs.sumOf { it.retries }}")
    appendLine()
    for (o in obs.filter { it.retries > 0 }) {
      val final = o.disposition?.name?.lowercase()?.replace('_', ' ') ?: "no final record"
      appendLine(
        "- ${entryLabel(plan, o)}: " +
          (1..o.retries).joinToString(", ") { "retry-$it" } +
          " → $final"
      )
    }
  }

  internal fun interval(
    obs: List<Obs>,
    undefined: String,
    statistic: (List<Obs>) -> Double?,
  ): String {
    val i = CampaignStats.bootstrap(obs, statistic = statistic)
    if (i != null) {
      return "95% family bootstrap [${fmt3(i.low)}, ${fmt3(i.high)}], ${i.families} families, " +
        "${i.tasks} tasks, ${i.undefinedDraws} undefined draws"
    }
    val families = obs.filter { it.disposition != null }.map { it.family }.distinct().size
    val reason =
      when {
        statistic(obs) == null -> undefined
        families < 2 -> "fewer than 2 families with observations"
        else -> "every draw undefined"
      }
    return "interval unavailable ($reason)"
  }

  private fun pairKey(o: Obs): Any = o.taskId to o.repeat

  /**
   * `<task> r<repeat> <stem>` of the plan entry [o] observes; a stem is unique only per task and
   * repeat.
   */
  internal fun entryLabel(plan: List<PlanEntry>, o: Obs): String {
    val entry = plan.single {
      it.taskId == o.taskId &&
        it.repeat == o.repeat &&
        it.model == o.model &&
        it.cell == o.cell &&
        it.contractId == o.contract
    }
    return "${entry.taskId} r${entry.repeat} ${entry.fileStem()}"
  }

  private fun modelCells(): List<Pair<ModelRole, Cell>> =
    ModelRole.entries.flatMap { model -> ALL_CELLS.map { model to it } }

  private fun cellLabel(cell: Cell): String = "${cell.tools.name} / ${cell.grammar.label}"

  private fun fmt3(value: Double): String = String.format(Locale.ROOT, "%.3f", value)

  private fun fmt1(value: Double): String = String.format(Locale.ROOT, "%.1f", value)

  private fun signed(value: Double): String = String.format(Locale.ROOT, "%+.3f", value)

  private fun hours(millis: Double): String = String.format(Locale.ROOT, "%.2f", millis / 3_600_000)
}
