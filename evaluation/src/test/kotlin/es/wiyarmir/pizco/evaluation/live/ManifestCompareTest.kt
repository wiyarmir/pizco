package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.evaluation.ReportJson
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.elementNames

/**
 * The manifest gate of M2.2 §5: a comparison is a controlled comparison or it is refused, and a
 * refusal names the fields that broke it.
 */
class ManifestCompareTest {

  private val reference = ModelRecord("qwen3.8:27b-mlx", digest = "aaa")
  private val candidate = ModelRecord("qwen3.5:9b-mlx", digest = "bbb")

  private fun set(
    model: ModelRecord = reference,
    variant: Variant = Variant.ALL_TOOLS,
    adapterIdentity: String = "openai-chat",
    taskDirHash: String = "task-hash-1",
    instructionsHash: String = "instructions-hash-1",
    budgets: BudgetRecord = BudgetRecord(8, 12, 60_000),
    attempts: List<AttemptRecord> =
      listOf(
        testAttempt("t1", 0, AttemptStatus.PASSED, model = model, variant = variant),
        testAttempt("t1", 1, AttemptStatus.FAILED, model = model, variant = variant),
        testAttempt(
          "t2",
          0,
          AttemptStatus.HUMAN_REVIEW,
          model = model,
          variant = variant,
          category = TaskCategory.ambiguous,
        ),
      ),
  ): RunSet =
    testRunSet(
      attempts,
      manifest =
        testManifest(
          model = model,
          variant = variant,
          adapterIdentity = adapterIdentity,
          taskDirHash = taskDirHash,
          instructionsHash = instructionsHash,
          budgets = budgets,
        ),
    )

  @Test
  fun setsDifferingOnlyInTheModelCompareUnderTheModelDimension() {
    val result =
      ReportWriter.compare(
        listOf(
          set(model = reference, adapterIdentity = "openai-chat:aaa"),
          set(model = candidate, adapterIdentity = "openai-chat:bbb"),
        ),
        CompareDimension.model,
        allowIncompatible = false,
      )

    val ok = assertIs<CompareResult.Ok>(result)
    assertContains(ok.markdown, "# Comparison by model")
    assertContains(ok.markdown, "qwen3.8:27b-mlx")
    assertContains(ok.markdown, "qwen3.5:9b-mlx")
    assertContains(ok.markdown, "## Dispositions")
    assertContains(ok.markdown, "## Medians")
    assertContains(ok.markdown, "three repeats; counts and spread only, no statistical claims")
  }

  @Test
  fun theSamePairUnderTheVariantDimensionIsIncompatibleAndNamesTheModel() {
    val result =
      ReportWriter.compare(
        listOf(set(model = reference), set(model = candidate)),
        CompareDimension.variant,
        allowIncompatible = false,
      )

    val incompatible = assertIs<CompareResult.Incompatible>(result)
    assertEquals(listOf("model"), incompatible.differingFields)
    assertEquals(null, incompatible.markdown)
  }

  @Test
  fun aBudgetChangeWithIdenticalTaskHashesIsRefused() {
    val result =
      ReportWriter.compare(
        listOf(
          set(model = reference),
          set(model = candidate, budgets = BudgetRecord(16, 12, 60_000)),
        ),
        CompareDimension.model,
        allowIncompatible = false,
      )

    val incompatible = assertIs<CompareResult.Incompatible>(result)
    assertEquals(listOf("budgets"), incompatible.differingFields)
  }

  @Test
  fun anInstructionsHashChangeIsRefused() {
    val result =
      ReportWriter.compare(
        listOf(
          set(model = reference),
          set(model = candidate, instructionsHash = "instructions-hash-2"),
        ),
        CompareDimension.model,
        allowIncompatible = false,
      )

    val incompatible = assertIs<CompareResult.Incompatible>(result)
    assertEquals(listOf("instructionsHash"), incompatible.differingFields)
  }

  @Test
  fun aTaskDirHashMismatchIsIncompatibleUnderEveryDimension() {
    for (dimension in CompareDimension.entries) {
      val result =
        ReportWriter.compare(
          listOf(set(), set(variant = Variant.STATE_DEPENDENT_TOOLS, taskDirHash = "task-hash-2")),
          dimension,
          allowIncompatible = false,
        )

      val incompatible = assertIs<CompareResult.Incompatible>(result)
      assertContains(incompatible.differingFields, "taskDirHash")
    }
  }

