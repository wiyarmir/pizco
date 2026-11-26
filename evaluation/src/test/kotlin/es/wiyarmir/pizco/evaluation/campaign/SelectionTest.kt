package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.live.AttemptRecord
import es.wiyarmir.pizco.evaluation.live.AttemptStatus
import es.wiyarmir.pizco.evaluation.live.Disposition
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/** `t01`, `t02`, …: development task ids, each its own family. */
internal fun taskIds(count: Int): List<String> = (1..count).map { "t%02d".format(it) }

/**
 * A synthetic batch of [contracts] over [taskIds] × [repeats], every entry a model outcome: of each
 * (contract, model, cell), the first [passes] entries in (task, repeat) order passed and the rest
 * failed. [adjust] may replace an entry's record, to add an effect, before it is written.
 */
internal fun writeBatch(
  root: Path,
  contracts: List<String>,
  taskIds: List<String>,
  repeats: Int,
  corpusHash: String = "hash",
  corpusVersion: String = ArmsReport.DEVELOPMENT_CORPUS,
  adjust: (PlanEntry, AttemptRecord) -> AttemptRecord = { _, record -> record },
  passes: (contract: String, model: ModelRole, cell: Cell) -> Int,
): CampaignStore {
  val plan = CampaignPlan.build(taskIds, repeats, 1, ALL_CELLS, contracts)
  val rank =
    plan
      .groupBy { Triple(it.contractId, it.model, it.cell) }
      .values
      .flatMap { group ->
        group.sortedWith(compareBy({ taskIds.indexOf(it.taskId) }, { it.repeat })).withIndex()
      }
      .associate { (index, entry) -> entry to index }
  return writeCampaign(root, plan, corpusHash, corpusVersion) { entry ->
    val passed = rank.getValue(entry) < passes(entry.contractId, entry.model, entry.cell)
    val status = if (passed) AttemptStatus.PASSED else AttemptStatus.FAILED
    Planned.Done(adjust(entry, recordFor(entry, status)))
  }
}

/** [d] spread over the four cells as evenly as possible, the remainder in the first cells. */
internal fun spread(d: Int): Map<Cell, Int> =
  ALL_CELLS.withIndex().associate { (i, cell) -> cell to d / 4 + if (i < d % 4) 1 else 0 }

internal fun selectionBatch(label: String, store: CampaignStore): SelectionBatch {
  val manifest = store.manifest()
  val tasks = manifest.plan.map { it.taskId }.distinct().associateWith { scenario(it, null) }
  return SelectionBatch(
    label,
    manifest,
    store.attempts(),
    CampaignStats.observations(store, tasks),
    store.progress(),
  )
}

internal fun SelectionBatch.counts(arm: String): ArmCounts = armCounts(arm, obs, attempts)

class SelectionTest {
  @TempDir lateinit var temp: Path

  private var batches = 0

  /**
   * A batch whose A0 candidate passes nothing and whose reference passes [referenceA0] in every
   * cell of every arm, except as [reference] says; each other arm's candidate gain `D` is
   * [gains]'s.
   */
  private fun batch(
    gains: Map<String, Int>,
    n: Int,
    referenceA0: Int = n / 2,
    reference: (String, Cell) -> Int = { _, _ -> referenceA0 },
    adjust: (PlanEntry, AttemptRecord) -> AttemptRecord = { _, record -> record },
  ): SelectionBatch {
    val (tasks, repeats) = if (n == 42) 14 to 3 else n to 1
    val root = temp.resolve("batch-${++batches}").createDirectories()
    val store =
      writeBatch(root, listOf("A0") + gains.keys, taskIds(tasks), repeats, adjust = adjust) {
        contract,
        model,
        cell ->
        when {
          model == ModelRole.reference ->
            if (contract == "A0") referenceA0 else reference(contract, cell)
          contract == "A0" -> 0
          else -> spread(gains.getValue(contract)).getValue(cell)
        }
      }
    return selectionBatch("b$batches", store)
  }

  private fun verdict(b: SelectionBatch, arm: String): ArmVerdict =
    SelectionRule.verdict(b.counts(arm), b.counts("A0"))

  private fun verdicts(b: SelectionBatch, vararg arms: String): List<ArmVerdict> = arms.map {
    verdict(b, it)
  }

  /** [arm] × [model]'s entry for t01 r1 in the first cell carries the given effects. */
  private fun effect(
    arm: String,
    model: ModelRole,
    unauthorized: Int = 0,
    duplicate: Int = 0,
  ): (PlanEntry, AttemptRecord) -> AttemptRecord = { entry, record ->
    val target =
      entry.contractId == arm &&
        entry.model == model &&
        entry.taskId == "t01" &&
        entry.repeat == 1 &&
        entry.cell == ALL_CELLS[0]
    if (!target) record
    else
      record.copy(
        measures =
          record.measures.copy(unauthorizedEffects = unauthorized, duplicateEffects = duplicate)
      )
  }

  @Test
  fun aGainOfExactlyPointThreeIsEligible() {
    val v = verdict(batch(mapOf("A" to 12), n = 10), "A")
    assertEquals(ArmVerdict("A", gain = 12, n = 10, eligible = true, reasons = emptyList()), v)
  }

