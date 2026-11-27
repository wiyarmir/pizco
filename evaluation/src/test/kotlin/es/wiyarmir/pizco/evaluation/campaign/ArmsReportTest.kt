package es.wiyarmir.pizco.evaluation.campaign

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class ArmsReportTest {
  @TempDir lateinit var root: Path

  private fun arms(b: SelectionBatch): String =
    ArmsReport.markdown(b.manifest, b.attempts, b.obs, b.progress)

  @Test
  fun armsMdPrintsTheRuleConstantsAndEveryQuantity() {
    // Batch 1 over ten tasks, one repeat: A0's candidate passes nothing, A's passes the first
    // three tasks in every cell (D = 12), B's the first task (D = 4), C's nothing; the reference
    // passes five per cell everywhere.
    val store =
      writeBatch(root, listOf("A0", "A", "B", "C"), taskIds(10), 1) { contract, model, _ ->
        when {
          model == ModelRole.reference -> 5
          contract == "A" -> 3
          contract == "B" -> 1
          else -> 0
        }
      }
    val markdown = arms(selectionBatch("b1", store))

    assertContains(markdown, "- complete: yes (resolved 320/320 planned entries)")
    assertContains(
      markdown,
      "- minimum cell-averaged candidate gain: 0.30 (eligible iff 10·D ≥ 3·4n)",
    )
    assertContains(markdown, "- maximum reference loss in every cell: 0.05")
    assertContains(markdown, "- tie window: 0.02 (50·D ≥ 50·D* − 4n")
    assertContains(markdown, "- preference order: A, B, A+B, C")
    assertEquals(SelectionRule.MIN_GAIN, "0.30")
    assertEquals(SelectionRule.MAX_REFERENCE_LOSS, "0.05")
    assertEquals(SelectionRule.TIE_WINDOW, "0.02")
    assertEquals(SelectionRule.AB_MAX_LOSS, "0.05")

    val lines = markdown.lines()
    fun row(prefix: String): String = lines.single { it.startsWith(prefix) }
    assertTrue(
      row("| A | candidate | all / constrained | 0.300 | 3 | 10 | 10/10 |")
        .contains("10 families, 10 tasks")
    )
    assertTrue(
      row("| A | candidate | all / constrained | 10 | 0 | +0.300 | 20/20 |")
        .contains("95% family bootstrap")
    )
    // The task × arm table: candidate passes out of repeats × cells.
    assertContains(markdown, "| task | A0 | A | B | C |")
    assertEquals("| t01 | 0/4 | 4/4 | 4/4 | 0/4 |", row("| t01 |"))
    assertEquals("| t04 | 0/4 | 0/4 | 0/4 | 0/4 |", row("| t04 |"))
    assertTrue(
      row("| C | reference | all / constrained | 10 | 10/10 | none | 0 | 0 | 0 |").isNotEmpty()
    )
    assertTrue(row("| B | candidate | all / constrained | none | 0 | 10/10 |").isNotEmpty())
    assertTrue(row("| B | candidate | all / constrained | 0 | 0 | 10/10 |").isNotEmpty())
    assertContains(markdown, "## Mechanism")
    // testAttempt records carry no trace: no search, so the shares are over nothing.
    assertEquals(
      "| A0 | candidate | 40 | 40/40 | 0/0 | 0/0 | 0.000 | 0/40 (0.000) | 0.000 | 0/0 | 0 |",
      row("| A0 | candidate | 40 |"),
    )

    // The verdicts against this campaign's A0, and batch 1's A+B admission arithmetic.
    val verdicts = markdown.substringAfter("## Verdicts against this campaign's A0")
    val a = verdicts.substringAfter("### A (this campaign)").substringBefore("### B")
    assertContains(
      a,
      "- candidate gain D = 12 over n = 10: cell-averaged 12/40 = 0.300; 10·D = 120 ≥ 3·4n = 120",
    )
    assertContains(a, "- eligible: yes")
    val b = verdicts.substringAfter("### B (this campaign)").substringBefore("### C")
    assertContains(b, "- eligible: no")
    assertContains(b, "  - candidate gain D = 4 is below 0.30: 10·D = 40 < 3·4n = 120")
    val admission = verdicts.substringAfter("### A+B admission")
    assertContains(admission, "| candidate | all / constrained | -3 | -60 ≤ 10 |")
    assertContains(admission, "| reference | state_dependent / unconstrained | 0 | 0 ≤ 10 |")
    assertContains(admission, "A+B admitted: yes")
  }

  @Test
  fun armsMdComputesNoVerdictOnAnIncompleteCampaign() {
    val plan = CampaignPlan.build(taskIds(2), 1, 1, ALL_CELLS, listOf("A0", "A"))
    val store =
      writeCampaign(root, plan, corpusVersion = ArmsReport.DEVELOPMENT_CORPUS) {
        if (it.ordinal == 3) Planned.Unfinished else Planned.Done(recordFor(it))
      }
    val markdown = arms(selectionBatch("b1", store))
    assertContains(markdown, "- complete: no (resolved 31/32 planned entries)")
    assertContains(markdown, "Not computed: the campaign is not complete (resolved 31/32)")
    assertTrue("### A (this campaign)" !in markdown)
  }

  @Test
  fun armsMdPrintsNoVerdictOutsideTheDevelopmentCorpus() {
    val store =
      writeBatch(root, listOf("A0", "A"), taskIds(2), 1, corpusVersion = "corpus-v1") { _, _, _ ->
        1
      }
    val markdown = arms(selectionBatch("b1", store))
    assertTrue("## Verdicts" !in markdown, markdown)
    assertContains(markdown, "| A | candidate | all / constrained | 0.500 | 1 | 2 | 2/2 |")
  }

  @Test
  fun taskBootstrapResamplesTasksNotRepeats() {
    // Fourteen development tasks without a family, three repeats each.
    val store =
      writeBatch(root, listOf("A0", "A"), taskIds(14), 3) { contract, _, _ ->
        if (contract == "A") 21 else 7
      }
    val b = selectionBatch("b1", store)
    val group =
      b.obs.filter {
        it.contract == "A" && it.model == ModelRole.candidate && it.cell == ALL_CELLS[0]
      }
    assertEquals(42, group.size)
    val interval = assertNotNull(CampaignStats.bootstrap(group) { CampaignStats.rate(it).value })
    assertEquals(14, interval.families)
    assertEquals(14, interval.tasks)
    assertContains(
      arms(b).lines().single { it.startsWith("| A | candidate | all / constrained | 0.500 |") },
      "14 families, 14 tasks",
    )
  }
}