  @Test
  fun allowIncompatibleProducesTheLabelledDocument() {
    val result =
      ReportWriter.compare(
        listOf(
          set(model = reference),
          set(model = candidate, instructionsHash = "instructions-hash-2"),
        ),
        CompareDimension.model,
        allowIncompatible = true,
      )

    val incompatible = assertIs<CompareResult.Incompatible>(result)
    val markdown = ReportWriter.compareMarkdown(incompatible)
    assertTrue(markdown.startsWith(ReportWriter.INCOMPATIBLE_HEADING))
    assertContains(markdown, "- instructionsHash")
    assertContains(markdown, "## Per task")
  }

  @Test
  fun aRefusalWithoutMarkdownStillNamesItsFields() {
    val refused =
      ReportWriter.compare(
        listOf(set(model = reference), set(model = candidate)),
        CompareDimension.variant,
        allowIncompatible = false,
      )

    val text = ReportWriter.compareMarkdown(refused)

    assertContains(text, "Comparison refused")
    assertContains(text, "- model")
    assertFalse(ReportWriter.INCOMPATIBLE_HEADING in text)
  }

  @Test
  fun variantsOfTheSameModelCompareUnderTheVariantDimension() {
    val result =
      ReportWriter.compare(
        listOf(set(), set(variant = Variant.STATE_DEPENDENT_TOOLS)),
        CompareDimension.variant,
        allowIncompatible = false,
      )

    val ok = assertIs<CompareResult.Ok>(result)
    assertContains(ok.markdown, "| ALL_TOOLS | STATE_DEPENDENT_TOOLS |")
  }

  @Test
  fun aBaselineSetRestrictsTheComparisonToItsApplicableSubset() {
    val baseline =
      set(
        model = ModelRecord("not used (baseline)"),
        variant = Variant.BASELINE,
        adapterIdentity = "deterministic-baseline",
        attempts =
          listOf(
            testAttempt("t1", 0, AttemptStatus.PASSED, variant = Variant.BASELINE),
            // `t2` declares no baseline block: it is retained as unsupported, not compared.
            testAttempt(
              "t2",
              0,
              status = null,
              disposition = Disposition.UNSUPPORTED_CAPABILITY,
              variant = Variant.BASELINE,
              category = TaskCategory.ambiguous,
            ),
          ),
      )

    val result = ReportWriter.compare(listOf(set(), baseline), CompareDimension.variant, false)

    val ok = assertIs<CompareResult.Ok>(result)
    assertContains(ok.markdown, ReportWriter.BASELINE_INTENT)
    assertContains(ok.markdown, ReportWriter.BASELINE_SUBSET_NOTE)
    val perTask = ok.markdown.substringAfter("## Per task").substringBefore("## Medians")
    assertContains(perTask, "| t1 |")
    assertFalse("| t2 |" in perTask, "tasks outside the baseline-applicable subset are excluded")
  }

  @Test
  fun aBaselineDoesNotExcuseTwoServedSetsFromTheIdenticalModelRule() {
    val baseline =
      set(
        model = ModelRecord("not used (baseline)"),
        variant = Variant.BASELINE,
        adapterIdentity = "deterministic-baseline",
        attempts = listOf(testAttempt("t1", 0, AttemptStatus.PASSED, variant = Variant.BASELINE)),
      )
    val served = set(model = reference, variant = Variant.ALL_TOOLS)
    val other = set(model = candidate, variant = Variant.STATE_DEPENDENT_TOOLS)

    val result =
      ReportWriter.compare(
        listOf(baseline, served, other),
        CompareDimension.variant,
        allowIncompatible = false,
      )

    val incompatible = assertIs<CompareResult.Incompatible>(result)
    assertEquals(listOf("model"), incompatible.differingFields)
  }

  @Test
  fun aBaselineAndOneServedSetStillCompare() {
    val baseline =
      set(
        model = ModelRecord("not used (baseline)"),
        variant = Variant.BASELINE,
        adapterIdentity = "deterministic-baseline",
        attempts = listOf(testAttempt("t1", 0, AttemptStatus.PASSED, variant = Variant.BASELINE)),
      )

    val result =
      ReportWriter.compare(
        listOf(baseline, set(model = reference)),
        CompareDimension.variant,
        allowIncompatible = false,
      )

    assertIs<CompareResult.Ok>(result)
  }