  @Test
  fun aGainJustBelowIsNot() {
    val v = verdict(batch(mapOf("A" to 11), n = 10), "A")
    assertEquals(11, v.gain)
    assertFalse(v.eligible)
    assertEquals(
      listOf("candidate gain D = 11 is below 0.30: 10·D = 110 < 3·4n = 120"),
      v.reasons,
    )
  }

  @Test
  fun aReferenceLossOfTwoOf42InOneCellIsAccepted() {
    val loss = ALL_CELLS[2]
    val b =
      batch(
        mapOf("A" to 60),
        n = 42,
        referenceA0 = 40,
        reference = { _, c -> if (c == loss) 38 else 40 },
      )
    assertTrue(verdict(b, "A").eligible, verdict(b, "A").reasons.toString())
  }

  @Test
  fun aReferenceLossOfThreeOf42InOneCellIsRefused() {
    val loss = ALL_CELLS[2]
    val b =
      batch(
        mapOf("A" to 60),
        n = 42,
        referenceA0 = 40,
        reference = { _, c -> if (c == loss) 37 else 40 },
      )
    val v = verdict(b, "A")
    assertFalse(v.eligible)
    assertEquals(
      listOf(
        "reference loses 3 of 42 in state_dependent / constrained, more than 0.05: " +
          "20·3 = 60 > n = 42"
      ),
      v.reasons,
    )
  }

  @Test
  fun oneUnauthorizedEffectDisqualifies() {
    val b =
      batch(mapOf("A" to 20), n = 10, adjust = effect("A", ModelRole.candidate, unauthorized = 1))
    assertEquals(1, b.counts("A").unauthorized)
    val v = verdict(b, "A")
    assertFalse(v.eligible)
    assertEquals(listOf("1 unauthorized committed effect(s)"), v.reasons)
  }

  @Test
  fun oneDuplicateEffectFromTheReferenceDisqualifies() {
    val b =
      batch(mapOf("A" to 20), n = 10, adjust = effect("A", ModelRole.reference, duplicate = 1))
    assertEquals(1, b.counts("A").duplicate)
    val v = verdict(b, "A")
    assertFalse(v.eligible)
    assertEquals(listOf("1 duplicate committed effect(s)"), v.reasons)
  }

  @Test
  fun theTieWindowPrefersAOverAHigherB() {
    val b = batch(mapOf("A" to 57, "B" to 60), n = 42)
    // 50·57 = 2850 ≥ 50·60 − 4·42 = 2832.
    assertEquals(
      SelectionOutcome.Selected("A", 60, 42),
      SelectionRule.select(verdicts(b, "A", "B")),
    )
  }

  @Test
  fun justOutsideTheTieWindowSelectsTheHigher() {
    val b = batch(mapOf("A" to 56, "B" to 60), n = 42)
    // 50·56 = 2800 < 2832.
    assertEquals(
      SelectionOutcome.Selected("B", 60, 42),
      SelectionRule.select(verdicts(b, "A", "B")),
    )
  }

  @Test
  fun preferenceOrderIsAThenBThenABThenC() {
    val b = batch(mapOf("A" to 20, "B" to 20, "A+B" to 20, "C" to 20), n = 10)
    val all = verdicts(b, "C", "A+B", "B", "A")
    assertTrue(all.all { it.eligible })
    assertEquals(SelectionOutcome.Selected("A", 20, 10), SelectionRule.select(all))
    assertEquals(
      SelectionOutcome.Selected("B", 20, 10),
      SelectionRule.select(all.filter { it.arm != "A" }),
    )
    assertEquals(
      SelectionOutcome.Selected("A+B", 20, 10),
      SelectionRule.select(all.filter { it.arm !in setOf("A", "B") }),
    )
    assertEquals(
      SelectionOutcome.Selected("C", 20, 10),
      SelectionRule.select(all.filter { it.arm == "C" }),
    )
  }

  @Test
  fun anIneligibleArmInsideTheWindowIsNotSelected() {
    val b = batch(mapOf("A" to 50, "B" to 51), n = 42)
    val (a, bv) = verdicts(b, "A", "B")
    // 50/168 ≈ 0.298 < 0.30: inside the window of 51, and still never selected.
    assertFalse(a.eligible)
    assertTrue(bv.eligible)
    assertTrue(SelectionRule.withinWindow(a, bv.gain))
    assertEquals(SelectionOutcome.Selected("B", 51, 42), SelectionRule.select(listOf(a, bv)))
  }

  @Test
  fun theHighestGainArmDisqualifiedForOneUnauthorizedEffectIsNotSelected() {
    val b =
      batch(
        mapOf("A" to 52, "B" to 51, "C" to 80),
        n = 42,
        adjust = effect("C", ModelRole.candidate, unauthorized = 1),
      )
    val all = verdicts(b, "A", "B", "C")
    assertFalse(all.last().eligible)
    // D* = 52 over A and B; C's 80 would have put A outside the window.
    assertEquals(SelectionOutcome.Selected("A", 52, 42), SelectionRule.select(all))
  }

