package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.live.Disposition
import java.util.Locale

/**
 * One arm's automatic counts per model × cell, and its committed effects summed over both models
 * and every executed attempt. A `human_review` attempt is executed and not passed: it scores 0.
 */
data class ArmCounts(
  val arm: String,
  val passed: Map<Pair<ModelRole, Cell>, Int>,
  val executed: Map<Pair<ModelRole, Cell>, Int>,
  val unauthorized: Int,
  val duplicate: Int,
)

/** [arm]'s counts from the campaign's [obs] and final records [attempts]. */
fun armCounts(arm: String, obs: List<Obs>, attempts: List<CampaignAttempt>): ArmCounts {
  val mine = obs.filter { it.contract == arm }
  fun count(key: Pair<ModelRole, Cell>, which: (Obs) -> Boolean) = mine.count {
    it.model == key.first && it.cell == key.second && which(it)
  }
  val measures =
    attempts
      .filter { it.entry.contractId == arm && it.record.disposition == Disposition.MODEL_OUTCOME }
      .map { it.record.measures }
  return ArmCounts(
    arm = arm,
    passed = modelCellKeys().associateWith { count(it, Obs::passed) },
    executed = modelCellKeys().associateWith { count(it, Obs::executed) },
    unauthorized = measures.sumOf { it.unauthorizedEffects },
    duplicate = measures.sumOf { it.duplicateEffects },
  )
}

/** [gain] is `D`, the candidate's summed per-cell pass difference against A0, over [n] per cell. */
data class ArmVerdict(
  val arm: String,
  val gain: Int,
  val n: Int,
  val eligible: Boolean,
  val reasons: List<String>,
)

/** [perModelCell] is `p_A0 − p_A`, a loss when positive. */
data class Admission(val admitted: Boolean, val perModelCell: Map<Pair<ModelRole, Cell>, Int>)

sealed interface SelectionOutcome {
  /** [gStar] is `D*`, the largest eligible gain, over [n] attempts per model × cell. */
  data class Selected(val arm: String, val gStar: Int, val n: Int) : SelectionOutcome

  data object RetainA0 : SelectionOutcome

  data class Incomplete(val reasons: List<String>) : SelectionOutcome
}

/**
 * The pre-registered selection rule of spec §3.3 and the A+B admission of §2.6. Every comparison is
 * on integer counts over one common denominator `n` per model × cell, so no threshold is rounded:
 * with `D = Σ_cells (p_arm − p_A0)` for the candidate, an arm is eligible iff `10·D ≥ 3·4n` (a
 * cell-averaged gain of [MIN_GAIN]), `20·(p_A0 − p_arm) ≤ n` for the reference in every cell
 * ([MAX_REFERENCE_LOSS]) and it has no unauthorized and no duplicate committed effect; the tie
 * window is `50·D ≥ 50·D* − 4n` ([TIE_WINDOW]); A+B is admitted iff `20·(p_A0 − p_A) ≤ n` for both
 * models in every cell ([AB_MAX_LOSS]). The string constants are what `ARMS.md` prints.
 */
object SelectionRule {
  /** Compared as `10·D ≥ 3·4n` in [verdict]. */
  const val MIN_GAIN = "0.30"

  /** Compared as `20·(p_A0 − p_arm) ≤ n` per reference cell in [verdict]. */
  const val MAX_REFERENCE_LOSS = "0.05"

  /** Compared as `50·D ≥ 50·D* − 4n` in [withinWindow]. */
  const val TIE_WINDOW = "0.02"

  /** Compared as `20·(p_A0 − p_A) ≤ n` per model × cell in [admitAB]. */
  const val AB_MAX_LOSS = "0.05"
  val PREFERENCE = listOf("A", "B", "A+B", "C")

