package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.OutputTokenLimit
import es.wiyarmir.pizco.evaluation.ReportJson
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.corpus.CorpusFiles
import es.wiyarmir.pizco.evaluation.live.AttemptRecord
import es.wiyarmir.pizco.evaluation.live.AttemptStatus
import es.wiyarmir.pizco.evaluation.live.BudgetRecord
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.FOOTPRINT_LABEL
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.evaluation.live.UNCAPPED_LABEL
import es.wiyarmir.pizco.evaluation.live.testAttempt
import es.wiyarmir.pizco.examples.dinner.SearchContracts
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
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

/** Writes [plan] under [manifest] in [root] through the store, each entry as [outcome] says. */
internal fun writeCampaign(
  root: Path,
  plan: List<PlanEntry>,
  corpusHash: String = "hash",
  corpusVersion: String = "corpus-v1",
  manifest: CampaignManifest = syntheticManifest(plan, corpusHash, corpusVersion),
  outcome: (PlanEntry) -> Planned,
): CampaignStore {
  val store = CampaignStore(root)
  store.create(manifest)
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

  /** The completion-rate table, without the sibling resolution table that shares its scopes. */
  private fun rateTable(markdown: String): String =
    markdown.substringAfter("## Completion rates").substringBefore("### Resolution")

  /** The table under [heading], header and separator rows dropped. */
  private fun tableUnder(markdown: String, heading: String): List<String> =
    markdown
      .substringAfter("$heading\n")
      .substringBefore("\n#")
      .lines()
      .filter { it.startsWith("| ") }
      .drop(1)

  @Test
  fun summaryReportsTheKnownCountsFromASyntheticCampaign() {
    val markdown = summary()
    val rates = rateTable(markdown)

    val overall = rows(rates, "| overall |").single()
    assertTrue(
      overall.startsWith("| overall | 0.692 | 9 | 3 | 1 | 13/16 | 1 | 0 | 0 | 2 | 1 | "),
      overall,
    )
    val everyday = rows(rates, "| stratum everyday |").single()
    assertTrue(everyday.startsWith("| stratum everyday | 0.750 | 6 | 1 | 1 | 8/8 |"), everyday)
    val challenge = rows(rates, "| category missing_recipe |").single()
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

  @Test
  fun summaryPrintsCompleteFlagAndUnresolvedCountsBesideEveryRate() {
    val markdown = summary()
    val lines = markdown.lines()

    // The SUMMARY.md lines this campaign printed before the completeness rule: only lines are
    // added.
    val before =
      listOf(
        "completion state: incomplete: 14 of 16 plan entries have a final record, 1 interrupted, 1 never started",
        "| scope | completion rate | passed | failed | human review | executed/planned | infrastructure | harness defect | unsupported | unrun | interrupted executions | 95% interval |",
        "|---|---|---|---|---|---|---|---|---|---|---|---|",
        "| overall | 0.692 | 9 | 3 | 1 | 13/16 | 1 | 0 | 0 | 2 | 1 | 95% family bootstrap [0.600, 0.750], 2 families, 2 tasks, 0 undefined draws |",
        "| stratum everyday | 0.750 | 6 | 1 | 1 | 8/8 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |",
        "| stratum challenge | 0.600 | 3 | 2 | 0 | 5/8 | 1 | 0 | 0 | 2 | 1 | interval unavailable (fewer than 2 families with observations) |",
        "| category straightforward | 0.750 | 6 | 1 | 1 | 8/8 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |",
        "| category missing_recipe | 0.600 | 3 | 2 | 0 | 5/8 | 1 | 0 | 0 | 2 | 1 | interval unavailable (fewer than 2 families with observations) |",
        "| candidate / all / constrained | 1.000 | 2 | 0 | 0 | 2/2 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [1.000, 1.000], 2 families, 2 tasks, 0 undefined draws |",
        "| candidate / all / unconstrained | 1.000 | 1 | 0 | 0 | 1/2 | 1 | 0 | 0 | 0 | 0 | 95% family bootstrap [1.000, 1.000], 2 families, 2 tasks, 484 undefined draws |",
        "| candidate / state_dependent / constrained | 0.000 | 0 | 1 | 0 | 1/2 | 0 | 0 | 0 | 1 | 1 | interval unavailable (fewer than 2 families with observations) |",
        "| candidate / state_dependent / unconstrained | 0.000 | 0 | 1 | 1 | 2/2 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 2 families, 2 tasks, 0 undefined draws |",
        "| reference / all / constrained | 1.000 | 2 | 0 | 0 | 2/2 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [1.000, 1.000], 2 families, 2 tasks, 0 undefined draws |",
        "| reference / all / unconstrained | 1.000 | 2 | 0 | 0 | 2/2 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [1.000, 1.000], 2 families, 2 tasks, 0 undefined draws |",
        "| reference / state_dependent / constrained | 0.500 | 1 | 1 | 0 | 2/2 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 1.000], 2 families, 2 tasks, 0 undefined draws |",
        "| reference / state_dependent / unconstrained | 1.000 | 1 | 0 | 0 | 1/2 | 0 | 0 | 0 | 1 | 0 | interval unavailable (fewer than 2 families with observations) |",
      )
    for (line in before) assertContains(lines, line)
    assertEquals(
      before.drop(1),
      rateTable(markdown).lines().filter { it.startsWith("|") },
      "the rate table is unchanged, row for row",
    )
    assertEquals(
      listOf(before.first(), "complete: no"),
      lines.dropWhile { !it.startsWith("completion state:") }.take(2),
    )

    val resolution = tableUnder(markdown, "### Resolution")
    assertEquals(
      listOf(
        "| overall | 13/16 | 1 | 0 | 0 | 1 | 1 |",
        "| stratum everyday | 8/8 | 0 | 0 | 0 | 0 | 0 |",
        "| stratum challenge | 5/8 | 1 | 0 | 0 | 1 | 1 |",
        "| category straightforward | 8/8 | 0 | 0 | 0 | 0 | 0 |",
        "| category missing_recipe | 5/8 | 1 | 0 | 0 | 1 | 1 |",
        "| candidate / all / constrained | 2/2 | 0 | 0 | 0 | 0 | 0 |",
        "| candidate / all / unconstrained | 1/2 | 1 | 0 | 0 | 0 | 0 |",
        "| candidate / state_dependent / constrained | 1/2 | 0 | 0 | 0 | 1 | 0 |",
        "| candidate / state_dependent / unconstrained | 2/2 | 0 | 0 | 0 | 0 | 0 |",
        "| reference / all / constrained | 2/2 | 0 | 0 | 0 | 0 | 0 |",
        "| reference / all / unconstrained | 2/2 | 0 | 0 | 0 | 0 | 0 |",
        "| reference / state_dependent / constrained | 2/2 | 0 | 0 | 0 | 0 | 0 |",
        "| reference / state_dependent / unconstrained | 1/2 | 0 | 0 | 0 | 0 | 1 |",
      ),
      resolution,
      "task b's candidate infrastructure failure and interruption, row by row",
    )
    assertEquals(
      before.drop(3).map { it.substringBefore(" | ") },
      resolution.map { it.substringBefore(" | ") },
      "the same scope rows as the rate table, in its order",
    )
    assertTrue(
      markdown.contains(before.last() + "\n\n### Resolution\n"),
      "directly under the rate table",
    )
  }

  @Test
  fun aCampaignWithEveryEntryResolvedPrintsCompleteYes() {
    val store = writeCampaign(root, TwoTaskCampaign.plan) { Planned.Done(recordFor(it)) }
    assertContains(summary(store).lines(), "complete: yes")
  }

  @Test
  fun summaryListsEveryRetry() {
    val store = TwoTaskCampaign.write(root)
    val plan = TwoTaskCampaign.plan
    val infra = Disposition.INFRASTRUCTURE_FAILURE
    // b's candidate all / unconstrained failed on infrastructure; both retries fail the same way.
    val exhausted = plan.single {
      it.taskId == "b" && it.model == ModelRole.candidate && it.cell == ALL_CELLS[1]
    }
    repeat(2) {
      store.retireForRetry(exhausted)
      store
        .begin(exhausted, 100 + it)
        .complete(recordFor(exhausted, disposition = infra), store.priorRetries(exhausted))
    }
    // b's never-started reference entry fails on infrastructure, then its retry passes.
    val recovered = plan.single {
      it.taskId == "b" && it.model == ModelRole.reference && it.cell == ALL_CELLS[3]
    }
    store.begin(recovered, 200).complete(recordFor(recovered, disposition = infra))
    store.retireForRetry(recovered)
    store.begin(recovered, 201).complete(recordFor(recovered), store.priorRetries(recovered))

    val obs = CampaignStats.observations(store, TwoTaskCampaign.tasks)
    assertEquals(
      mapOf(exhausted to 2, recovered to 1),
      plan.zip(obs).filter { it.second.retries > 0 }.associate { it.first to it.second.retries },
    )
    val markdown = summary(store)
    val retries = markdown.substringAfter("## Retries\n").lines().filter { it.isNotBlank() }
    val listed =
      mapOf(
        exhausted to
          "- b r1 candidate-all-unconstrained: retry-1, retry-2 → infrastructure failure",
        recovered to "- b r1 reference-state_dependent-unconstrained: retry-1 → model outcome",
      )
    assertEquals(
      listOf("retries: 3") + listed.entries.sortedBy { it.key.ordinal }.map { it.value },
      retries,
      "every retried entry, in plan order",
    )
    assertEquals(
      listOf("| reference / state_dependent / unconstrained | 2/2 | 0 | 0 | 0 | 0 | 0 |"),
      rows(
        markdown.substringAfter("### Resolution"),
        "| reference / state_dependent / unconstrained |",
      ),
      "a retry that passed resolves its entry",
    )
  }

  private fun unresolvedEntries(markdown: String): List<String> =
    markdown.substringAfter("### Unresolved entries\n").substringBefore("\n#").lines().filter {
      it.isNotBlank()
    }

  @Test
  fun summaryListsEveryUnresolvedEntryWithItsCauseAndRetries() {
    val plan = TwoTaskCampaign.plan
    val infra = Disposition.INFRASTRUCTURE_FAILURE
    val causes =
      mapOf(
        plan[1] to Planned.Done(recordFor(plan[1], disposition = infra)),
        plan[2] to Planned.Done(recordFor(plan[2], disposition = Disposition.HARNESS_DEFECT)),
        plan[3] to
          Planned.Done(recordFor(plan[3], disposition = Disposition.UNSUPPORTED_CAPABILITY)),
        plan[4] to Planned.Unfinished,
        plan[5] to Planned.NeverStarted,
      )
    val store = writeCampaign(root, plan) { causes[it] ?: Planned.Done(recordFor(it)) }
    // The infrastructure failure was retried once and failed the same way.
    store.retireForRetry(plan[1])
    store
      .begin(plan[1], 100)
      .complete(recordFor(plan[1], disposition = infra), store.priorRetries(plan[1]))

    val markdown = summary(store)

    fun line(e: PlanEntry, cause: String, retries: Int) =
      "- ${e.taskId} r${e.repeat} ${e.fileStem()}: $cause, retries $retries"
    assertEquals(
      listOf(
        line(plan[1], "infrastructure_failure", 1),
        line(plan[2], "harness_defect", 0),
        line(plan[3], "unsupported_capability", 0),
        line(plan[4], "interrupted", 0),
        line(plan[5], "unrun", 0),
      ),
      unresolvedEntries(markdown),
      "one line per unresolved entry, in plan order",
    )
    assertContains(markdown, "### Unresolved entries")
    assertTrue(
      markdown
        .substringAfter("### Resolution\n")
        .substringBefore("### Unresolved entries")
        .lines()
        .none { it.startsWith("#") },
      "directly after the Resolution table",
    )
    assertContains(
      markdown,
      "- ${plan[1].taskId} r1 ${plan[1].fileStem()}: retry-1 → infrastructure failure",
    )
  }

  @Test
  fun aCompleteCampaignListsNoUnresolvedEntry() {
    val store = writeCampaign(root, TwoTaskCampaign.plan) { Planned.Done(recordFor(it)) }
    assertEquals(listOf("none"), unresolvedEntries(summary(store)))
  }

  @Test
  fun aLegacyRecordWithoutContractGroupsAsA0WithIdentitiesNotRecorded() {
    // The committed development benchmark is such a record: no contract anywhere.
    val reports = Paths.get(System.getProperty("reports.dir") ?: "reports")
    val legacy =
      ReportJson.decodeFromString(
        CampaignManifest.serializer(),
        reports.resolve("2026-11-25-development-benchmark-eval-1/campaign.json").readText(),
      )
    assertNull(legacy.contracts)
    assertNull(legacy.instructionsHash)
    assertTrue(legacy.plan.all { it.contract == null })

    // The synthetic campaign is written the same way.
    val store = TwoTaskCampaign.write(root)
    assertNull(store.manifest().contracts)
    assertTrue(store.manifest().plan.all { it.contract == null })
    val obs = CampaignStats.observations(store, TwoTaskCampaign.tasks)
    assertEquals(setOf("A0"), obs.map { it.contract }.toSet())

    val markdown = summary(store)
    val lines = markdown.lines()
    assertContains(lines, "- instructions: not recorded")
    assertContains(lines, "- contract A0: identities not recorded")
    assertEquals(1, lines.count { it.startsWith("- contract ") })
    assertFalse("## Contract" in markdown, "one contract: no per-contract sections")
    assertContains(markdown, "## Completion rates")
  }

  private val twoContracts = listOf("A0", "B")

  /** Tasks `a` and `b`, contracts A0 and B: A0 passes everything, B fails everything. */
  private fun twoContractStore(): CampaignStore {
    val plan = CampaignPlan.build(listOf("a", "b"), 1, 1, contracts = twoContracts)
    val manifest =
      syntheticManifest(plan)
        .copy(
          instructionsHash = ContractIdentities.instructionsHash(),
          contracts = twoContracts.map { ContractIdentities.of(SearchContracts.byId(it)!!) },
        )
    val store = CampaignStore(root).also { it.create(manifest) }
    for (entry in plan) {
      val status = if (entry.contract == "A0") AttemptStatus.PASSED else AttemptStatus.FAILED
      store.begin(entry, entry.ordinal).complete(recordFor(entry, status))
    }
    return store
  }

  @Test
  fun aMultiContractSummaryReportsEachContractSeparately() {
    val store = twoContractStore()
    val manifest = store.manifest()
    val markdown = summary(store)
    val lines = markdown.lines()

    assertContains(lines, "- instructions: ${ContractIdentities.instructionsHash()}")
    for (record in manifest.contracts!!) {
      val line = lines.single { it.startsWith("- contract ${record.id}: ") }
      for (spec in record.toolSpecs) {
        assertContains(line, "${spec.name} v${spec.version}")
        assertContains(line, spec.descriptionSha256)
        assertContains(line, spec.inputSchemaSha256)
      }
      for (output in record.outputContract) assertContains(line, output.descriptorSha256)
    }
    assertContains(lines, "## Contract A0")
    assertContains(lines, "## Contract B")
    assertTrue(markdown.indexOf("## Contract A0") < markdown.indexOf("## Contract B"))

    val a0 = markdown.substringAfter("## Contract A0\n").substringBefore("## Contract B\n")
    val b = markdown.substringAfter("## Contract B\n")
    for ((section, value, passed) in listOf(Triple(a0, "1.000", 16), Triple(b, "0.000", 0))) {
      assertEquals(1, section.lines().count { it == "### Completion rates" })
      val overall = rows(section, "| overall |").first()
      assertTrue(overall.startsWith("| overall | $value | $passed | "), overall)
      assertContains(overall, " | 16/16 | ")
      assertContains(section, "| all / constrained | candidate − reference | 2 | 0 | +0.000 |")
      assertContains(section, "#### Resolution")
    }
    assertEquals(
      1,
      lines.count { it.startsWith("completion state:") },
      "one completion state for the campaign",
    )
    assertContains(lines, "complete: yes")
    assertTrue(lines.none { it == "## Completion rates" }, "every rate section is per contract")
  }

  /** Two development tasks under [contracts]: A0 entries take 100 ms, every other 500 ms. */
  private fun timedCampaign(contracts: List<String>): Path {
    val tasksDir = Paths.get(System.getProperty("tasks.dir") ?: "tasks")
    val selected = CorpusFiles.loadAll(tasksDir).take(2)
    val plan = CampaignPlan.build(selected.map { it.id }, 1, 1, contracts = contracts)
    val out = root.resolve("campaign")
    val store = CampaignStore(out)
    store.create(
      syntheticManifest(plan, corpusHash = corpusHash(selected), corpusVersion = "tasks")
        .copy(contracts = contracts.map { ContractIdentities.of(SearchContracts.byId(it)!!) })
    )
    for (entry in plan) {
      val millis = if (entry.contract == "A0") 100L else 500L
      store
        .begin(entry, entry.ordinal)
        .complete(
          testAttempt(
            taskId = entry.taskId,
            attemptIndex = entry.repeat - 1,
            endToEndMillis = millis,
          )
        )
    }
    return out
  }

  private class Report(val code: Int, val stderr: String)

  private fun report(out: Path, estimate: String): Report {
    val stderr = ByteArrayOutputStream()
    val original = System.err
    System.setErr(PrintStream(stderr, true))
    return try {
      Report(
        runCampaign(listOf("report", "--out", out.toString(), "--estimate", estimate), emptyMap()),
        stderr.toString(),
      )
    } finally {
      System.setErr(original)
    }
  }

  private fun estimateSection(out: Path, spec: String): String {
    val run = report(out, spec)
    assertEquals(0, run.code, "$spec: ${run.stderr}")
    return out.resolve("SUMMARY.md").readText().substringAfter("## Estimate")
  }

  @Test
  fun estimateFiltersByContract() {
    val out = timedCampaign(twoContracts)
    val a0 = estimateSection(out, "tasks=10,repeats=1,contract=A0")
    assertContains(a0, "of contract A0")
    assertContains(a0, "| candidate/all/constrained | 10 | 100.0 | 100 | 0.000 |")
    val b = estimateSection(out, "tasks=10,repeats=1,contract=B")
    assertContains(b, "of contract B")
    assertContains(b, "| candidate/all/constrained | 10 | 500.0 | 500 | 0.000 |")

    val written = out.resolve("SUMMARY.md").readBytes()
    for (refused in listOf("tasks=10,repeats=1,contract=C", "tasks=10,repeats=1,contract=")) {
      assertEquals(2, report(out, refused).code, refused)
      assertTrue(written.contentEquals(out.resolve("SUMMARY.md").readBytes()), refused)
    }
  }

  @Test
  fun aMultiContractEstimateWithoutAContractIsRefusedAndWritesNothing() {
    val out = timedCampaign(twoContracts)
    estimateSection(out, "tasks=10,repeats=1,contract=B")
    val summary = out.resolve("SUMMARY.md")
    val written = summary.readBytes()
    val packets = out.resolve("packets").listDirectoryEntries().associateWith { it.readBytes() }

    val run = report(out, "tasks=10,repeats=1")

    assertEquals(2, run.code)
    assertContains(run.stderr, "several contracts (A0, B)")
    assertContains(run.stderr, "contract=<id>")
    assertTrue(written.contentEquals(summary.readBytes()), "SUMMARY.md is byte-identical")
    assertEquals(
      packets.mapValues { it.value.toList() },
      out.resolve("packets").listDirectoryEntries().associateWith { it.readBytes().toList() },
      "the packets are untouched too",
    )
  }

  @Test
  fun aSingleContractEstimateNeedsNoContractAndKeepsUnprefixedKeys() {
    val out = timedCampaign(listOf("A0"))
    for (spec in listOf("tasks=10,repeats=1", "tasks=10,repeats=1,contract=A0")) {
      val section = estimateSection(out, spec)
      assertContains(section, "| candidate/all/constrained | 10 | 100.0 | 100 | 0.000 |")
      assertEquals(
        8,
        section.lines().count { it.matches(Regex("""\| \w+/\w+/\w+ \| 10 \|.*""")) },
        "every key is <model>/<tools>/<grammar>",
      )
    }
    assertEquals(2, report(out, "tasks=10,repeats=1,contract=B").code)
  }

  @Test
  fun aFrozenCampaignsSummaryCarriesTheViabilityStatistic() {
    // Two tasks, every candidate entry passed in the first two cells and failed in the others.
    val plan = CampaignPlan.build(listOf("a", "b"), 1, 1)
    val store =
      writeCampaign(root, plan) {
        val passed = it.model == ModelRole.reference || ALL_CELLS.indexOf(it.cell) < 2
        Planned.Done(recordFor(it, if (passed) AttemptStatus.PASSED else AttemptStatus.FAILED))
      }
    fun summary(frozenCommit: String?) =
      CampaignReport.summaryMarkdown(
        store.manifest().copy(frozenCommit = frozenCommit),
        store.attempts(),
        CampaignStats.observations(store, TwoTaskCampaign.tasks),
        store.progress(),
      )

    assertFalse("## Viability statistic" in summary(null), "a development benchmark has no gate")
    val section = summary("frozen").substringAfter("## Viability statistic")
    assertContains(section, "- statistic: 0.500")
    assertContains(section, "- 95% family bootstrap: [0.500, 0.500], 2 families, 2 tasks")
    assertContains(section, "- effects, candidate: unauthorized 0, duplicate 0")
    assertContains(section, "- effects, reference: unauthorized 0, duplicate 0")
    assertContains(
      section,
      "- condition 1, cell-averaged completion ≥ 0.30: Σ passed 4 over 4 cells of n = 2: " +
        "10·Σp = 40 ≥ 3·4n = 24",
    )
    assertContains(section, "- condition 2, lower bound ≥ 0.20: 0.500 ≥ 0.20")
    assertContains(section, "- gate: met")
  }

  @Test
  fun aFrozenSummaryNamesAnUndefinedOrInvalidatedGateWithoutThrowing() {
    val twoCells = ALL_CELLS.take(2)
    val subset = CampaignPlan.build(listOf("a", "b"), 1, 1, twoCells)
    val store = writeCampaign(root, subset) { Planned.Done(recordFor(it)) }
    fun summary(invalidated: Boolean) =
      CampaignReport.summaryMarkdown(
          store
            .manifest()
            .copy(
              frozenCommit = "frozen",
              cells = twoCells.map { "${it.tools.name}/${it.grammar.label}" },
            ),
          store.attempts(),
          CampaignStats.observations(store, TwoTaskCampaign.tasks),
          store.progress(),
          invalidated,
        )
        .substringAfter("## Viability statistic")

    val undefined = summary(invalidated = false)
    assertContains(undefined, "- statistic: undefined (a cell has no executed attempt)")
    assertContains(undefined, "- gate: not evaluated: the statistic is undefined")
    assertContains(
      summary(invalidated = true),
      "- gate: not evaluated: the campaign is invalidated (INVALIDATION.md)",
    )
  }
}
