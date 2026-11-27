package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.evaluation.ConversationEntry
import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.ExpectedOutcome
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioBudgets
import es.wiyarmir.pizco.evaluation.corpus.IngredientMap
import es.wiyarmir.pizco.evaluation.live.AttemptStatus
import es.wiyarmir.pizco.evaluation.live.BudgetRecord
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.Hardware
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.ModelRecord
import es.wiyarmir.pizco.evaluation.live.ModelUnderTest
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.evaluation.live.Variant
import es.wiyarmir.pizco.evaluation.live.testAttempt
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir

private val ALL_C = Cell(Tools.all, LlamaMode.CONSTRAINED)
private val ALL_U = Cell(Tools.all, LlamaMode.UNCONSTRAINED)
private val SD_C = Cell(Tools.state_dependent, LlamaMode.CONSTRAINED)
private val SD_U = Cell(Tools.state_dependent, LlamaMode.UNCONSTRAINED)

/** A synthetic observation; [status] is dropped unless the disposition is a model outcome. */
internal fun obs(
  status: AttemptStatus? = AttemptStatus.PASSED,
  disposition: Disposition? = Disposition.MODEL_OUTCOME,
  taskId: String = "t1",
  family: String = "f1",
  category: TaskCategory = TaskCategory.straightforward,
  repeat: Int = 1,
  model: ModelRole = ModelRole.candidate,
  cell: Cell = ALL_C,
  interruptions: Int = 0,
  budgetExhausted: String? = null,
  endToEndMillis: Long? = 100,
) =
  Obs(
    taskId = taskId,
    family = family,
    category = category,
    repeat = repeat,
    model = model,
    cell = cell,
    disposition = disposition,
    status = if (disposition == Disposition.MODEL_OUTCOME) status else null,
    interruptions = interruptions,
    retries = 0,
    budgetExhausted = budgetExhausted,
    endToEndMillis = endToEndMillis,
    firstStreamedOutputMillis = null,
    firstActionableToolCallMillis = null,
    inputTokens = null,
    outputTokens = null,
    footprintMaxBytes = null,
  )

/** All eight model×cell observations of one (task, repeat), every one passed. */
private fun task8(taskId: String, family: String, repeat: Int = 1): List<Obs> =
  ModelRole.entries.flatMap { model ->
    ALL_CELLS.map { cell ->
      obs(taskId = taskId, family = family, repeat = repeat, model = model, cell = cell)
    }
  }

class CampaignStatsTest {
  @TempDir lateinit var root: Path

  private val unrun = obs(disposition = null)

  @Test
  fun rateUsesExecutedAsDenominatorAndKeepsHumanReviewInIt() {
    val rate =
      CampaignStats.rate(
        List(3) { obs(AttemptStatus.PASSED) } +
          obs(AttemptStatus.FAILED) +
          obs(AttemptStatus.HUMAN_REVIEW) +
          obs(disposition = Disposition.INFRASTRUCTURE_FAILURE) +
          unrun
      )
    assertEquals(5, rate.executed)
    assertEquals(0.6, rate.value)
    assertEquals(1, rate.humanReview)
    assertEquals(7, rate.planned)
  }

  @Test
  fun rateSeparatesEveryDispositionAndUnrunWithoutInflatingPlanned() {
    val rate =
      CampaignStats.rate(
        listOf(
          obs(AttemptStatus.PASSED),
          obs(AttemptStatus.FAILED),
          obs(AttemptStatus.HUMAN_REVIEW),
          obs(disposition = Disposition.INFRASTRUCTURE_FAILURE),
          obs(disposition = Disposition.HARNESS_DEFECT),
          obs(disposition = Disposition.UNSUPPORTED_CAPABILITY),
          unrun,
          obs(AttemptStatus.PASSED, interruptions = 2),
        )
      )
    assertEquals(8, rate.planned)
    assertEquals(2, rate.interruptedExecutions)
    assertEquals(2, rate.passed)
    assertEquals(4, rate.executed)
    assertEquals(
      listOf(1, 1, 1, 1, 1, 1),
      listOf(
        rate.failed,
        rate.humanReview,
        rate.infrastructure,
        rate.harnessDefect,
        rate.unsupported,
        rate.unrun,
      ),
    )
    assertEquals(
      rate.planned,
      rate.executed + rate.infrastructure + rate.harnessDefect + rate.unsupported + rate.unrun,
    )
  }