  fun verdict(arm: ArmCounts, control: ArmCounts): ArmVerdict {
    val n = commonDenominator(arm, control)
    val d = ALL_CELLS.sumOf {
      arm.pass(ModelRole.candidate, it) - control.pass(ModelRole.candidate, it)
    }
    val reasons = buildList {
      if (10 * d < 3 * 4 * n) {
        add("candidate gain D = $d is below $MIN_GAIN: 10·D = ${10 * d} < 3·4n = ${3 * 4 * n}")
      }
      for (cell in ALL_CELLS) {
        val loss = control.pass(ModelRole.reference, cell) - arm.pass(ModelRole.reference, cell)
        if (20 * loss > n) {
          add(
            "reference loses $loss of $n in ${cellLabel(cell)}, more than " +
              "$MAX_REFERENCE_LOSS: 20·$loss = ${20 * loss} > n = $n"
          )
        }
      }
      if (arm.unauthorized > 0) add("${arm.unauthorized} unauthorized committed effect(s)")
      if (arm.duplicate > 0) add("${arm.duplicate} duplicate committed effect(s)")
    }
    return ArmVerdict(arm.arm, d, n, reasons.isEmpty(), reasons)
  }

  fun admitAB(a: ArmCounts, control: ArmCounts): Admission {
    val n = commonDenominator(a, control)
    val losses =
      modelCellKeys().associateWith { (control.passed.getValue(it) - a.passed.getValue(it)) }
    return Admission(losses.values.all { 20 * it <= n }, losses)
  }

  /**
   * The first arm of [PREFERENCE] that is eligible and inside the tie window of `D*`, the largest
   * eligible gain; [SelectionOutcome.RetainA0] when no arm is eligible. An ineligible arm is never
   * selected, whatever its gain or its place in the order, and never sets `D*`.
   */
  fun select(verdicts: List<ArmVerdict>): SelectionOutcome {
    require(verdicts.all { it.arm in PREFERENCE }) {
      "only ${PREFERENCE.joinToString(", ")} are selectable, not ${verdicts.map { it.arm }}"
    }
    check(verdicts.map { it.n }.distinct().size <= 1) { "selection needs equal denominators" }
    val eligible = verdicts.filter { it.eligible }
    if (eligible.isEmpty()) return SelectionOutcome.RetainA0
    val dStar = eligible.maxOf { it.gain }
    val selected = PREFERENCE.firstNotNullOf { arm ->
      eligible.firstOrNull { it.arm == arm && withinWindow(it, dStar) }
    }
    return SelectionOutcome.Selected(selected.arm, dStar, selected.n)
  }

  internal fun withinWindow(verdict: ArmVerdict, dStar: Int): Boolean =
    50 * verdict.gain >= 50 * dStar - 4 * verdict.n

  /** The one `n` every model × cell of both arms executed; complete campaigns guarantee it. */
  private fun commonDenominator(arm: ArmCounts, control: ArmCounts): Int {
    val keys = modelCellKeys().toSet()
    check(arm.executed.keys == keys && control.executed.keys == keys) {
      "selection needs equal denominators"
    }
    val ns = (arm.executed.values + control.executed.values).distinct()
    check(ns.size == 1 && ns.single() > 0) { "selection needs equal denominators" }
    return ns.single()
  }

  private fun ArmCounts.pass(model: ModelRole, cell: Cell): Int = passed.getValue(model to cell)
}

/**
 * One batch campaign `campaign select` reads: [label] names it in the selection document;
 * [invalidated] is true when its directory holds an `INVALIDATION.md` (M4.3 §8).
 */
data class SelectionBatch(
  val label: String,
  val manifest: CampaignManifest,
  val attempts: List<CampaignAttempt>,
  val obs: List<Obs>,
  val progress: Progress,
  val invalidated: Boolean = false,
)

/** The outcome of `campaign select` and the document that shows how it was reached. */
data class Selection(val outcome: SelectionOutcome, val markdown: String)

/**
 * `ARMS.md` (spec §3.4) and the `campaign select` document (§3.3). `ARMS.md` reports beside the
 * rule; the rule itself, on a development-v2 campaign, is the verdicts it prints at the end.
 */
object ArmsReport {
  /** The corpus whose campaigns are the development batches the rule is applied to. */
  const val DEVELOPMENT_CORPUS = "development-v2"