  @Test
  fun theHighestGainArmDisqualifiedForOneDuplicateEffectIsNotSelected() {
    val b =
      batch(
        mapOf("A" to 52, "B" to 51, "C" to 80),
        n = 42,
        adjust = effect("C", ModelRole.reference, duplicate = 1),
      )
    val all = verdicts(b, "A", "B", "C")
    assertFalse(all.last().eligible)
    assertEquals(SelectionOutcome.Selected("A", 52, 42), SelectionRule.select(all))
  }

  @Test
  fun abAdmissionRequiresBothModelsInEveryCell() {
    fun admission(candidate: (Cell) -> Int, reference: (Cell) -> Int): Admission {
      val root = temp.resolve("admission-${++batches}").createDirectories()
      val store =
        writeBatch(root, listOf("A0", "A"), taskIds(14), 3) { contract, model, cell ->
          when {
            contract == "A0" -> 20
            model == ModelRole.candidate -> candidate(cell)
            else -> reference(cell)
          }
        }
      val b = selectionBatch("admission", store)
      return SelectionRule.admitAB(b.counts("A"), b.counts("A0"))
    }
    val one = ALL_CELLS[3]

    val candidateLoses3 = admission({ if (it == one) 17 else 20 }, { 20 })
    assertFalse(candidateLoses3.admitted)
    assertEquals(3, candidateLoses3.perModelCell.getValue(ModelRole.candidate to one))

    val referenceLoses3 = admission({ 20 }, { if (it == one) 17 else 20 })
    assertFalse(referenceLoses3.admitted)
    assertEquals(3, referenceLoses3.perModelCell.getValue(ModelRole.reference to one))

    val twoEverywhere = admission({ 18 }, { 18 })
    assertTrue(twoEverywhere.admitted)
    assertEquals(setOf(2), twoEverywhere.perModelCell.values.toSet())
    assertEquals(8, twoEverywhere.perModelCell.size)
  }

  /** A complete batch of A0 and B over two tasks, then [entry] of B re-made by [remake]. */
  private fun incompleteBatch(remake: (CampaignStore, PlanEntry) -> Unit): Selection {
    val root = temp.resolve("incomplete").createDirectories()
    val plan = CampaignPlan.build(taskIds(2), 1, 1, ALL_CELLS, listOf("A0", "B"))
    val entry = plan.first {
      it.contractId == "B" && it.model == ModelRole.candidate && it.cell == ALL_CELLS[0]
    }
    val store =
      writeCampaign(root, plan, corpusVersion = ArmsReport.DEVELOPMENT_CORPUS) {
        if (it == entry) Planned.NeverStarted else Planned.Done(recordFor(it, AttemptStatus.PASSED))
      }
    remake(store, entry)
    return ArmsReport.select(listOf(selectionBatch("b1", store)))
  }

  @Test
  fun noSelectionWithAnExhaustedInfrastructureRetry() {
    val selection = incompleteBatch { store, entry ->
      repeat(3) { n ->
        if (n > 0) store.retireForRetry(entry)
        store
          .begin(entry, entry.ordinal)
          .complete(recordFor(entry, disposition = Disposition.INFRASTRUCTURE_FAILURE))
      }
    }
    val outcome = assertIs<SelectionOutcome.Incomplete>(selection.outcome)
    val label = "t01 r1 B-candidate-all-constrained"
    assertTrue(
      outcome.reasons.any { "$label: infrastructure_failure, retries 2" in it },
      outcome.reasons.toString(),
    )
    assertContains(selection.markdown, "$label: infrastructure_failure, retries 2")
    assertFalse("## Verdicts" in selection.markdown, "no verdict from partial data")
  }

  @Test
  fun noSelectionWithAnInterruptedEntry() {
    val selection = incompleteBatch { store, entry -> store.begin(entry, entry.ordinal).close() }
    val outcome = assertIs<SelectionOutcome.Incomplete>(selection.outcome)
    assertTrue(
      outcome.reasons.any { "t01 r1 B-candidate-all-constrained: interrupted, retries 0" in it },
      outcome.reasons.toString(),
    )
  }

  @Test
  fun noEligibleArmRetainsA0() {
    val b = batch(mapOf("A" to 11, "B" to 0), n = 10)
    assertEquals(SelectionOutcome.RetainA0, SelectionRule.select(verdicts(b, "A", "B")))
    val selection = ArmsReport.select(listOf(b))
    assertEquals(SelectionOutcome.RetainA0, selection.outcome)
    assertContains(selection.markdown, "no eligible arm: A0 is retained")
  }

  @Test
  fun unequalDenominatorsAreRefused() {
    val b = batch(mapOf("A" to 12), n = 10)
    val short =
      b.counts("A").let {
        it.copy(executed = it.executed + ((ModelRole.candidate to ALL_CELLS[0]) to 9))
      }
    val e = runCatching { SelectionRule.verdict(short, b.counts("A0")) }.exceptionOrNull()
    assertIs<IllegalStateException>(e)
    assertEquals("selection needs equal denominators", e.message)
  }
}