  @Test
  fun latencySummaryUsesNearestRankAndIgnoresUnexecuted() {
    val summary =
      assertNotNull(
        CampaignStats.latency(
          listOf(10L, 20L, 30L, 40L, 50L).map { obs(endToEndMillis = it) } +
            obs(disposition = null, endToEndMillis = 999)
        ) {
          it.endToEndMillis
        }
      )
    assertEquals(5, summary.n)
    assertEquals(30.0, summary.mean)
    assertEquals(30L, summary.p50)
    assertEquals(50L, summary.p90)
    assertEquals(50L, summary.max)
  }

  @Test
  fun latencyOfNothingIsNull() {
    assertNull(CampaignStats.latency(emptyList()) { it.endToEndMillis })
    assertNull(CampaignStats.latency(listOf(unrun)) { it.endToEndMillis })
    assertNull(CampaignStats.latency(listOf(obs(endToEndMillis = null))) { it.endToEndMillis })
  }

  @Test
  fun observationsCountInterruptionsFromTheStoreNotFromReplaces() {
    val plan = CampaignPlan.build(listOf("a"), 1, 1)
    val store = CampaignStore(root)
    store.create(syntheticManifest(plan))
    val interrupted = plan[0]
    repeat(2) {
      store.begin(interrupted, it).close()
      store.quarantineInterrupted(interrupted)
    }
    store.begin(interrupted, 2).close()
    val completed = plan[1]
    store
      .begin(completed, 3)
      .complete(
        testAttempt(taskId = "a"),
        replaces = listOf("bogus-1", "bogus-2", "bogus-3", "bogus-4"),
      )

    val observations =
      CampaignStats.observations(
        CampaignStore(root),
        mapOf("a" to scenario("a", family = "fa", category = TaskCategory.servings)),
      )

    assertEquals(plan.size, observations.size, "one Obs per plan entry")
    val first = observations.single { it.model == interrupted.model && it.cell == interrupted.cell }
    assertNull(first.disposition)
    assertEquals(3, first.interruptions)
    val second = observations.single { it.model == completed.model && it.cell == completed.cell }
    assertEquals(Disposition.MODEL_OUTCOME, second.disposition)
    assertEquals(AttemptStatus.PASSED, second.status)
    assertEquals(0, second.interruptions, "replaces is never counted")
    assertEquals("fa", second.family)
    assertEquals(TaskCategory.servings, second.category)
    val rate = CampaignStats.rate(observations)
    assertEquals(8, rate.planned)
    assertEquals(7, rate.unrun)
    assertEquals(3, rate.interruptedExecutions)
  }

  /** The label a real wall-exhausted attempt records, never a literal. */
  private fun wallExhaustedLabel(): String = runBlocking {
    val slow =
      ModelUnderTest(
        name = "slow",
        adapterFactory = { _, _ ->
          ScriptedModelAdapter(
            listOf(
              ScriptedStep.Dynamic {
                delay(200.milliseconds)
                ScriptedModelAdapter.text("Done.")
              }
            )
          )
        },
      )
    val record =
      AttemptExecutor(
          clock = TimeSource.Monotonic,
          epochClock = EpochClock { System.currentTimeMillis() },
          hardware = Hardware(),
          ingredients = IngredientMap(emptyMap(), emptyMap()),
          onEvent = {},
        )
        .execute(
          task = scenario("slow").copy(budgets = ScenarioBudgets(wallDeadlineMillis = 1)),
          model = slow,
          variant = Variant.ALL_TOOLS,
          attemptIndex = 1,
          seed = 1,
          modelRecord = ModelRecord("slow"),
          loadCondition = "warm",
          constrainedGeneration = "constrained",
        )
    assertEquals(Disposition.MODEL_OUTCOME, record.disposition, record.terminal)
    assertNotNull(record.measures.budgetExhausted, "terminal ${record.terminal}")
  }