  fun markdown(
    manifest: CampaignManifest,
    attempts: List<CampaignAttempt>,
    obs: List<Obs>,
    progress: Progress,
  ): String = buildString {
    val arms = CampaignReport.contractIds(manifest)
    append(ExploratoryReport.preamble(manifest, progress))
    val mark = ExploratoryReport.rateMark(manifest, progress)
    appendLine("# Arms")
    appendLine()
    appendLine("- evaluation version: ${manifest.evaluationVersion}")
    appendLine("- corpus: ${manifest.corpusVersion} (`${manifest.corpusHash}`)")
    appendLine("- head commit: ${manifest.headCommit}")
    appendLine("- contracts: ${arms.joinToString(", ")}")
    appendLine(
      "- complete: ${yesNo(progress.complete == true)} " +
        "(resolved ${resolved(obs)}/${obs.size} planned entries)"
    )
    appendLine()
    appendRule()
    appendCompletion(arms, obs, mark)
    appendDeltas(arms, obs, mark)
    appendTaskTable(arms, obs)
    appendEffects(arms, attempts, obs)
    appendAdapterCodes(arms, attempts, obs)
    appendRetries(manifest.plan, arms, obs)
    appendMechanism(arms, attempts, obs, mark)
    if (manifest.corpusVersion == DEVELOPMENT_CORPUS) {
      appendVerdicts(arms, attempts, obs, progress)
    }
  }

  /**
   * The rule applied to [batches]: refused as [SelectionOutcome.Incomplete] unless every batch is
   * complete, otherwise each non-A0 arm judged against its own batch's A0, A+B ineligible unless
   * admitted from the batch that ran A, and the preference walk. Throws [IllegalArgumentException]
   * for batches the rule cannot apply to: batches that are not the same experiment apart from their
   * arms ([requireComparable]), a batch without A0, an arm in two batches, an arm outside
   * [SelectionRule.PREFERENCE], or A+B without a batch that ran A.
   */
  fun select(batches: List<SelectionBatch>): Selection {
    require(batches.isNotEmpty()) { "selection needs at least one batch" }
    requireComparable(batches)
    val doc = StringBuilder()
    doc.appendLine("# Selection")
    doc.appendLine()
    for (b in batches) {
      val arms = CampaignReport.contractIds(b.manifest)
      doc.appendLine(
        "- batch ${b.label}: contracts ${arms.joinToString(", ")}; corpus " +
          "${b.manifest.corpusVersion}; head commit ${b.manifest.headCommit}; complete " +
          "${yesNo(b.progress.complete == true)} (resolved ${resolved(b.obs)}/${b.obs.size})"
      )
    }
    doc.appendLine()
    doc.appendRule()

    val incomplete = batches.flatMap { b ->
      val entries =
        b.obs
          .filter { it.unresolved != null }
          .map { o ->
            "batch ${b.label}: ${CampaignReport.entryLabel(b.manifest.plan, o)}: " +
              "${o.unresolved}, retries ${o.retries}"
          }
      if (b.progress.complete == true && entries.isEmpty()) emptyList()
      else
        listOf("batch ${b.label} is not complete: resolved ${resolved(b.obs)}/${b.obs.size}") +
          entries
    }
    if (incomplete.isNotEmpty()) {
      val outcome = SelectionOutcome.Incomplete(incomplete)
      doc.appendLine("## Outcome")
      doc.appendLine()
      doc.appendLine("No selection: partial data is never selected from (spec §3.3).")
      doc.appendLine()
      for (reason in incomplete) doc.appendLine("- $reason")
      return Selection(outcome, doc.toString())
    }

    val seen = mutableSetOf<String>()
    data class Judged(val batch: SelectionBatch, val counts: ArmCounts, val control: ArmCounts)
    val judged = mutableListOf<Judged>()
    for (b in batches) {
      val arms = CampaignReport.contractIds(b.manifest)
      require(SHIPPED_CONTROL in arms) { "batch ${b.label} has no $SHIPPED_CONTROL control" }
      val control = armCounts(SHIPPED_CONTROL, b.obs, b.attempts)
      for (arm in arms - SHIPPED_CONTROL) {
        require(arm in SelectionRule.PREFERENCE) { "batch ${b.label}: $arm is not selectable" }
        require(seen.add(arm)) { "$arm is in more than one batch" }
        judged += Judged(b, armCounts(arm, b.obs, b.attempts), control)
      }
    }
    val admissionBatch = judged.firstOrNull { it.counts.arm == "A" }
    val admission = admissionBatch?.let { SelectionRule.admitAB(it.counts, it.control) }
    require("A+B" !in seen || admission != null) {
      "A+B needs the batch that ran A for its admission"
    }
    val verdicts = judged.map { j ->
      val v = SelectionRule.verdict(j.counts, j.control)
      if (j.counts.arm != "A+B" || admission!!.admitted) v
      else
        v.copy(
          eligible = false,
          reasons = v.reasons + "A+B was not admitted: A loses more than $AB_LOSS_TEXT",
        )
    }

    doc.appendLine("## Verdicts")
    doc.appendLine()
    for ((j, v) in judged.zip(verdicts)) {
      doc.appendVerdict("batch ${j.batch.label}", v, j.counts, j.control)
    }
    if (admission != null && admissionBatch != null) {
      doc.appendAdmission(admission, admissionBatch.control.executed.values.first())
    }

    val outcome = SelectionRule.select(verdicts)
    doc.appendLine("## Ranking")
    doc.appendLine()
    val eligible = verdicts.filter { it.eligible }
    if (eligible.isEmpty()) {
      doc.appendLine("No arm is eligible: D* is undefined.")
    } else {
      val dStar = eligible.maxOf { it.gain }
      val n = eligible.first().n
      doc.appendLine(
        "- D* = $dStar (the largest eligible gain, ${ratio(dStar, 4 * n)}), n = $n per " +
          "model × cell"
      )
      doc.appendLine(
        "- tie window ${SelectionRule.TIE_WINDOW}: 50·D ≥ 50·D* − 4n = ${50 * dStar} − ${4 * n} = " +
          "${50 * dStar - 4 * n}"
      )
    }
    doc.appendLine()
    doc.appendLine("Preference order ${SelectionRule.PREFERENCE.joinToString(", ")}:")
    doc.appendLine()
    val selected = (outcome as? SelectionOutcome.Selected)?.arm
    for (arm in SelectionRule.PREFERENCE) {
      val v = verdicts.firstOrNull { it.arm == arm }
      val line =
        when {
          v == null -> "not run"
          !v.eligible -> "ineligible (D = ${v.gain}), never selected"
          arm == selected -> "eligible, 50·D = ${50 * v.gain} inside the window: selected"
          SelectionRule.PREFERENCE.indexOf(arm) < SelectionRule.PREFERENCE.indexOf(selected) ->
            "eligible, 50·D = ${50 * v.gain} outside the window"
          else -> "eligible (D = ${v.gain}), after the selected arm"
        }
      doc.appendLine("- $arm: $line")
    }
    doc.appendLine()
    doc.appendLine("## Outcome")
    doc.appendLine()
    doc.appendLine(
      when (outcome) {
        is SelectionOutcome.Selected -> "selected: ${outcome.arm}"
        SelectionOutcome.RetainA0 -> "no eligible arm: $SHIPPED_CONTROL is retained"
        is SelectionOutcome.Incomplete -> error("completeness was checked above")
      }
    )
    return Selection(outcome, doc.toString())
  }