  @OptIn(ExperimentalSerializationApi::class)
  @Test
  fun theGateCoversEveryFieldOfTheManifest() {
    val a = testManifest()
    val b =
      Manifest(
        catalogueId = "dinner-v2",
        taskDirHash = "task-hash-2",
        instructionsHash = "instructions-hash-2",
        budgets = BudgetRecord(16, 24, 120_000),
        repeats = 5,
        samplingSchedule = SamplingSchedule(0.7, 99),
        classifierVersion = "clarification-shapes-2",
        pizcoCommit = "cafebabe",
        adapterModuleVersion = "0.2.0",
        adapterIdentity = "openai-chat-2",
        variant = Variant.STATE_DEPENDENT_TOOLS,
        model = candidate,
        hardware = testHardware.copy(arch = "x86_64"),
        loadConditionPolicy = "every attempt is warm",
      )
    val sets = listOf(testRunSet(emptyList(), a), testRunSet(emptyList(), b))

    // Neither set is a baseline, so the only fields the gate may drop are the dimension's own.
    val byModel =
      assertIs<CompareResult.Incompatible>(
        ReportWriter.compare(sets, CompareDimension.model, allowIncompatible = false)
      )
    val byVariant =
      assertIs<CompareResult.Incompatible>(
        ReportWriter.compare(sets, CompareDimension.variant, allowIncompatible = false)
      )

    val expected = Manifest.serializer().descriptor.elementNames.toSet()
    assertEquals(expected, ReportWriter.manifestFields.toSet())
    assertEquals(
      expected,
      (byModel.differingFields + byVariant.differingFields).toSet(),
      "a manifest field the gate does not compare is a comparison it cannot refuse",
    )
    assertEquals(expected - setOf("model", "adapterIdentity"), byModel.differingFields.toSet())
    assertEquals(expected - setOf("variant"), byVariant.differingFields.toSet())

    // The mode dimension exempts the adapter identity, which names the mode, and nothing else:
    // the serving configuration's own `mode` key is exempted inside `model`, not by dropping it.
    val byMode =
      assertIs<CompareResult.Incompatible>(
        ReportWriter.compare(sets, CompareDimension.mode, allowIncompatible = false)
      )
    assertEquals(expected - setOf("adapterIdentity"), byMode.differingFields.toSet())
  }

  // -- the mode dimension (design §6.1) ------------------------------------------------------

  private fun llamaServingConfig(mode: String, nCtx: Int = 4096): String =
    """{"backend":"metal","engine":"$LLAMA_ENGINE","engineBuild":"b10978","mode":"$mode",""" +
      """"modelSha256":"b139","nCtx":$nCtx,"templateFamily":"chatml"}"""

  private fun llamaSet(mode: LlamaMode, nCtx: Int = 4096): RunSet =
    testRunSet(
      attempts =
        listOf(
          testAttempt("t1", 0, AttemptStatus.PASSED),
          testAttempt("t2", 0, AttemptStatus.FAILED),
        ),
      manifest =
        testManifest(
          model =
            ModelRecord(
              "Qwen3-1.7B-Q4_K_M.gguf",
              digest = "b139",
              servingConfig = llamaServingConfig(mode.label, nCtx),
            ),
          adapterIdentity = "llama:b139949c5bd7:${mode.label}",
        ),
      constrainedGeneration = mode.label,
    )

  @Test
  fun twoLlamaSetsDifferingOnlyInTheModeCompareUnderTheModeDimension() {
    val result =
      ReportWriter.compare(
        listOf(llamaSet(LlamaMode.CONSTRAINED), llamaSet(LlamaMode.UNCONSTRAINED)),
        CompareDimension.mode,
        allowIncompatible = false,
      )

    val ok = assertIs<CompareResult.Ok>(result)
    assertContains(ok.markdown, "# Comparison by mode")
    assertContains(ok.markdown, "constrained")
    assertContains(ok.markdown, "unconstrained")
  }

  @Test
  fun theSameLlamaPairUnderTheVariantDimensionIsRefused() {
    val incompatible =
      assertIs<CompareResult.Incompatible>(
        ReportWriter.compare(
          listOf(llamaSet(LlamaMode.CONSTRAINED), llamaSet(LlamaMode.UNCONSTRAINED)),
          CompareDimension.variant,
          allowIncompatible = false,
        )
      )

    assertEquals(setOf("adapterIdentity", "model"), incompatible.differingFields.toSet())
  }

  @Test
  fun aContextChangeInsideALlamaServingConfigIsRefusedEvenUnderTheModeDimension() {
    val incompatible =
      assertIs<CompareResult.Incompatible>(
        ReportWriter.compare(
          listOf(
            llamaSet(LlamaMode.CONSTRAINED, nCtx = 4096),
            llamaSet(LlamaMode.UNCONSTRAINED, nCtx = 8192),
          ),
          CompareDimension.mode,
          allowIncompatible = false,
        )
      )

    assertEquals(
      listOf("model"),
      incompatible.differingFields,
      "the mode key is exempt; every other engine setting stays under the gate",
    )
  }