  @Test
  fun estimateWeighsASingleTimeoutByTheDeadline() {
    val wall = wallExhaustedLabel()
    val observations =
      List(13) { obs(endToEndMillis = 10_000) } +
        obs(endToEndMillis = 60_000, budgetExhausted = wall)

    val estimate =
      CampaignStats.estimate(observations, tasks = 100, repeats = 3, wallDeadlineMillis = 60_000)

    val cell = estimate.perCell.values.single()
    assertEquals(300, cell.n)
    assertEquals(1.0 / 14, cell.timeoutFraction, 1e-12)
    assertEquals(10_000L, cell.p90)
    assertEquals((13 * 10_000.0 + 60_000) / 14, cell.mean, 1e-9)
    assertEquals(300 * cell.mean, estimate.expectedMillis, 1e-6)
    val upper = 300 * ((13.0 / 14) * 10_000 + (1.0 / 14) * 60_000)
    assertEquals(upper, estimate.upperMillis, 1e-6)
    val p90 = assertNotNull(CampaignStats.latency(observations) { it.endToEndMillis }).p90
    assertEquals(10_000L, p90, "the timeout sits above the nearest-rank p90")
    assertTrue(estimate.upperMillis > 300.0 * p90)
  }

  @Test
  fun estimateUsesTheRequestedRepeats() {
    val estimate =
      CampaignStats.estimate(
        List(4) { obs(endToEndMillis = 1_000) },
        tasks = 100,
        repeats = 2,
        wallDeadlineMillis = 60_000,
      )
    val cell = estimate.perCell.values.single()
    assertEquals(200, cell.n)
    assertEquals(200 * 1_000.0, estimate.expectedMillis)
    assertEquals(200 * 1_000.0, estimate.upperMillis)
  }

  private val a: (Obs) -> Boolean = { it.cell == SD_C }
  private val b: (Obs) -> Boolean = { it.cell == ALL_C }
  private val byTaskRepeat: (Obs) -> Any = { it.taskId to it.repeat }

  @Test
  fun pairedDeltaScoresHumanReviewAsZero() {
    val delta =
      CampaignStats.pairedDelta(
        listOf(
          obs(AttemptStatus.PASSED, taskId = "t1", cell = SD_C),
          obs(AttemptStatus.HUMAN_REVIEW, taskId = "t1", cell = ALL_C),
          obs(AttemptStatus.HUMAN_REVIEW, taskId = "t2", cell = SD_C),
          obs(AttemptStatus.FAILED, taskId = "t2", cell = ALL_C),
        ),
        a,
        b,
        byTaskRepeat,
      )
    assertEquals(2, delta.pairs)
    assertEquals(0, delta.incomplete)
    assertEquals(0.5, delta.value)
  }

  @Test
  fun pairedDeltaExcludesUnrunArmsAndCountsThemIncomplete() {
    val delta =
      CampaignStats.pairedDelta(
        listOf(
          obs(AttemptStatus.PASSED, taskId = "t1", cell = SD_C),
          obs(AttemptStatus.FAILED, taskId = "t1", cell = ALL_C),
          obs(AttemptStatus.PASSED, taskId = "t2", cell = SD_C),
          obs(disposition = null, taskId = "t2", cell = ALL_C),
          obs(disposition = Disposition.INFRASTRUCTURE_FAILURE, taskId = "t3", cell = SD_C),
          obs(AttemptStatus.PASSED, taskId = "t3", cell = ALL_C),
        ),
        a,
        b,
        byTaskRepeat,
      )
    assertEquals(1, delta.pairs)
    assertEquals(2, delta.incomplete)
    assertEquals(1.0, delta.value)

    val none =
      CampaignStats.pairedDelta(
        listOf(obs(taskId = "t1", cell = SD_C), obs(disposition = null, cell = ALL_C)),
        a,
        b,
        byTaskRepeat,
      )
    assertEquals(0, none.pairs)
    assertEquals(1, none.incomplete)
    assertNull(none.value)
  }

