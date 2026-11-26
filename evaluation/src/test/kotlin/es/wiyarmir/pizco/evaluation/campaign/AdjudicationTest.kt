package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.ReportJson
import es.wiyarmir.pizco.evaluation.live.AttemptStatus
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.isRegularFile
import kotlin.io.path.readBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class AdjudicationTest {
  @TempDir lateinit var root: Path

  private val tasks = TwoTaskCampaign.tasks
  private val plan = TwoTaskCampaign.plan

  private val allC = Cell(Tools.all, LlamaMode.CONSTRAINED)
  private val allU = Cell(Tools.all, LlamaMode.UNCONSTRAINED)
  private val sdC = Cell(Tools.state_dependent, LlamaMode.CONSTRAINED)
  private val sdU = Cell(Tools.state_dependent, LlamaMode.UNCONSTRAINED)

  /** Every candidate attempt goes to human review; the reference passes `a` and fails `b`. */
  private fun write(): CampaignStore {
    val store =
      writeCampaign(root, plan) { entry ->
        val status =
          when {
            entry.model == ModelRole.candidate -> AttemptStatus.HUMAN_REVIEW
            entry.taskId == "a" -> AttemptStatus.PASSED
            else -> AttemptStatus.FAILED
          }
        Planned.Done(recordFor(entry, status))
      }
    Packets.write(root, store.attempts(), tasks, 1)
    return store
  }

  /** Candidate decisions by (task, cell); a missing one stays undecided. */
  private val chosen =
    mapOf(
      ("a" to allC) to "success",
      ("b" to allC) to "failure",
      ("a" to allU) to "indeterminate",
      ("b" to allU) to "success",
      ("a" to sdU) to "success",
      ("b" to sdU) to "success",
    )

  /**
   * Writes the [chosen] decisions, each by [adjudicator] of its task (null: the maintainer) and
   * confirmed by [confirmedBy] of its task (null: unconfirmed).
   */
  private fun decide(
    confirmedBy: (taskId: String) -> String? = { null },
    adjudicator: (taskId: String) -> String? = { null },
  ): List<AdjudicationDecision> {
    val dir = Files.createDirectories(root.resolve("adjudication"))
    for ((case, mapped) in Packets.mapping(root)) {
      val cell = Cell(mapped.tools, LlamaMode.entries.single { it.label == mapped.grammar })
      val decision = chosen[mapped.taskId to cell] ?: continue
      dir
        .resolve("$case.json")
        .writeText(
          ReportJson.encodeToString(
            AdjudicationDecision.serializer(),
            AdjudicationDecision(
              case,
              decision,
              "judged from the final state",
              adjudicator(mapped.taskId),
              confirmedBy(mapped.taskId),
            ),
          )
        )
    }
    return Adjudication.load(dir)
  }

  private fun secondary(store: CampaignStore, decisions: List<AdjudicationDecision>): String =
    Adjudication.secondaryMarkdown(
      store.manifest(),
      store.attempts(),
      tasks,
      Packets.mapping(root),
      decisions,
    )

  @Test
  fun secondaryCountsSuccessFailureAndIndeterminatePerCell() {
    val store = write()
    val decisions = decide()
    assertEquals(6, decisions.size)

    val markdown = secondary(store, decisions)

    val expected =
      listOf(
        "| candidate / all / constrained | 1 | 1 | 0 | 0 | 2 | 0.500 |",
        "| candidate / all / unconstrained | 1 | 0 | 1 | 0 | 2 | 0.500 |",
        "| candidate / state_dependent / constrained | 0 | 0 | 2 | 2 | 2 | 0.000 |",
        "| candidate / state_dependent / unconstrained | 2 | 0 | 0 | 0 | 2 | 1.000 |",
        "| reference / all / constrained | 1 | 1 | 0 | 0 | 2 | 0.500 |",
        "| overall | 8 | 5 | 3 | 2 | 16 | 0.500 |",
        "| stratum everyday | 6 | 0 | 2 | 1 | 8 | 0.750 |",
        "| category missing_recipe | 2 | 5 | 1 | 1 | 8 | 0.250 |",
      )
    for (row in expected) assertContains(markdown.lines(), row)
  }

  @Test
  fun secondaryNamesNoAdjudicatorAndPointsAtTheReadme() {
    val markdown = secondary(write(), decide())

    val intro = markdown.lines().first { it.startsWith("Human-review attempts") }
    assertContains(intro, "adjudication/README.md")
    assertTrue("maintainer" !in intro, intro)
  }

  @Test
  fun modelDecisionsMakeTheReportProvisionalAndCountEachAdjudicator() {
    val store = write()
    val decisions =
      decide(adjudicator = { taskId -> if (taskId == "a") "codex-cli 0.166.0" else null })
    assertEquals(3, decisions.count { it.adjudicator == "codex-cli 0.166.0" })

    val lines = secondary(store, decisions).lines()

    assertEquals("# Secondary results (provisional, model-adjudicated)", lines.first())
    assertContains(
      lines,
      "**Provisional, model-adjudicated results, pending the maintainer's confirmation.** " +
        "Decisions by adjudicator: codex-cli 0.166.0 3, maintainer 3.",
    )
    assertEquals(
      "adjudicated completion rate (provisional, model-adjudicated; primary automatic outcomes " +
        "unchanged)",
      Adjudication.PROVISIONAL_RATE_LABEL,
    )
    assertContains(
      lines,
      "| scope | success | failure | still indeterminate | of which undecided | executed | " +
        "${Adjudication.PROVISIONAL_RATE_LABEL} |",
    )
    // The counts are the same decisions whoever made them.
    assertContains(lines, "| overall | 8 | 5 | 3 | 2 | 16 | 0.500 |")
  }

  @Test
  fun confirmedModelDecisionsAreLabelledConfirmedInTheMaintainersStead() {
    val store = write()
    val codexForA = { taskId: String -> if (taskId == "a") "codex-cli 0.166.0" else null }
    val decisions = decide(confirmedBy = codexForA, adjudicator = codexForA)
    assertEquals(3, decisions.count { it.confirmedBy == "codex-cli 0.166.0" })

    val markdown = secondary(store, decisions)
    val lines = markdown.lines()

    assertEquals(
      "# Secondary results (model-adjudicated, confirmed in the maintainer's stead)",
      lines.first(),
    )
    assertContains(
      lines,
      "**Model-adjudicated results, confirmed in the maintainer's stead: the maintainer " +
        "delegated confirmation of the model decisions.** Decisions by adjudicator: " +
        "codex-cli 0.166.0 3, maintainer 3. Decisions by confirmer: codex-cli 0.166.0 3, " +
        "maintainer 3.",
    )
    assertEquals(
      "adjudicated completion rate (model-adjudicated, confirmed in the maintainer's stead; " +
        "primary automatic outcomes unchanged)",
      Adjudication.CONFIRMED_RATE_LABEL,
    )
    assertContains(
      lines,
      "| scope | success | failure | still indeterminate | of which undecided | executed | " +
        "${Adjudication.CONFIRMED_RATE_LABEL} |",
    )
    assertTrue("provisional" !in markdown.lowercase(), markdown)
    assertContains(lines, "| overall | 8 | 5 | 3 | 2 | 16 | 0.500 |")
  }

  @Test
  fun anUnconfirmedModelDecisionKeepsTheReportProvisional() {
    val store = write()
    // Both tasks are codex's; only a's decisions are confirmed.
    val decisions =
      decide(
        confirmedBy = { taskId -> if (taskId == "a") "codex-cli 0.166.0" else null },
        adjudicator = { "codex-cli 0.166.0" },
      )

    val markdown = secondary(store, decisions)
    val lines = markdown.lines()

    assertEquals("# Secondary results (provisional, model-adjudicated)", lines.first())
    assertContains(
      lines,
      "**Provisional, model-adjudicated results, pending the maintainer's confirmation.** " +
        "Decisions by adjudicator: codex-cli 0.166.0 6.",
    )
    assertContains(
      lines,
      "| scope | success | failure | still indeterminate | of which undecided | executed | " +
        "${Adjudication.PROVISIONAL_RATE_LABEL} |",
    )
    assertTrue("stead" !in markdown, markdown)
  }

  @Test
  fun maintainerDecisionsAloneAreNotProvisional() {
    val store = write()
    val decisions = decide()
    assertTrue(decisions.all { it.adjudicator == null })

    val markdown = secondary(store, decisions)

    assertEquals("# Secondary results", markdown.lines().first())
    assertTrue("provisional" !in markdown.lowercase(), markdown)
    assertTrue("stead" !in markdown, markdown)
    assertContains(
      markdown.lines(),
      "| scope | success | failure | still indeterminate | of which undecided | executed | " +
        "${Adjudication.RATE_LABEL} |",
    )
  }

  @Test
  fun anAbsentAdjudicatorLoadsAsTheMaintainers() {
    val dir = Files.createDirectories(root.resolve("adjudication"))
    dir
      .resolve("case-0001.json")
      .writeText("""{"caseId":"case-0001","decision":"failure","reason":"r"}""")
    dir
      .resolve("case-0002.json")
      .writeText(
        """{"caseId":"case-0002","decision":"success","reason":"r","adjudicator":"codex-cli 0.166.0"}"""
      )

    assertEquals(listOf(null, "codex-cli 0.166.0"), Adjudication.load(dir).map { it.adjudicator })
    assertEquals(listOf(null, null), Adjudication.load(dir).map { it.confirmedBy })
  }

  @Test
  fun aConfirmerLoadsFromTheDecisionFile() {
    val dir = Files.createDirectories(root.resolve("adjudication"))
    dir
      .resolve("case-0001.json")
      .writeText(
        """{"caseId":"case-0001","decision":"failure","reason":"r",""" +
          """"adjudicator":"codex-cli 0.166.0","confirmedBy":"codex-cli 0.166.0"}"""
      )

    assertEquals(listOf("codex-cli 0.166.0"), Adjudication.load(dir).map { it.confirmedBy })
  }

  @Test
  fun secondaryRateIsLabelledAdjudicated() {
    val store = write()
    val markdown = secondary(store, decide())

    assertEquals(
      "adjudicated completion rate (primary automatic outcomes unchanged)",
      Adjudication.RATE_LABEL,
    )
    assertContains(
      markdown,
      "| scope | success | failure | still indeterminate | of which undecided | executed | " +
        "adjudicated completion rate (primary automatic outcomes unchanged) |",
    )
    val headings = markdown.lines().filter { it.startsWith("## ") }
    assertTrue(headings.isNotEmpty())
    assertTrue(headings.all { it.startsWith("## Adjudicated") }, headings.toString())
    // Candidate both succeed under state_dependent/unconstrained; the reference passes a, fails b.
    assertContains(
      markdown.lines(),
      "| state_dependent / unconstrained | candidate − reference | 2 | 0 | +0.500 |",
    )
    // The primary rate of the same cell would read 0: every candidate attempt is human review.
    assertTrue(
      markdown.lines().none {
        it.startsWith("| state_dependent / unconstrained |") && "-0.500" in it
      }
    )
  }

  @Test
  fun primaryRecordsAreUntouchedByAdjudication() {
    val store = write()
    fun digest(): Map<Path, String> =
      Files.walk(root.resolve("attempts")).use { paths ->
        paths
          .filter { it.isRegularFile() }
          .toList()
          .associateWith {
            MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString("") { b ->
              "%02x".format(b)
            }
          }
      }
    val before = digest()

    secondary(store, decide())

    assertEquals(before, digest())
    assertEquals(
      8,
      CampaignStore(root).attempts().count { it.record.status == AttemptStatus.HUMAN_REVIEW },
    )
  }

  @Test
  fun adjudicatedDeltasCountPairsWithBothArmsUnrunAsIncomplete() {
    // `a` ran everywhere and passed; nothing of `b` ever started.
    val store =
      writeCampaign(root, plan) { entry ->
        if (entry.taskId == "a") Planned.Done(recordFor(entry, AttemptStatus.PASSED))
        else Planned.NeverStarted
      }

    val markdown =
      Adjudication.secondaryMarkdown(
        store.manifest(),
        store.attempts(),
        tasks,
        emptyMap(),
        emptyList(),
      )

    val lines = markdown.lines()
    assertContains(lines, "| all / constrained | candidate − reference | 1 | 1 | +0.000 |")
    assertContains(lines, "| candidate / constrained | state_dependent − all | 1 | 1 | +0.000 |")
    assertContains(
      lines,
      "| reference / all | constrained − unconstrained | 1 | 1 | +0.000 |",
    )
  }

  @Test
  fun anUnknownDecisionValueIsRefused() {
    val dir = Files.createDirectories(root.resolve("adjudication"))
    dir
      .resolve("case-0001.json")
      .writeText("""{"caseId":"case-0001","decision":"maybe","reason":"unsure"}""")

    val error = assertFailsWith<IllegalArgumentException> { Adjudication.load(dir) }
    assertContains(error.message.orEmpty(), "maybe")
  }
}
