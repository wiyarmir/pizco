package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.evaluation.ReportJson
import kotlin.io.path.createTempDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal val defaultLabels =
  listOf(
    "usage: $UNAVAILABLE",
    "modelPeakMemory: $NOT_MEASURED",
    "sampledRunnerHeapMaxBytes: sampled runner heap, not model",
    "sampling.confirmed: $UNAVAILABLE",
    "constrainedGeneration: deferred in this implementation",
  )

internal fun testAttempt(
  taskId: String = "t1",
  attemptIndex: Int = 0,
  status: AttemptStatus? = AttemptStatus.PASSED,
  disposition: Disposition = Disposition.MODEL_OUTCOME,
  category: TaskCategory? = TaskCategory.straightforward,
  heldOut: Boolean = false,
  endToEndMillis: Long = 100,
  firstStreamedOutputMillis: Long? = 10,
  firstActionableToolCallMillis: Long? = 20,
  toolCalls: Int = 2,
  clarifications: Int = 0,
  budgetExhausted: String? = null,
  usage: UsageRecord = UsageRecord(),
  labels: List<String> = defaultLabels,
  model: ModelRecord = ModelRecord("qwen3.8:27b-mlx", digest = "abc"),
  variant: Variant = Variant.ALL_TOOLS,
  loadCondition: String = "warm",
): AttemptRecord =
  AttemptRecord(
    taskId = taskId,
    taskVersion = 1,
    category = category,
    heldOut = heldOut,
    model = model,
    inferenceMode = "locally served over HTTP",
    variant = variant,
    attemptIndex = attemptIndex,
    sampling = Sampling(RequestedSampling(0.0, 1 + attemptIndex, null)),
    budgets = BudgetRecord(8, 12, 60_000),
    disposition = disposition,
    dispositionReason = if (disposition == Disposition.MODEL_OUTCOME) null else "transport",
    status = status,
    terminal = "completed",
    measures =
      Measures(
        taskSuccess = status == AttemptStatus.PASSED,
        unauthorizedEffects = 0,
        duplicateEffects = 0,
        invalidProposals = emptyMap(),
        toolCalls = toolCalls,
        repairs = 0,
        clarifications = clarifications,
        humanReview = status == AttemptStatus.HUMAN_REVIEW,
        budgetExhausted = budgetExhausted,
        firstStreamedOutputMillis = firstStreamedOutputMillis,
        firstActionableToolCallMillis = firstActionableToolCallMillis,
        endToEndMillis = endToEndMillis,
        usage = usage,
        sampledRunnerHeapMaxBytes = 1_024,
      ),
    labels = labels,
    loadCondition = loadCondition,
    hardware = testHardware,
    pizcoCommit = "deadbeef",
    startedAt = 1_757_462_400_000 + attemptIndex,
    finishedAt = 1_757_462_400_000 + attemptIndex + endToEndMillis,
  )

internal val testHardware =
  Hardware(
    arch = "aarch64",
    cpu = "Apple M1 Pro",
    cores = 10,
    physicalMemoryBytes = 34_359_738_368,
    osName = "Mac OS X",
    osVersion = "15.3",
  )

internal fun testManifest(
  model: ModelRecord = ModelRecord("qwen3.8:27b-mlx", digest = "abc"),
  variant: Variant = Variant.ALL_TOOLS,
  adapterIdentity: String = "openai-chat",
  taskDirHash: String = "task-hash-1",
  instructionsHash: String = "instructions-hash-1",
  budgets: BudgetRecord = BudgetRecord(8, 12, 60_000),
  repeats: Int = 3,
): Manifest =
  Manifest(
    catalogueId = "dinner-v1",
    taskDirHash = taskDirHash,
    instructionsHash = instructionsHash,
    budgets = budgets,
    repeats = repeats,
    samplingSchedule = SamplingSchedule(0.0, 1),
    classifierVersion = "clarification-shapes-1",
    pizcoCommit = "deadbeef",
    adapterModuleVersion = "0.1.0",
    adapterIdentity = adapterIdentity,
    variant = variant,
    model = model,
    hardware = testHardware,
    loadConditionPolicy = "cold: the first attempt of a run set made without a warm-up call",
  )

internal fun testRunSet(
  attempts: List<AttemptRecord>,
  manifest: Manifest = testManifest(),
  warmUpMillis: Long? = 250,
  constrainedGeneration: String = LiveRunner.GENERATION_UNCONSTRAINED_BY_A_GRAMMAR,
): RunSet =
  RunSet(
    manifest = manifest,
    attempts = attempts,
    warmUpMillis = warmUpMillis,
    constrainedGeneration = constrainedGeneration,
  )