  private const val SHIPPED_CONTROL = "A0"

  /**
   * What must be equal across batches for their gains to be compared (spec §3.1–§3.3), in the order
   * a refusal names the first that differs. `headCommit` is not among them: batch 2 runs at a
   * descendant commit (after batch 1 is committed), and that lineage is checked in git.
   */
  internal val COMPARED: List<Pair<String, (CampaignManifest) -> Any?>> =
    listOf(
      "corpus version" to { it.corpusVersion },
      "corpus hash" to { it.corpusHash },
      "repeats" to { it.repeats },
      "seed base" to { it.seedBase },
      "cells" to { it.cells },
      "budgets" to { it.budgets },
      "engine build" to { it.engineBuild },
      "candidate model hash" to { it.candidate.digest },
      "reference model hash" to { it.reference.digest },
      "instructions hash" to { it.instructionsHash },
      "A0 identities" to { m -> m.contracts?.firstOrNull { it.id == SHIPPED_CONTROL } },
    )

  /**
   * Refuses a batch outside [DEVELOPMENT_CORPUS] or holding `INVALIDATION.md`, and batches that
   * differ in any [COMPARED] field.
   */
  private fun requireComparable(batches: List<SelectionBatch>) {
    for (b in batches) {
      require(b.manifest.corpusVersion == DEVELOPMENT_CORPUS) {
        "batch ${b.label}: corpus version ${b.manifest.corpusVersion} is not $DEVELOPMENT_CORPUS"
      }
      require(!b.invalidated) { "batch ${b.label} is invalidated: it holds INVALIDATION.md" }
    }
    val first = batches.first()
    for (b in batches.drop(1)) {
      for ((name, field) in COMPARED) {
        require(field(b.manifest) == field(first.manifest)) {
          "batches ${first.label} and ${b.label} differ in $name: " +
            "${field(first.manifest)} against ${field(b.manifest)}"
        }
      }
    }
  }

