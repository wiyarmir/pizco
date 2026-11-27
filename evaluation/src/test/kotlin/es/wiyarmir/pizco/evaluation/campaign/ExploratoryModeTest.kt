package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.live.AttemptStatus
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * The report side of the exploratory replay of M4.4 §4, which stays after its run path went with
 * the shipped contract (R-387), so a replay directory keeps its report. Each case builds its
 * directory through [writeCampaign] with an exploratory manifest.
 */
class ExploratoryModeTest {
  @TempDir lateinit var temp: Path

  private val reportRoot
    get() = temp.resolve("replay")

  private val tasks = mapOf("a" to scenario("a"), "b" to scenario("b"))

  /** Two tasks, A0 and A, one repeat: 32 entries. */
  private val replayPlan = CampaignPlan.build(listOf("a", "b"), 1, 1, ALL_CELLS, listOf("A0", "A"))

  private fun replayManifest(mode: CampaignMode? = CampaignMode.exploratory) =
    syntheticManifest(replayPlan)
      .copy(
        evaluationVersion = "replay-1",
        mode = mode,
        label = if (mode == CampaignMode.exploratory) EXPLORATORY_LABEL else null,
      )

  /**
   * Of task `b`'s candidate constrained entries, A0's two are infrastructure failures, A's
   * all/constrained never started and its state_dependent/constrained is unfinished: 28 of 32
   * resolved. Every other entry passed.
   */
  private fun incompleteOutcome(entry: PlanEntry): Planned {
    val constrained = entry.cell.grammar == LlamaMode.CONSTRAINED
    if (entry.taskId != "b" || entry.model != ModelRole.candidate || !constrained) {
      return Planned.Done(recordFor(entry, AttemptStatus.PASSED))
    }
    return when {
      entry.contractId == "A0" ->
        Planned.Done(recordFor(entry, disposition = Disposition.INFRASTRUCTURE_FAILURE))
      entry.cell.tools == Tools.all -> Planned.NeverStarted
      else -> Planned.Unfinished
    }
  }

  private fun reports(store: CampaignStore): Pair<String, String> {
    val obs = CampaignStats.observations(store, tasks)
    val manifest = store.manifest()
    return CampaignReport.summaryMarkdown(manifest, store.attempts(), obs, store.progress()) to
      ArmsReport.markdown(manifest, store.attempts(), obs, store.progress())
  }

  /** The body rows of every table whose header row starts with [header], in order. */
  private fun rowsOf(markdown: String, header: String): List<String> {
    val rows = mutableListOf<String>()
    var inside = false
    for (line in markdown.lines()) {
      when {
        line.startsWith(header) -> inside = true
        inside && line.startsWith("|---") -> Unit
        inside && line.startsWith("| ") -> rows += line
        else -> inside = false
      }
    }
    return rows
  }

  private val rateTables =
    listOf(
      "| scope | completion rate |",
      "| model | grammar | comparison |",
      "| model | tools | comparison |",
      "| cell | comparison |",
      "| model | complete blocks |",
    )

  private val armTables =
    listOf("| arm | model | cell | completion |", "| arm | model | cell | pairs |")

  private val mechanismTable = "| arm | model | executed | resolved/planned | first search"

  @Test
  fun theLabelIsTheFirstHeadingOfSummaryAndArms() {
    assertEquals(
      "Exploratory diagnostic replay on previously exposed corpus-v1; not held-out evidence; " +
        "not an eval-1 reproduction.",
      EXPLORATORY_LABEL,
    )
    val store =
      writeCampaign(reportRoot, replayPlan, manifest = replayManifest()) {
        Planned.Done(recordFor(it, AttemptStatus.PASSED))
      }
    assertTrue(store.progress().complete == true)

    val (summary, arms) = reports(store)

    for ((file, text) in listOf("SUMMARY.md" to summary, "ARMS.md" to arms)) {
      val lines = text.lines()
      assertEquals("# $EXPLORATORY_LABEL", lines.first(), file)
      assertEquals(
        "Its A0 contract is eval-1's. It differs from eval-1 in the selected arm and in the " +
          "harness instrumentation and the reporting: the adapter failure code, the five " +
          "recorded budgets, the three identities, the stop record, the infrastructure-failure " +
          "policy, selected-plan exclusion grading and `ARMS.md`.",
        lines.drop(1).first { it.isNotBlank() },
        file,
      )
      assertFalse("Incomplete:" in text, "a complete replay is not labelled incomplete: $file")
      assertFalse("(incomplete)" in text, file)
    }
    assertContains(summary, "- frozen commit: none (exploratory replay)")
  }

  @Test
  fun anIncompleteReplayIsLabelledIncompleteWithItsResolvedFraction() {
    val store =
      writeCampaign(
        reportRoot,
        replayPlan,
        manifest = replayManifest(),
        outcome = ::incompleteOutcome,
      )
    assertEquals(false, store.progress().complete)

    val (summary, arms) = reports(store)

    val incomplete =
      "Incomplete: 28 / 32 entries resolved; unresolved: infrastructure_failure 2, interrupted 1, " +
        "unrun 1; no comparative rate for the full corpus is claimed."
    for ((file, text) in listOf("SUMMARY.md" to summary, "ARMS.md" to arms)) {
      val lines = text.lines()
      assertEquals("# $EXPLORATORY_LABEL", lines[0], file)
      assertEquals(incomplete, lines.drop(1).first { it.isNotBlank() }, file)
    }
    // Every rate, delta and interaction row of both contracts' sections (R-354).
    for (header in rateTables) {
      val rows = rowsOf(summary, header)
      assertTrue(rows.size >= 4, "$header: $rows")
      for (row in rows) assertContains(row, "(incomplete)")
    }
    val completion = rowsOf(arms, armTables[0])
    val deltas = rowsOf(arms, armTables[1])
    assertEquals(2 * 8, completion.size, completion.joinToString("\n"))
    assertEquals(8, deltas.size, deltas.joinToString("\n"))
    for (row in completion + deltas) assertContains(row, "(incomplete)")
    // The four shares of each arm × model mechanism row.
    val mechanism = rowsOf(arms, mechanismTable)
    assertEquals(2 * 2, mechanism.size, mechanism.joinToString("\n"))
    for (row in mechanism) assertEquals(4, row.split("(incomplete)").size - 1, row)
  }

  @Test
  fun anOrdinaryIncompleteCampaignCarriesNoReplayLabelOrMark() {
    val store =
      writeCampaign(
        reportRoot,
        replayPlan,
        manifest = replayManifest(mode = null),
        outcome = ::incompleteOutcome,
      )

    val (summary, arms) = reports(store)

    assertEquals("# Campaign summary", summary.lines().first())
    assertEquals("# Arms", arms.lines().first())
    for (text in listOf(summary, arms)) {
      assertFalse(EXPLORATORY_LABEL in text)
      assertFalse("Incomplete:" in text)
      assertFalse("(incomplete)" in text)
    }
    assertContains(summary, "- frozen commit: none (development benchmark)")
  }
}