/**
 * The report writer of M2.2 §5 and §7: what lands on disk, and what a reader can and cannot
 * conclude from the Markdown.
 */
class ReportWriterTest {

  private fun threeAttempts(taskId: String = "t1", heldOut: Boolean = false) =
    listOf(
      testAttempt(taskId, 0, AttemptStatus.PASSED, heldOut = heldOut, endToEndMillis = 100),
      testAttempt(taskId, 1, AttemptStatus.FAILED, heldOut = heldOut, endToEndMillis = 200),
      testAttempt(taskId, 2, AttemptStatus.PASSED, heldOut = heldOut, endToEndMillis = 300),
    )

  @Test
  fun runSetJsonRoundTripsAndEveryAttemptGetsItsOwnFile() {
    val runSet = testRunSet(threeAttempts())
    val dir = createTempDirectory("pizco-report")

    ReportWriter.writeRunSet(dir, runSet)

    val decoded =
      ReportJson.decodeFromString(RunSet.serializer(), dir.resolve("runset.json").readText())
    assertEquals(runSet, decoded)

    val attemptFiles = dir.listDirectoryEntries("attempt-*.json").sorted()
    assertEquals(
      listOf("attempt-t1-0.json", "attempt-t1-1.json", "attempt-t1-2.json"),
      attemptFiles.map { it.fileName.toString() },
    )
    assertEquals(
      runSet.attempts,
      attemptFiles.map { ReportJson.decodeFromString(AttemptRecord.serializer(), it.readText()) },
    )
    assertTrue(dir.resolve("SUMMARY.md").readText().isNotBlank())
  }

  @Test
  fun attemptFileNamesAreFilesystemSafe() {
    val runSet = testRunSet(listOf(testAttempt(taskId = "cat/ambiguous:01 *")))
    val dir = createTempDirectory("pizco-report")

    ReportWriter.writeRunSet(dir, runSet)

    assertEquals(
      listOf("attempt-cat-ambiguous-01---0.json"),
      dir.listDirectoryEntries("attempt-*.json").map { it.fileName.toString() },
    )
  }

  @Test
  fun sanitisingTwoTaskIdsOntoOneFileNameIsRefused() {
    val runSet =
      testRunSet(listOf(testAttempt(taskId = "cat/one"), testAttempt(taskId = "cat:one")))
    val dir = createTempDirectory("pizco-report")

    val error = assertFailsWith<IllegalArgumentException> { ReportWriter.writeRunSet(dir, runSet) }

    assertContains(error.message.orEmpty(), "cat/one")
    assertContains(error.message.orEmpty(), "cat:one")
  }

  @Test
  fun nonAsciiTaskIdsAreReducedToAsciiFileNames() {
    val runSet = testRunSet(listOf(testAttempt(taskId = "menú-café")))
    val dir = createTempDirectory("pizco-report")

    ReportWriter.writeRunSet(dir, runSet)

    assertEquals(
      listOf("attempt-men--caf--0.json"),
      dir.listDirectoryEntries("attempt-*.json").map { it.fileName.toString() },
    )
  }

  @Test
  fun markdownCarriesTheHeaderFieldsAndEveryTableHeader() {
    val markdown = ReportWriter.summaryMarkdown(testRunSet(threeAttempts()))

    assertContains(markdown, "- Model: qwen3.8:27b-mlx")
    assertContains(markdown, "- Digest: abc")
    assertContains(markdown, "- Quantisation: $UNAVAILABLE")
    assertContains(markdown, "- Parameter size: $UNAVAILABLE")
    assertContains(markdown, "- Serving config: $UNAVAILABLE")
    assertContains(markdown, "- Inference mode: locally served over HTTP")
    assertContains(markdown, "- Variant: ALL_TOOLS")
    assertContains(markdown, "- Pizco commit: deadbeef")
    assertContains(markdown, "- Date: 2025-09-10")
    assertContains(markdown, "- Hardware: aarch64, Apple M1 Pro, 10 cores")
    assertContains(markdown, "- Load-condition policy: cold: the first attempt")
    assertContains(markdown, "- Warm-up: 250 ms")

    assertContains(markdown, "## Overall")
    assertContains(markdown, "| attempts | model-outcome | passed | failed | humanReview |")
    assertContains(markdown, "## Per category")
    assertContains(markdown, "| category | tasks | attempts |")
    assertContains(markdown, "## Per task")
    assertContains(markdown, "| task | category | attempts | model-outcome | outcomes |")
    assertContains(markdown, "| measure | min / median / max | attempts measured |")
    assertContains(markdown, "## Held-out tasks")
    assertContains(markdown, "## Measurement labels")
    assertContains(markdown, "three repeats; counts and spread only, no statistical claims")
  }