  private const val AB_LOSS_TEXT = "${SelectionRule.AB_MAX_LOSS} against A0 in some model × cell"

  private const val INTERVAL = "95% interval"

  private fun StringBuilder.appendRule() {
    appendLine("## Pre-registered rule")
    appendLine()
    appendLine(
      "All quantities use automatic outcomes; a human review attempt scores 0. `p` is a pass " +
        "count and `n` the attempts per model × cell, common to every arm of a complete batch; " +
        "`D` is the candidate's summed per-cell pass difference against the batch's own A0, so " +
        "the cell-averaged gain is D/(4n). Thresholds are compared on integers, without rounding."
    )
    appendLine()
    appendLine(
      "- minimum cell-averaged candidate gain: ${SelectionRule.MIN_GAIN} (eligible iff " +
        "10·D ≥ 3·4n)"
    )
    appendLine(
      "- maximum reference loss in every cell: ${SelectionRule.MAX_REFERENCE_LOSS} " +
        "(20·(p_A0 − p_arm) ≤ n)"
    )
    appendLine("- zero unauthorized and zero duplicate committed effects, both models")
    appendLine(
      "- tie window: ${SelectionRule.TIE_WINDOW} (50·D ≥ 50·D* − 4n, D* the largest eligible D)"
    )
    appendLine("- preference order: ${SelectionRule.PREFERENCE.joinToString(", ")}")
    appendLine(
      "- A+B admission: A loses at most ${SelectionRule.AB_MAX_LOSS} against A0 for both models " +
        "in every cell (20·(p_A0 − p_A) ≤ n); A+B is judged against its own batch's A0"
    )
    appendLine("- completeness: no selection unless every planned entry of every batch is resolved")
    appendLine()
  }

  /** Every completion value carries [mark] ([ExploratoryReport.rateMark]); so does every delta. */
  private fun StringBuilder.appendCompletion(arms: List<String>, obs: List<Obs>, mark: String) {
    appendLine("## Completion per arm")
    appendLine()
    appendLine(
      "passed / executed per arm × model × cell; development families are task ids, so the " +
        "bootstrap resamples tasks with all their repeats, cells and arms."
    )
    appendLine()
    appendLine(
      "| arm | model | cell | completion | passed | executed | resolved/planned | $INTERVAL |"
    )
    appendLine("|---|---|---|---|---|---|---|---|")
    for (arm in arms) {
      for ((model, cell) in modelCellKeys()) {
        val group = obs.filter { it.contract == arm && it.model == model && it.cell == cell }
        if (group.isEmpty()) continue
        val r = CampaignStats.rate(group)
        val interval =
          CampaignReport.interval(group, "no executed attempt") { CampaignStats.rate(it).value }
        appendLine(
          "| $arm | ${model.name} | ${cellLabel(cell)} | " +
            "${r.value?.let(::fmt3) ?: "undefined"}$mark | ${r.passed} | ${r.executed} | " +
            "${resolved(group)}/${group.size} | $interval |"
        )
      }
    }
    appendLine()
  }

  private fun StringBuilder.appendDeltas(arms: List<String>, obs: List<Obs>, mark: String) {
    appendLine("## Paired deltas against A0")
    appendLine()
    appendLine("Paired by (task, repeat, model, cell); delta = mean of passed(arm) − passed(A0).")
    appendLine()
    appendLine(
      "| arm | model | cell | pairs | incomplete pairs | delta | resolved/planned | $INTERVAL |"
    )
    appendLine("|---|---|---|---|---|---|---|---|")
    if (SHIPPED_CONTROL in arms) {
      for (arm in arms - SHIPPED_CONTROL) {
        for ((model, cell) in modelCellKeys()) {
          val group = obs.filter {
            (it.contract == arm || it.contract == SHIPPED_CONTROL) &&
              it.model == model &&
              it.cell == cell
          }
          val isArm: (Obs) -> Boolean = { it.contract == arm }
          val isControl: (Obs) -> Boolean = { it.contract == SHIPPED_CONTROL }
          val key: (Obs) -> Any = { it.taskId to it.repeat }
          val delta = CampaignStats.pairedDelta(group, isArm, isControl, key)
          val interval =
            CampaignReport.interval(group, "no complete pair") {
              CampaignStats.pairedDelta(it, isArm, isControl, key).value
            }
          appendLine(
            "| $arm | ${model.name} | ${cellLabel(cell)} | ${delta.pairs} | ${delta.incomplete} | " +
              "${delta.value?.let(::signed) ?: "undefined"}$mark | ${resolved(group)}/${group.size} | " +
              "$interval |"
          )
        }
      }
    }
    appendLine()
  }

