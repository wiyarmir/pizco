package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.OutputTokenLimit
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.live.AttemptRecord
import es.wiyarmir.pizco.evaluation.live.AttemptStatus
import es.wiyarmir.pizco.evaluation.live.BudgetRecord
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.FOOTPRINT_LABEL
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.evaluation.live.UNCAPPED_LABEL
import es.wiyarmir.pizco.evaluation.live.testAttempt
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/** What one plan entry of a synthetic campaign leaves on disk. */
internal sealed interface Planned {
  data class Done(val record: AttemptRecord) : Planned

  /** Started and never completed: an unfinished `<stem>.started.json`. */
  data object Unfinished : Planned

  data object NeverStarted : Planned
}

/** A record for [entry] through the shared `testAttempt` builder. */
internal fun recordFor(
  entry: PlanEntry,
  status: AttemptStatus? = AttemptStatus.PASSED,
  disposition: Disposition = Disposition.MODEL_OUTCOME,
): AttemptRecord =
  testAttempt(
    taskId = entry.taskId,
    attemptIndex = entry.repeat - 1,
    status = if (disposition == Disposition.MODEL_OUTCOME) status else null,
    disposition = disposition,
  )

/** Writes [plan] under [root] through the store, each entry as [outcome] says. */
internal fun writeCampaign(
  root: Path,
  plan: List<PlanEntry>,
  corpusHash: String = "hash",
  corpusVersion: String = "corpus-v1",
  outcome: (PlanEntry) -> Planned,
): CampaignStore {
  val store = CampaignStore(root)
  store.create(syntheticManifest(plan, corpusHash, corpusVersion))
  for (entry in plan) {
    when (val planned = outcome(entry)) {
      is Planned.Done -> store.begin(entry, entry.ordinal).complete(planned.record)
      Planned.Unfinished -> store.begin(entry, entry.ordinal).close()
      Planned.NeverStarted -> Unit
    }
  }
  return store
}

/**
 * Two tasks of two families, one repeat, sixteen entries:
 * - `a` (everyday): candidate passed, passed, failed, human review over [ALL_CELLS]; reference all
 *   passed.
 * - `b` (challenge): candidate passed, infrastructure failure, unfinished, failed; reference
 *   passed, passed, failed, never started.
 *
 * So 13 executed of 16 planned, 9 passed, 3 failed, 1 human review, 1 infrastructure failure, 2
 * unrun and 1 interrupted execution.
 */
internal object TwoTaskCampaign {
  val tasks: Map<String, Scenario> =
    mapOf(
      "a" to scenario("a", family = "fa", category = TaskCategory.straightforward),
      "b" to scenario("b", family = "fb", category = TaskCategory.missing_recipe),
    )

  val plan: List<PlanEntry> = CampaignPlan.build(listOf("a", "b"), 1, 1)

  private val p = AttemptStatus.PASSED
  private val f = AttemptStatus.FAILED

  fun outcome(entry: PlanEntry): Planned {
    val i = ALL_CELLS.indexOf(entry.cell)
    fun done(status: AttemptStatus) = Planned.Done(recordFor(entry, status))
    return when (entry.taskId to entry.model) {
      "a" to ModelRole.candidate -> done(listOf(p, p, f, AttemptStatus.HUMAN_REVIEW)[i])
      "a" to ModelRole.reference -> done(p)
      "b" to ModelRole.candidate ->
        listOf(
          done(p),
          Planned.Done(recordFor(entry, disposition = Disposition.INFRASTRUCTURE_FAILURE)),
          Planned.Unfinished,
          done(f),
        )[i]
      else -> listOf(done(p), done(p), done(f), Planned.NeverStarted)[i]
    }
  }

  fun write(root: Path): CampaignStore = writeCampaign(root, plan, outcome = ::outcome)
}

class CampaignReportTest {
  @TempDir lateinit var root: Path

  private fun summary(store: CampaignStore = TwoTaskCampaign.write(root)): String =
    CampaignReport.summaryMarkdown(
      store.manifest(),
      store.attempts(),
      CampaignStats.observations(store, TwoTaskCampaign.tasks),
      store.progress(),
    )

  private fun rows(markdown: String, startingWith: String): List<String> =
    markdown.lines().filter { it.startsWith(startingWith) }

  @Test
  fun summaryReportsTheKnownCountsFromASyntheticCampaign() {
    val markdown = summary()

    val overall = rows(markdown, "| overall |").single()
    assertTrue(
      overall.startsWith("| overall | 0.692 | 9 | 3 | 1 | 13/16 | 1 | 0 | 0 | 2 | 1 | "),
      overall,
    )
    val everyday = rows(markdown, "| stratum everyday |").single()
    assertTrue(everyday.startsWith("| stratum everyday | 0.750 | 6 | 1 | 1 | 8/8 |"), everyday)
    val challenge = rows(markdown, "| category missing_recipe |").single()
    assertTrue(
      challenge.startsWith(
        "| category missing_recipe | 0.600 | 3 | 2 | 0 | 5/8 | 1 | 0 | 0 | 2 | 1 |"
      ),
      challenge,
    )
    val sdConstrained = rows(markdown, "| candidate / state_dependent / constrained |")
    assertTrue(
      sdConstrained
        .first()
        .startsWith(
          "| candidate / state_dependent / constrained | 0.000 | 0 | 1 | 0 | 1/2 | 0 | 0 | 0 | 1 | 1 |"
        ),
      sdConstrained.first(),
    )
    val allConstrained = rows(markdown, "| candidate / all / constrained |").first()
    assertTrue(
      allConstrained.startsWith(
        "| candidate / all / constrained | 1.000 | 2 | 0 | 0 | 2/2 | 0 | 0 | 0 | 0 | 0 |"
      ),
      allConstrained,
    )
    assertContains(markdown, "interrupted executions: 1")
    assertContains(markdown, "- b r1 candidate-state_dependent-constrained: 1")
    assertContains(
      markdown,
      "completion state: incomplete: 14 of 16 plan entries have a final record, " +
        "1 interrupted, 1 never started",
    )
    assertContains(markdown, "| model switch cost | ${CampaignReport.MODEL_SWITCH_COST} |")
    assertEquals("not applicable: both engines resident", CampaignReport.MODEL_SWITCH_COST)

    // Model effect at all/constrained: task a and b both pass for both models, 2 pairs, delta 0.
    val modelEffect = rows(markdown, "| all / constrained | candidate − reference |").single()
    assertTrue(
      modelEffect.startsWith("| all / constrained | candidate − reference | 2 | 0 | +0.000 |"),
      modelEffect,
    )
    // Candidate interaction: only task a's block is complete: (0 − 1) − (0 − 1) = 0.
    val interaction = rows(markdown, "| candidate | 1 | 1 |").single()
    assertTrue(
      interaction.startsWith("| candidate | 1 | 1 | 0.000 | 1.000 | 0.000 | 1.000 | +0.000 |"),
      interaction,
    )
  }