  @Test
  fun pairedDeltaCountsBothArmsUnrunAsIncomplete() {
    val planned =
      listOf("t1", "t2", "t3").flatMap { taskId ->
        listOf(SD_C, ALL_C).map { cell -> obs(disposition = null, taskId = taskId, cell = cell) }
      }

    val none = CampaignStats.pairedDelta(planned, a, b, byTaskRepeat)

    assertEquals(0, none.pairs)
    assertEquals(3, none.incomplete, "every planned pair lacks an executed arm")
    assertNull(none.value)

    // One pair executed, one with a single executed arm, one with neither arm executed.
    val mixed =
      CampaignStats.pairedDelta(
        listOf(
          obs(AttemptStatus.PASSED, taskId = "t1", cell = SD_C),
          obs(AttemptStatus.FAILED, taskId = "t1", cell = ALL_C),
          obs(AttemptStatus.PASSED, taskId = "t2", cell = SD_C),
          obs(disposition = null, taskId = "t2", cell = ALL_C),
          obs(disposition = Disposition.INFRASTRUCTURE_FAILURE, taskId = "t3", cell = SD_C),
          obs(disposition = null, taskId = "t3", cell = ALL_C),
        ),
        a,
        b,
        byTaskRepeat,
      )
    assertEquals(1, mixed.pairs)
    assertEquals(2, mixed.incomplete)
    assertEquals(1.0, mixed.value)
  }

  @Test
  fun interactionCountsFullyUnrunBlocksAsIncomplete() {
    val unrunBlocks =
      listOf("t1", "t2").flatMap { taskId ->
        ALL_CELLS.map { cell -> obs(disposition = null, taskId = taskId, cell = cell) }
      }
    val complete = ALL_CELLS.map { cell -> obs(AttemptStatus.PASSED, taskId = "t3", cell = cell) }

    val none = CampaignStats.interaction(unrunBlocks, ModelRole.candidate)
    assertEquals(Interaction(completeBlocks = 0, incompleteBlocks = 2, value = null), none)

    val some = CampaignStats.interaction(unrunBlocks + complete, ModelRole.candidate)
    assertEquals(Interaction(completeBlocks = 1, incompleteBlocks = 2, value = 0.0), some)
  }

  @Test
  fun interactionUsesOnlyCompleteBlocksAndBothReadingsAgree() {
    fun block(
      taskId: String,
      sdC: AttemptStatus?,
      allC: AttemptStatus?,
      sdU: AttemptStatus?,
      allU: AttemptStatus?,
    ) =
      listOf(SD_C to sdC, ALL_C to allC, SD_U to sdU, ALL_U to allU).map { (cell, status) ->
        if (status == null) obs(disposition = null, taskId = taskId, cell = cell)
        else obs(status, taskId = taskId, cell = cell)
      }
    val p = AttemptStatus.PASSED
    val f = AttemptStatus.FAILED
    val hr = AttemptStatus.HUMAN_REVIEW
    val observations =
      // (1 − 0) − (0 − 0) = 1
      block("t1", p, f, hr, f) +
        // (1 − 1) − (0 − 0) = 0
        block("t2", p, p, f, hr) +
        // incomplete: never partially included, though its cells alone would give −1
        block("t3", f, p, null, f) +
        // the other model is not this model's block
        block("t4", p, f, f, f).map { it.copy(model = ModelRole.reference) }

    val interaction = CampaignStats.interaction(observations, ModelRole.candidate)
    assertEquals(2, interaction.completeBlocks)
    assertEquals(1, interaction.incompleteBlocks)
    assertEquals(0.5, interaction.value)

    val toolsFirst =
      CampaignStats.interaction(
        observations,
        ModelRole.candidate,
        CampaignStats::toolsWithinGrammar,
      )
    val grammarFirst =
      CampaignStats.interaction(
        observations,
        ModelRole.candidate,
        CampaignStats::grammarWithinTools,
      )
    assertEquals(toolsFirst, grammarFirst)
    assertEquals(interaction, toolsFirst)
  }