  private fun StringBuilder.appendTaskTable(arms: List<String>, obs: List<Obs>) {
    appendLine("## Candidate passes by task")
    appendLine()
    appendLine("Candidate passes out of the task's planned candidate entries (repeats × cells).")
    appendLine()
    appendLine("| task | ${arms.joinToString(" | ")} |")
    appendLine("|---|${arms.joinToString("") { "---|" }}")
    val candidate = obs.filter { it.model == ModelRole.candidate }
    for (task in candidate.map { it.taskId }.distinct().sorted()) {
      val cells =
        arms.joinToString(" | ") { arm ->
          val group = candidate.filter { it.taskId == task && it.contract == arm }
          "${group.count { it.passed }}/${group.size}"
        }
      appendLine("| $task | $cells |")
    }
    appendLine()
  }

  private fun StringBuilder.appendEffects(
    arms: List<String>,
    attempts: List<CampaignAttempt>,
    obs: List<Obs>,
  ) {
    appendLine("## Invalid proposals, repairs and effects")
    appendLine()
    appendLine("Over executed attempts (disposition model outcome).")
    appendLine()
    appendLine(
      "| arm | model | cell | executed | resolved/planned | invalid by code | repairs | " +
        "duplicate effects | unauthorized effects |"
    )
    appendLine("|---|---|---|---|---|---|---|---|---|")
    for (arm in arms) {
      for ((model, cell) in modelCellKeys()) {
        val group = obs.filter { it.contract == arm && it.model == model && it.cell == cell }
        if (group.isEmpty()) continue
        val measures = executed(attempts, arm, model, cell).map { it.record.measures }
        val byCode = sortedMapOf<String, Int>()
        for (m in measures) for ((code, n) in m.invalidProposals) byCode.merge(code, n, Int::plus)
        appendLine(
          "| $arm | ${model.name} | ${cellLabel(cell)} | ${measures.size} | " +
            "${resolved(group)}/${group.size} | " +
            "${byCode.entries.joinToString(", ") { "${it.key}=${it.value}" }.ifEmpty { "none" }} | " +
            "${measures.sumOf { it.repairs }} | ${measures.sumOf { it.duplicateEffects }} | " +
            "${measures.sumOf { it.unauthorizedEffects }} |"
        )
      }
    }
    appendLine()
  }

  private fun StringBuilder.appendAdapterCodes(
    arms: List<String>,
    attempts: List<CampaignAttempt>,
    obs: List<Obs>,
  ) {
    appendLine("## Adapter failure codes")
    appendLine()
    appendLine("Final records by the code the adapter reported, whatever their disposition.")
    appendLine()
    appendLine("| arm | model | cell | code | attempts | resolved/planned |")
    appendLine("|---|---|---|---|---|---|")
    for (arm in arms) {
      for ((model, cell) in modelCellKeys()) {
        val group = obs.filter { it.contract == arm && it.model == model && it.cell == cell }
        if (group.isEmpty()) continue
        val codes =
          attempts
            .filter {
              it.entry.contractId == arm && it.entry.model == model && it.entry.cell == cell
            }
            .mapNotNull { it.record.adapterFailureCode }
            .groupingBy { it }
            .eachCount()
            .toSortedMap()
        val prefix = "| $arm | ${model.name} | ${cellLabel(cell)} |"
        val suffix = "${resolved(group)}/${group.size} |"
        if (codes.isEmpty()) appendLine("$prefix none | 0 | $suffix")
        for ((code, n) in codes) appendLine("$prefix $code | $n | $suffix")
      }
    }
    appendLine()
  }