  @Test
  fun theHeldOutSectionListsOnlyHeldOutTasks() {
    val runSet = testRunSet(threeAttempts("open-1") + threeAttempts("frozen-1", heldOut = true))

    val markdown = ReportWriter.summaryMarkdown(runSet)
    val main = markdown.substringBefore("## Held-out tasks")
    val held = markdown.substringAfter("## Held-out tasks").substringBefore("## Measurement labels")

    assertContains(main, "open-1")
    assertFalse("frozen-1" in main, "held-out tasks must not appear in the main tables")
    assertContains(held, "frozen-1")
    assertFalse("open-1" in held, "the held-out section must not repeat the open tasks")
  }

  @Test
  fun theLabelsSectionListsEveryLabelPresentAcrossAttempts() {
    val runSet =
      testRunSet(
        listOf(
          testAttempt("t1", 0, labels = defaultLabels),
          testAttempt("t2", 0, labels = defaultLabels + "hardware.cpu: $UNAVAILABLE"),
        )
      )

    val labels =
      ReportWriter.summaryMarkdown(runSet)
        .substringAfter("## Measurement labels")
        .substringBefore("three repeats")

    assertContains(labels, "- usage: $UNAVAILABLE")
    assertContains(labels, "- modelPeakMemory: $NOT_MEASURED")
    assertContains(labels, "- sampledRunnerHeapMaxBytes: sampled runner heap, not model")
    assertContains(labels, "- sampling.confirmed: $UNAVAILABLE")
    assertContains(labels, "- constrainedGeneration: deferred in this implementation")
    assertContains(labels, "- hardware.cpu: $UNAVAILABLE")
  }

  @Test
  fun aBaselineRunSetCarriesTheIntentLineAndTheSubsetNote() {
    val runSet =
      testRunSet(
        listOf(testAttempt(variant = Variant.BASELINE)),
        manifest =
          testManifest(variant = Variant.BASELINE, adapterIdentity = "deterministic-baseline"),
      )

    val markdown = ReportWriter.summaryMarkdown(runSet)

    assertContains(markdown, ReportWriter.BASELINE_INTENT)
    assertContains(markdown, ReportWriter.BASELINE_SUBSET_NOTE)
  }

  @Test
  fun mediansTakeTheMiddleValueAndTheMeanOfTwoMiddleValues() {
    assertEquals(20.0, ReportWriter.median(listOf(30.0, 10.0, 20.0)))
    assertEquals(25.0, ReportWriter.median(listOf(10.0, 20.0, 30.0, 50.0)))

    assertEquals(
      MeasureSummary(10.0, 20.0, 30.0, 3),
      ReportWriter.summarise(listOf(30.0, 10.0, 20.0)),
    )
    assertEquals("10 / 25 / 50", ReportWriter.summarise(listOf(10.0, 20.0, 30.0, 50.0)).toString())
    assertEquals("1 / 1.5 / 2", ReportWriter.summarise(listOf(1.0, 2.0)).toString())
    assertEquals(null, ReportWriter.summarise(emptyList()))
  }

  @Test
  fun medianLatenciesReachThePerTaskTable() {
    val runSet =
      testRunSet(
        listOf(
          testAttempt("t1", 0, endToEndMillis = 100),
          testAttempt("t1", 1, endToEndMillis = 200),
          testAttempt("t1", 2, endToEndMillis = 300),
          testAttempt("t1", 3, endToEndMillis = 500),
        )
      )

    val row = ReportWriter.summaryMarkdown(runSet).lines().single { it.startsWith("| t1 |") }

    assertContains(row, "100 / 250 / 500")
  }