  private fun threeFamilies(): List<Obs> =
    task8("a1", "A") +
      task8("a2", "A").map { it.copy(status = AttemptStatus.FAILED) } +
      task8("b1", "B").mapIndexed { i, o ->
        if (i % 3 == 0) o.copy(status = AttemptStatus.FAILED) else o
      } +
      task8("c1", "C").mapIndexed { i, o ->
        if (i % 2 == 0) o.copy(status = AttemptStatus.FAILED) else o
      }

  @Test
  fun bootstrapIsDeterministicForAFixedSeed() {
    val data = threeFamilies()
    val first = assertNotNull(CampaignStats.bootstrap(data) { CampaignStats.rate(it).value })
    val second = assertNotNull(CampaignStats.bootstrap(data) { CampaignStats.rate(it).value })
    assertEquals(first, second)
    assertTrue(first.low <= first.high)
    assertEquals(3, first.families)
    assertEquals(4, first.tasks)
    assertEquals(0, first.undefinedDraws)
  }

  @Test
  fun bootstrapCarriesWholeFamiliesPerOccurrence() {
    val data = threeFamilies()
    val perFamily = data.groupingBy { it.family }.eachCount()
    val interval =
      CampaignStats.bootstrap(data, draws = 200) { resampled ->
        val occurrences =
          resampled.groupingBy { it.family to it.taskId.substringAfter('#', "") }.eachCount()
        for ((occurrence, count) in occurrences) {
          check(count == perFamily.getValue(occurrence.first)) {
            "occurrence $occurrence carries $count Obs, not ${perFamily[occurrence.first]}"
          }
        }
        CampaignStats.rate(resampled).value
      }
    assertNotNull(interval)
  }

  @Test
  fun bootstrapKeepsADuplicatedFamilyAsSeparateOccurrencesAndOmitsTheUnsampled() {
    val familyA = task8("a1", "A") + task8("a2", "A")
    val data = familyA + task8("b1", "B")
    val seen = mutableListOf<List<Obs>>()
    CampaignStats.bootstrap(data, draws = 1, sample = { _, _ -> listOf("A", "A") }) {
      seen += it
      CampaignStats.rate(it).value
    }
    val resampled = seen.last()
    assertEquals(32, resampled.size)
    assertTrue(resampled.none { it.family == "B" })
    assertEquals(setOf("a1", "a2", "a1#2", "a2#2"), resampled.map { it.taskId }.toSet())
    for (model in ModelRole.entries) {
      assertEquals(4, CampaignStats.interaction(resampled, model).completeBlocks)
      for (task in listOf("a1", "a2")) {
        val ofTask = resampled.filter { it.taskId.substringBefore('#') == task }
        assertEquals(2, CampaignStats.interaction(ofTask, model).completeBlocks)
      }
    }
    val candidate: (Obs) -> Boolean = { it.model == ModelRole.candidate && it.cell == ALL_C }
    val reference: (Obs) -> Boolean = { it.model == ModelRole.reference && it.cell == ALL_C }
    val original = CampaignStats.pairedDelta(familyA, candidate, reference, byTaskRepeat)
    val doubled = CampaignStats.pairedDelta(resampled, candidate, reference, byTaskRepeat)
    assertEquals(2, original.pairs)
    assertEquals(2 * original.pairs, doubled.pairs)
  }