  @Test
  fun aLlamaServingConfigSurvivesTheOllamaProjectionWhole() {
    val stored = llamaServingConfig("constrained")

    assertEquals(stored, projectedServingConfig(stored))
    val projected = projectedServingConfig(stored, CompareDimension.mode)
    assertTrue("\"mode\":" !in projected, "the mode dimension drops the mode key: $projected")
    assertContains(projected, "\"modelSha256\":")
    assertContains(projected, "\"nCtx\":")
  }

  // -- the committed run sets ---------------------------------------------------------------

  private val reportsDir: Path = Paths.get(System.getProperty("reports.dir") ?: "reports")

  private fun committed(name: String): RunSet =
    ReportJson.decodeFromString(
      RunSet.serializer(),
      reportsDir.resolve(name).resolve("runset.json").readText(),
    )

  private fun committedVariantPair(reference: String, stateDependent: String) {
    val result =
      ReportWriter.compare(
        listOf(committed(reference), committed(stateDependent)),
        CompareDimension.variant,
        allowIncompatible = false,
      )

    assertIs<CompareResult.Ok>(
      result,
      "the committed sets differ only in the resident allocation their manifests recorded",
    )
  }

  @Test
  fun theCommittedReferenceVariantSetsCompareOnTheCurrentStableFields() {
    committedVariantPair(
      "2026-09-10-qwen3.8-27b-all",
      "2026-09-10-qwen3.8-27b-state-dependent",
    )
  }

  @Test
  fun theCommittedCandidateVariantSetsCompareOnTheCurrentStableFields() {
    committedVariantPair(
      "2026-09-10-qwen3.5-9b-all",
      "2026-09-10-qwen3.5-9b-state-dependent",
    )
  }

  @Test
  fun theCommittedModelComparisonIsUnaffectedByTheProjection() {
    val result =
      ReportWriter.compare(
        listOf(committed("2026-09-10-qwen3.8-27b-all"), committed("2026-09-10-qwen3.5-9b-all")),
        CompareDimension.model,
        allowIncompatible = false,
      )

    assertIs<CompareResult.Ok>(result)
  }

  @Test
  fun aQuantisationChangeInsideTheServingConfigIsStillRefused() {
    fun servingConfig(quantisation: String) =
      """{"details":{"quantization_level":"$quantisation"},"name":"qwen3.8:27b-mlx"}"""
    val nvfp4 = reference.copy(servingConfig = servingConfig("nvfp4"))
    val q8 = reference.copy(servingConfig = servingConfig("Q8_0"))

    val result =
      ReportWriter.compare(
        listOf(set(model = nvfp4), set(model = q8, variant = Variant.STATE_DEPENDENT_TOOLS)),
        CompareDimension.variant,
        allowIncompatible = false,
      )

    val incompatible = assertIs<CompareResult.Incompatible>(result)
    assertEquals(listOf("model"), incompatible.differingFields)
  }

  @Test
  fun fewerThanTwoRunSetsIsIncompatibleRatherThanAThrow() {
    val result =
      ReportWriter.compare(listOf(set()), CompareDimension.model, allowIncompatible = true)

    val incompatible = assertIs<CompareResult.Incompatible>(result)
    assertEquals(listOf(ReportWriter.FEWER_THAN_TWO), incompatible.differingFields)
    assertEquals(null, incompatible.markdown)
  }

  @Test
  fun heldOutTasksStayInTheirOwnComparisonSection() {
    val open = testAttempt("open-1", 0, AttemptStatus.PASSED)
    val frozen = testAttempt("frozen-1", 0, AttemptStatus.FAILED, heldOut = true)
    val result =
      ReportWriter.compare(
        listOf(
          set(model = reference, attempts = listOf(open, frozen)),
          set(
            model = candidate,
            attempts =
              listOf(
                testAttempt("open-1", 0, AttemptStatus.FAILED, model = candidate),
                testAttempt("frozen-1", 0, AttemptStatus.PASSED, model = candidate, heldOut = true),
              ),
          ),
        ),
        CompareDimension.model,
        allowIncompatible = false,
      )

    val ok = assertIs<CompareResult.Ok>(result)
    val main = ok.markdown.substringBefore("## Held-out tasks")
    val held = ok.markdown.substringAfter("## Held-out tasks")
    assertContains(main, "| open-1 |")
    assertFalse("| frozen-1 |" in main)
    assertContains(held, "| frozen-1 |")
    assertFalse("| open-1 |" in held)
  }
}