  @Test
  fun budgetsLinePrintsAllFive() {
    val store = TwoTaskCampaign.write(root)
    fun budgetsLine(budgets: BudgetRecord): String =
      rows(
          CampaignReport.summaryMarkdown(
            store.manifest().copy(budgets = budgets),
            store.attempts(),
            CampaignStats.observations(store, TwoTaskCampaign.tasks),
            store.progress(),
          ),
          "- budgets:",
        )
        .single()

    assertEquals(
      "- budgets: maxTurns 13, maxToolCalls 12, wallDeadlineMillis 90000, maxRepairs 1, " +
        "maxOutputTokens $UNCAPPED_LABEL",
      budgetsLine(BudgetRecord(13, 12, 90000, 1, OutputTokenLimit.Uncapped)),
    )
    assertEquals(
      "- budgets: maxTurns 8, maxToolCalls 12, wallDeadlineMillis 60000, maxRepairs not recorded, " +
        "maxOutputTokens not recorded",
      budgetsLine(store.manifest().budgets),
      "a legacy manifest prints its missing budgets as not recorded, never as the defaults",
    )
  }

  @Test
  fun adapterCodeTableCountsPerModelAndCell() {
    val deadlined = Cell(Tools.all, LlamaMode.CONSTRAINED)
    val store =
      writeCampaign(root, TwoTaskCampaign.plan) { entry ->
        val record = recordFor(entry, status = AttemptStatus.FAILED)
        Planned.Done(
          if (entry.model == ModelRole.candidate && entry.cell == deadlined) {
            record.copy(adapterFailureCode = "llama_deadline")
          } else record
        )
      }
    val markdown = summary(store)

    assertContains(markdown, "## Adapter failure codes")
    assertEquals(
      listOf("| candidate | all / constrained | llama_deadline | 2 |"),
      rows(markdown, "| candidate | all / constrained |"),
    )
    assertEquals(
      listOf("| reference | all / constrained | none | 0 |"),
      rows(markdown, "| reference | all / constrained |"),
    )
    val table =
      markdown.substringAfter("## Adapter failure codes").substringBefore("\n## ").lines().filter {
        it.startsWith("| ") && !it.startsWith("| model |")
      }
    assertEquals(
      8,
      table.size,
      "one row per model × cell, as each cell has at most one code here: $table",
    )
  }

  @Test
  fun everyRateLineCarriesAFamilyBootstrapLabel() {
    val markdown = summary()
    val tables = markdown.split("\n\n").filter { it.lines().first().contains("| 95% interval |") }
    val rows = tables.flatMap { it.lines().drop(2) }.filter { it.startsWith("| ") }
    // 1 overall + 2 strata + 2 categories + 8 model×cell rates, 4 + 4 + 4 deltas, 2 interactions.
    assertEquals(27, rows.size, rows.joinToString("\n"))
    for (row in rows) {
      val interval = row.trimEnd('|', ' ').substringAfterLast("| ")
      val labelled =
        Regex(
            """95% family bootstrap \[-?\d\.\d{3}, -?\d\.\d{3}], \d+ families, \d+ tasks, \d+ undefined draws"""
          )
          .matches(interval) || Regex("""interval unavailable \(.+\)""").matches(interval)
      assertTrue(labelled, row)
    }
    assertTrue(rows.any { "95% family bootstrap" in it && "2 families, 2 tasks" in it })
  }

  @Test
  fun footprintRowUsesTheExactLabel() {
    val store =
      writeCampaign(root, TwoTaskCampaign.plan) { entry ->
        val record = recordFor(entry)
        Planned.Done(
          record.copy(
            measures =
              record.measures.copy(
                footprintMaxBytes =
                  if (entry.model == ModelRole.candidate) 500L + entry.ordinal else null
              )
          )
        )
      }
    val markdown = summary(store)
    val resources = rows(markdown, "| candidate | all | constrained |").last()
    val expected =
      store
        .attempts()
        .filter {
          it.entry.model == ModelRole.candidate &&
            it.entry.cell == Cell(Tools.all, LlamaMode.CONSTRAINED)
        }
        .maxOf { it.record.measures.footprintMaxBytes!! }
    assertTrue(resources.endsWith("| $expected | $FOOTPRINT_LABEL |"), resources)
    val reference = rows(markdown, "| reference | all | constrained |").last()
    assertTrue(reference.endsWith("| unavailable | $FOOTPRINT_LABEL |"), reference)
  }
}