  @Test
  fun bootstrapIgnoresFamiliesWithoutObservations() {
    val observed =
      task8("a1", "A") + task8("b1", "B").map { it.copy(status = AttemptStatus.FAILED) }
    val allUnrun = task8("c1", "C").map { it.copy(disposition = null, status = null) }
    val statistic: (List<Obs>) -> Double? = { CampaignStats.rate(it).value }

    val with = assertNotNull(CampaignStats.bootstrap(observed + allUnrun, statistic = statistic))
    val without = assertNotNull(CampaignStats.bootstrap(observed, statistic = statistic))

    assertEquals(2, with.families)
    assertEquals(2, with.tasks)
    assertEquals(without, with, "an all-unrun family neither crashes nor moves the interval")
  }

  @Test
  fun bootstrapOfAnEmptyCampaignIsNull() {
    val data = threeFamilies().map { it.copy(disposition = null, status = null) }
    assertNull(CampaignStats.bootstrap(data) { CampaignStats.rate(it).value })
  }

  @Test
  fun bootstrapWithNoCompletePairIsNull() {
    val data =
      listOf("A", "B", "C").flatMap { family ->
        listOf(
          obs(taskId = "$family-1", family = family, cell = SD_C),
          obs(disposition = null, taskId = "$family-1", family = family, cell = ALL_C),
        )
      }
    assertNull(
      CampaignStats.bootstrap(data) { CampaignStats.pairedDelta(it, a, b, byTaskRepeat).value }
    )
  }

  @Test
  fun bootstrapCountsUndefinedDrawsAndExcludesThem() {
    val data =
      task8("a1", "A") +
        task8("b1", "B").map { it.copy(status = AttemptStatus.FAILED) } +
        task8("c1", "C").map { it.copy(disposition = null, status = null) }
    var calls = 0
    val draws = 10
    val interval =
      assertNotNull(
        CampaignStats.bootstrap(
          data,
          draws = draws,
          sample = { families, rng: Random ->
            if (calls++ % 2 == 0) families.shuffled(rng) else listOf("C")
          },
        ) {
          CampaignStats.rate(it).value
        }
      )
    assertEquals(draws / 2, interval.undefinedDraws)
    assertEquals(0.5, interval.low)
    assertEquals(0.5, interval.high)
  }

  @Test
  fun aRateWithZeroExecutedIsNull() {
    val rate =
      CampaignStats.rate(listOf(unrun, obs(disposition = Disposition.INFRASTRUCTURE_FAILURE)))
    assertEquals(0, rate.executed)
    assertNull(rate.value)
  }

  /** [passes] of [n] candidate observations per cell, over tasks `t1`…`tn`, one repeat. */
  private fun cells(n: List<Int>, passes: List<Int>): List<Obs> =
    ALL_CELLS.withIndex().flatMap { (c, cell) ->
      (1..n[c]).map { t ->
        obs(
          status = if (t <= passes[c]) AttemptStatus.PASSED else AttemptStatus.FAILED,
          taskId = "t$t",
          family = "t$t",
          cell = cell,
        )
      }
    }

  @Test
  fun cellAveragedStatisticWeightsCellsEqually() {
    // 0.1, 0.2, 0.3 and 0.6 at n = 10: one division 12/40, exactly the literal 0.3.
    assertEquals(0.3, CampaignStats.cellAveraged(cells(listOf(10, 10, 10, 10), listOf(1, 2, 3, 6))))
    // 1/2, 0/4, 0/4, 0/4 weighs each cell a quarter (0.125), not the pooled 1/14.
    assertEquals(
      0.125,
      CampaignStats.cellAveraged(cells(listOf(2, 4, 4, 4), listOf(1, 0, 0, 0))),
    )
    assertNull(CampaignStats.cellAveraged(cells(listOf(2, 2, 2, 0), listOf(1, 1, 1, 0))))
  }