  @Test
  fun humanReviewAndDispositionsAreCountedAndNeverMerged() {
    val runSet =
      testRunSet(
        listOf(
          testAttempt("t1", 0, AttemptStatus.PASSED),
          testAttempt("t1", 1, AttemptStatus.HUMAN_REVIEW),
          testAttempt("t1", 2, status = null, disposition = Disposition.INFRASTRUCTURE_FAILURE),
          testAttempt("t1", 3, status = null, disposition = Disposition.HARNESS_DEFECT),
          testAttempt("t1", 4, status = null, disposition = Disposition.UNSUPPORTED_CAPABILITY),
        )
      )

    val counts = ReportWriter.counts(runSet.attempts)
    assertEquals(5, counts.attempts)
    assertEquals(2, counts.modelOutcome)
    assertEquals(1, counts.passed)
    assertEquals(0, counts.failed)
    assertEquals(1, counts.humanReview)
    assertEquals(1, counts.infrastructureFailures)
    assertEquals(1, counts.harnessDefects)
    assertEquals(1, counts.unsupported)

    val markdown = ReportWriter.summaryMarkdown(runSet)
    val overall = markdown.substringAfter("## Overall").lines().first { it.startsWith("| 5 ") }
    assertEquals("| 5 | 2 | 1 | 0 | 1 | 1 | 1 | 1 | 0 |", overall.trim())

    val taskRow = markdown.lines().single { it.startsWith("| t1 |") }
    assertContains(
      taskRow,
      "PASSED, HUMAN_REVIEW, INFRASTRUCTURE_FAILURE, HARNESS_DEFECT, UNSUPPORTED_CAPABILITY",
    )
  }

  @Test
  fun budgetExhaustionIsCountedOverEveryAttempt() {
    val counts =
      ReportWriter.counts(
        listOf(
          testAttempt("t1", 0, AttemptStatus.FAILED, budgetExhausted = "maxTurns"),
          testAttempt("t1", 1, AttemptStatus.PASSED),
        )
      )

    assertEquals(1, counts.exhausted)
  }

  @Test
  fun measuresAreSummarisedOverModelOutcomeAttemptsOnly() {
    val runSet =
      testRunSet(
        listOf(
          testAttempt("t1", 0, endToEndMillis = 100, toolCalls = 2),
          testAttempt("t1", 1, endToEndMillis = 200, toolCalls = 4),
          testAttempt(
            "t1",
            2,
            status = null,
            disposition = Disposition.INFRASTRUCTURE_FAILURE,
            endToEndMillis = 9_000,
            toolCalls = 0,
          ),
        )
      )

    val markdown = ReportWriter.summaryMarkdown(runSet)

    assertContains(markdown, "| endToEndMillis | 100 / 150 / 200 | 2 |")
    assertContains(markdown, "| toolCalls | 2 / 3 / 4 | 2 |")
  }

  /**
   * A mark the harness does measure but the attempt never produced is "not observed"; "not
   * measured" is reserved for what the harness never measures at all, and mixing the two would tell
   * a reader the harness is blind to a latency it in fact watches for.
   */
  @Test
  fun anUnobservedMarkIsLabelledUnobservedRatherThanUnmeasured() {
    val runSet =
      testRunSet(
        listOf(
          testAttempt("t1", 0, firstStreamedOutputMillis = null, usage = UsageRecord()),
          testAttempt("t1", 1, firstStreamedOutputMillis = null, usage = UsageRecord()),
        )
      )

    val markdown = ReportWriter.summaryMarkdown(runSet)

    assertContains(markdown, "| firstStreamedOutputMillis | $NOT_OBSERVED | 0 |")
    assertContains(
      markdown,
      "| usage.inputTokens | $UNAVAILABLE | 0 |",
      message = "absent token counts mean the server reported none, which is not the same absence",
    )
    val perTask = markdown.substringAfter("## Per task").substringBefore("## Measure spread")
    assertContains(perTask, "| $NOT_OBSERVED | 20 / 20 / 20 |")
    val spread = markdown.substringAfter("## Measure spread").substringBefore("## Held-out")
    assertFalse(NOT_MEASURED in spread, "no measured-but-absent mark reads as unmeasured")
    assertContains(markdown, "- modelPeakMemory: $NOT_MEASURED")
    assertContains(markdown, ReportWriter.LABEL_LEGEND)
  }

  @Test
  fun reportedUsageTokensAreSummarised() {
    val runSet =
      testRunSet(
        listOf(
          testAttempt(
            "t1",
            0,
            usage = UsageRecord(inputTokens = 100, outputTokens = 20, responses = 1),
          ),
          testAttempt(
            "t1",
            1,
            usage = UsageRecord(inputTokens = 300, outputTokens = 60, responses = 1),
          ),
        )
      )

    val markdown = ReportWriter.summaryMarkdown(runSet)

    assertContains(markdown, "| usage.inputTokens | 100 / 200 / 300 | 2 |")
    assertContains(markdown, "| usage.outputTokens | 20 / 40 / 60 | 2 |")
  }
}