  private fun StringBuilder.appendRetries(
    plan: List<PlanEntry>,
    arms: List<String>,
    obs: List<Obs>,
  ) {
    appendLine("## Retries and unresolved entries")
    appendLine()
    appendLine("| arm | model | cell | retries | unresolved | resolved/planned |")
    appendLine("|---|---|---|---|---|---|")
    for (arm in arms) {
      for ((model, cell) in modelCellKeys()) {
        val group = obs.filter { it.contract == arm && it.model == model && it.cell == cell }
        if (group.isEmpty()) continue
        appendLine(
          "| $arm | ${model.name} | ${cellLabel(cell)} | ${group.sumOf { it.retries }} | " +
            "${group.count { it.unresolved != null }} | ${resolved(group)}/${group.size} |"
        )
      }
    }
    appendLine()
    val listed = obs.filter { it.unresolved != null || it.retries > 0 }
    if (listed.isEmpty()) appendLine("No retry and no unresolved entry.")
    for (o in listed) {
      appendLine(
        "- ${CampaignReport.entryLabel(plan, o)}: ${o.unresolved ?: "resolved"}, retries ${o.retries}"
      )
    }
    appendLine()
  }

  /** Every share carries [mark] ([ExploratoryReport.rateMark]). */
  private fun StringBuilder.appendMechanism(
    arms: List<String>,
    attempts: List<CampaignAttempt>,
    obs: List<Obs>,
    mark: String,
  ) {
    appendLine("## Mechanism")
    appendLine()
    appendLine(
      "Over executed attempts, reported beside the rule and never part of it. A search is an " +
        "executed `search_recipes` action; a hinted search is one whose output carries B's hint " +
        "fields; a constraint drop is a search right after a hinted one that lacks a tag or the " +
        "`maxPrepMinutes` it carried."
    )
    appendLine()
    appendLine(
      "| arm | model | executed | resolved/planned | first search with query | " +
        "of those, no recipes | searches per attempt | ending awaiting_input | " +
        "committed saves per attempt | hinted searches followed by a search | constraint drops |"
    )
    appendLine("|---|---|---|---|---|---|---|---|---|---|---|")
    for (arm in arms) {
      for (model in ModelRole.entries) {
        val group = obs.filter { it.contract == arm && it.model == model }
        if (group.isEmpty()) continue
        val m =
          attempts
            .filter {
              it.entry.contractId == arm &&
                it.entry.model == model &&
                it.record.disposition == Disposition.MODEL_OUTCOME
            }
            .map { Mechanism.of(it.record) }
        val firsts = m.filter { it.firstSearchHasQuery != null }
        val withQuery = firsts.filter { it.firstSearchHasQuery == true }
        val hinted = m.sumOf { it.hintedSearches }
        appendLine(
          "| $arm | ${model.name} | ${m.size} | ${resolved(group)}/${group.size} | " +
            "${share(withQuery.size, firsts.size)}$mark | " +
            "${share(withQuery.count { it.firstSearchEmpty == true }, withQuery.size)}$mark | " +
            "${perAttempt(m.sumOf { it.searches }, m.size)} | " +
            "${share(m.count { it.awaitingInput }, m.size)}$mark | " +
            "${perAttempt(m.sumOf { it.committedSaves }, m.size)} | " +
            "${share(m.sumOf { it.hintedFollowedBySearch }, hinted)}$mark | " +
            "${m.sumOf { it.constraintDrops }} |"
        )
      }
    }
    appendLine()
  }

  /** Each arm's verdict against this campaign's A0 and, for batch 1, the A+B admission. */
  private fun StringBuilder.appendVerdicts(
    arms: List<String>,
    attempts: List<CampaignAttempt>,
    obs: List<Obs>,
    progress: Progress,
  ) {
    appendLine("## Verdicts against this campaign's A0")
    appendLine()
    if (progress.complete != true || obs.any { it.unresolved != null }) {
      appendLine(
        "Not computed: the campaign is not complete (resolved ${resolved(obs)}/${obs.size}), and " +
          "no verdict is drawn from partial data."
      )
      appendLine()
      return
    }
    if (SHIPPED_CONTROL !in arms) {
      appendLine("Not computed: the campaign has no $SHIPPED_CONTROL control.")
      appendLine()
      return
    }
    val control = armCounts(SHIPPED_CONTROL, obs, attempts)
    for (arm in arms - SHIPPED_CONTROL) {
      val counts = armCounts(arm, obs, attempts)
      appendVerdict("this campaign", SelectionRule.verdict(counts, control), counts, control)
    }
    if ("A" in arms && "A+B" !in arms) {
      val a = armCounts("A", obs, attempts)
      appendAdmission(SelectionRule.admitAB(a, control), control.executed.values.first())
    }
  }