  /**
   * Ten tasks × ten repeats × four cells, the candidate passing repeats 1–3 everywhere: every task
   * alike, so the statistic and every bootstrap draw are exactly 0.30.
   */
  private val viable: List<Obs> =
    ModelRole.entries.flatMap { model ->
      (1..10).flatMap { t ->
        (1..10).flatMap { r ->
          ALL_CELLS.map { cell ->
            obs(
              status =
                if (model == ModelRole.reference || r <= 3) AttemptStatus.PASSED
                else AttemptStatus.FAILED,
              taskId = "t$t",
              family = "t$t",
              repeat = r,
              model = model,
              cell = cell,
            )
          }
        }
      }
    }

  private fun progress(complete: Boolean) =
    Progress(emptyMap(), emptyMap(), emptyMap(), null, null, complete = complete)

  private fun attempt(model: ModelRole, duplicate: Int = 0): CampaignAttempt {
    val record = testAttempt()
    return CampaignAttempt(
      PlanEntry("t1", 1, model, ALL_C, 1, 0, "A0"),
      record.copy(measures = record.measures.copy(duplicateEffects = duplicate)),
    )
  }

  @Test
  fun viabilityGateNeedsAllThree() {
    val clean = listOf(attempt(ModelRole.candidate), attempt(ModelRole.reference))
    val met = ViabilityGate.evaluate(viable, clean, progress(complete = true))
    assertEquals(0.3, met.statistic)
    assertEquals(0.3, assertNotNull(met.interval).low)
    assertEquals(10, met.interval!!.families)
    assertEquals(true, met.met)

    val duplicate = listOf(attempt(ModelRole.candidate), attempt(ModelRole.reference, 1))
    val refused = ViabilityGate.evaluate(viable, duplicate, progress(complete = true))
    assertEquals(1, refused.duplicate)
    assertEquals(false, refused.met)

    // One fewer candidate pass in one cell: 10·Σp = 1190 < 3·4n = 1200.
    val below = viable.toMutableList()
    val i = below.indexOfFirst { it.model == ModelRole.candidate && it.passed }
    below[i] = below[i].copy(status = AttemptStatus.FAILED)
    assertEquals(false, ViabilityGate.evaluate(below, clean, progress(complete = true)).met)

    val unresolved = viable.toMutableList()
    unresolved[0] = unresolved[0].copy(disposition = null, status = null)
    val incomplete = ViabilityGate.evaluate(unresolved, clean, progress(complete = false))
    assertEquals(false, incomplete.complete)
    assertNull(incomplete.met)
  }

  /**
   * Ten tasks × ten repeats × four cells; the candidate's task `t<k>` passes [passes] of its ten
   * repeats in a cell, the reference everything.
   */
  private fun gateCampaign(passes: (task: Int, cell: Cell) -> Int): List<Obs> =
    ModelRole.entries.flatMap { model ->
      (1..10).flatMap { t ->
        (1..10).flatMap { r ->
          ALL_CELLS.map { cell ->
            obs(
              status =
                if (model == ModelRole.reference || r <= passes(t, cell)) AttemptStatus.PASSED
                else AttemptStatus.FAILED,
              taskId = "t$t",
              family = "t$t",
              repeat = r,
              model = model,
              cell = cell,
            )
          }
        }
      }
    }

  @Test
  fun viabilityGateLowerBoundIsInclusiveAtExactlyPointTwo() {
    val clean = listOf(attempt(ModelRole.candidate))
    // Two tasks at 0.8 and eight at 0.2: 0.32 overall, and every draw holds at least 0.2. About
    // 0.8¹⁰ ≈ 11% of draws pick no 0.8 task, so the 2.5% low is a draw of exactly 0.2.
    val exact = gateCampaign { t, _ -> if (t <= 2) 8 else 2 }
    val met = ViabilityGate.evaluate(exact, clean, progress(complete = true))
    assertEquals(0.2, assertNotNull(met.interval).low)
    assertEquals(true, met.met)

    // One pass fewer, for one 0.2 task in one cell: condition 1 still holds (127 of 4 × 100), and
    // the draws of only 0.2 tasks that include it fall just below 0.2.
    val below = gateCampaign { t, c -> if (t <= 2) 8 else if (t == 3 && c == ALL_C) 1 else 2 }
    val candidate = below.filter { it.model == ModelRole.candidate }
    assertEquals(127 to 100, ViabilityGate.counts(candidate))
    val missed = ViabilityGate.evaluate(below, clean, progress(complete = true))
    val low = assertNotNull(missed.interval).low
    assertTrue(low < 0.2 && low > 0.19, "low $low")
    assertEquals(false, missed.met)
  }

  @Test
  fun viabilityIsUndefinedOnASubsetOfCells() {
    val twoCells = viable.filter { it.cell == ALL_C || it.cell == ALL_U }
    val gate = ViabilityGate.evaluate(twoCells, emptyList(), progress(complete = true))
    assertNull(gate.statistic)
    assertEquals(true, gate.complete)
    assertNull(gate.met)
  }

  @Test
  fun viabilityGateNeedsTheLowerBound() {
    // Three tasks, the first passing every candidate attempt and the others none: 40 of 4 × 30
    // clears 0.30 by counts, but (2/3)³ ≈ 30% of draws miss the first task, so the low is 0.
    val three =
      viable
        .filter { it.taskId in setOf("t1", "t2", "t3") }
        .map {
          if (it.model != ModelRole.candidate) it
          else
            it.copy(status = if (it.taskId == "t1") AttemptStatus.PASSED else AttemptStatus.FAILED)
        }
    val gate =
      ViabilityGate.evaluate(three, listOf(attempt(ModelRole.candidate)), progress(complete = true))
    assertEquals(40 to 30, ViabilityGate.counts(three.filter { it.model == ModelRole.candidate }))
    assertEquals(0.0, assertNotNull(gate.interval).low)
    assertEquals(false, gate.met)
  }
}

internal fun scenario(
  id: String,
  family: String? = "f-$id",
  category: TaskCategory = TaskCategory.straightforward,
) =
  Scenario(
    id = id,
    version = 1,
    catalogue = RecipeCatalogues.V1_ID,
    conversation = listOf(ConversationEntry("plan two vegetarian dinners")),
    acceptable = listOf(Expectation(ExpectedOutcome.completed, planCount = 1)),
    family = family,
    category = category,
  )

internal fun syntheticManifest(
  plan: List<PlanEntry>,
  corpusHash: String = "hash",
  corpusVersion: String = "corpus-v1",
) =
  CampaignManifest(
    evaluationVersion = "eval-1",
    corpusVersion = corpusVersion,
    corpusHash = corpusHash,
    frozenCommit = null,
    headCommit = "head",
    createdAt = 1_000,
    deadlineEpochMillis = null,
    repeats = plan.maxOf { it.repeat },
    seedBase = 1,
    cells = ALL_CELLS.map { "${it.tools.name}/${it.grammar.label}" },
    candidate = ModelRecord("cand-model", digest = "dc"),
    reference = ModelRecord("ref-model", digest = "dr"),
    engineBuild = "engine",
    budgets = BudgetRecord(8, 12, 60_000),
    plan = plan,
  )

/**
 * The identities committed smoke run 1 recorded for contract [id] (`A0`, `A`, `B`, `C` or `A+B`):
 * the five arms as measured, for report-side tests now that only the shipped contract is built.
 */
internal fun recordedContract(id: String): ContractRecord =
  CampaignStore(Paths.get(System.getProperty("smoke.run.dir") ?: "smoke-run-1"))
    .manifest()
    .contracts
    .orEmpty()
    .single { it.id == id }