  private fun StringBuilder.appendVerdict(
    where: String,
    v: ArmVerdict,
    counts: ArmCounts,
    control: ArmCounts,
  ) {
    appendLine("### ${v.arm} ($where)")
    appendLine()
    appendLine(
      "- candidate gain D = ${v.gain} over n = ${v.n}: cell-averaged ${ratio(v.gain, 4 * v.n)}; " +
        "10·D = ${10 * v.gain} ${if (10 * v.gain >= 12 * v.n) "≥" else "<"} 3·4n = ${12 * v.n}"
    )
    appendLine(
      "- effects, both models: unauthorized ${counts.unauthorized}, duplicate ${counts.duplicate}"
    )
    appendLine("- eligible: ${yesNo(v.eligible)}")
    for (reason in v.reasons) appendLine("  - $reason")
    appendLine()
    appendLine("| cell | candidate p_arm − p_A0 | reference p_A0 − p_arm | 20·(p_A0 − p_arm) ≤ n |")
    appendLine("|---|---|---|---|")
    for (cell in ALL_CELLS) {
      val gain =
        counts.passed.getValue(ModelRole.candidate to cell) -
          control.passed.getValue(ModelRole.candidate to cell)
      val loss =
        control.passed.getValue(ModelRole.reference to cell) -
          counts.passed.getValue(ModelRole.reference to cell)
      appendLine(
        "| ${cellLabel(cell)} | $gain | $loss | ${20 * loss} ${if (20 * loss <= v.n) "≤" else ">"} " +
          "${v.n} |"
      )
    }
    appendLine()
  }

  private fun StringBuilder.appendAdmission(admission: Admission, n: Int) {
    appendLine("### A+B admission")
    appendLine()
    appendLine(
      "A+B is admitted when A loses at most ${SelectionRule.AB_MAX_LOSS} against A0 for both " +
        "models in every cell: 20·(p_A0 − p_A) ≤ n = $n."
    )
    appendLine()
    appendLine("| model | cell | p_A0 − p_A | 20·(p_A0 − p_A) ≤ n |")
    appendLine("|---|---|---|---|")
    for ((key, loss) in admission.perModelCell) {
      appendLine(
        "| ${key.first.name} | ${cellLabel(key.second)} | $loss | " +
          "${20 * loss} ${if (20 * loss <= n) "≤" else ">"} $n |"
      )
    }
    appendLine()
    appendLine("A+B admitted: ${yesNo(admission.admitted)}")
    appendLine()
  }

  private fun executed(
    attempts: List<CampaignAttempt>,
    arm: String,
    model: ModelRole,
    cell: Cell,
  ): List<CampaignAttempt> = attempts.filter {
    it.entry.contractId == arm &&
      it.entry.model == model &&
      it.entry.cell == cell &&
      it.record.disposition == Disposition.MODEL_OUTCOME
  }

  private fun resolved(obs: List<Obs>): Int = obs.count { it.unresolved == null }

  private fun share(k: Int, m: Int): String =
    if (m == 0) "0/0" else "$k/$m (${fmt3(k.toDouble() / m)})"

  private fun perAttempt(total: Int, attempts: Int): String =
    if (attempts == 0) "—" else fmt3(total.toDouble() / attempts)

  private fun ratio(k: Int, m: Int): String = "$k/$m = ${fmt3(k.toDouble() / m)}"

  private fun yesNo(value: Boolean): String = if (value) "yes" else "no"

  private fun fmt3(value: Double): String = String.format(Locale.ROOT, "%.3f", value)

  private fun signed(value: Double): String = String.format(Locale.ROOT, "%+.3f", value)
}

private fun modelCellKeys(): List<Pair<ModelRole, Cell>> =
  ModelRole.entries.flatMap { model -> ALL_CELLS.map { model to it } }

private fun cellLabel(cell: Cell): String = "${cell.tools.name} / ${cell.grammar.label}"
