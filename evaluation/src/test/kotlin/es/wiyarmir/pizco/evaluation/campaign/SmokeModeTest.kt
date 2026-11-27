package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.evaluation.TraceEntry
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.model.llama.LlamaCodes
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.io.TempDir

/**
 * The report side of the smoke mode of M4.4 §1.10, which stays after its run path went with the
 * shipped contract (R-387): `campaign report` on a smoke run writes the five integration checks
 * alone. Every case reads a copy of the committed smoke run 1, so nothing is written into the
 * committed directory, and tampers with the copy's records where a check must fail.
 */
class SmokeModeTest {
  @TempDir lateinit var temp: Path

  private val runDir: Path = Paths.get(System.getProperty("smoke.run.dir") ?: "smoke-run-1")
  private val repo: Path = Paths.get(System.getProperty("repo.dir") ?: "..")

  /** A copy of the committed run 1, without its committed `CHECKS.md`. */
  private fun copy(): CampaignStore {
    val out = temp.resolve("run-1")
    runDir.toFile().copyRecursively(out.toFile())
    Files.delete(out.resolve(SmokeChecks.FILE))
    return CampaignStore(out)
  }

  private class Run(val code: Int, val stdout: String, val stderr: String)

  private fun cli(vararg argv: String): Run {
    val stdout = ByteArrayOutputStream()
    val stderr = ByteArrayOutputStream()
    val originalOut = System.out
    val originalErr = System.err
    System.setOut(PrintStream(stdout, true))
    System.setErr(PrintStream(stderr, true))
    return try {
      val code = runCampaign(argv.toList(), emptyMap(), { error("a model was loaded") }, repo)
      Run(code, stdout.toString(), stderr.toString())
    } finally {
      System.setOut(originalOut)
      System.setErr(originalErr)
    }
  }

  private fun checks(store: CampaignStore, attempts: List<CampaignAttempt> = store.attempts()) =
    SmokeChecks.markdown(store.manifest(), attempts, SmokePrompts.read(store.root))

  /** The verdict line `- <key>: <verdict> — …` of one check. */
  private fun verdict(markdown: String, key: String): String {
    val line = markdown.lines().single { it.startsWith("- $key: ") }
    return line.removePrefix("- $key: ").substringBefore(" — ")
  }

  /** The ` - <item>` lines under one check. */
  private fun offending(markdown: String, key: String): List<String> =
    markdown
      .lines()
      .dropWhile { !it.startsWith("- $key: ") }
      .drop(1)
      .takeWhile { it.startsWith("  - ") }
      .map { it.removePrefix("  - ") }

  private fun where(attempt: CampaignAttempt) =
    "${attempt.entry.taskId}/r${attempt.entry.repeat}/${attempt.entry.fileStem()}"

  private val search =
    TraceEntry(
      "run",
      "a1",
      "k1",
      DinnerToolNames.SEARCH,
      buildJsonObject { put("query", "no-such-dish") },
      dispatched = true,
      deduplicated = false,
      outcomeCode = null,
    )

  @Test
  fun smokeModeGradesNothingAndPrintsNoRate() {
    val store = copy()
    val out = store.root

    val manifest = store.manifest()
    assertEquals(CampaignMode.smoke, manifest.mode)
    assertNull(manifest.frozenCommit, "a smoke runs without a freeze")
    for (attempt in store.attempts()) {
      val record = attempt.record
      assertFalse(record.graded, where(attempt))
      assertNull(record.status, where(attempt))
      assertFalse(record.measures.taskSuccess, where(attempt))
      assertEquals(emptyList(), record.predicates, where(attempt))
      assertNull(record.acceptableGrade, where(attempt))
    }

    val report = cli("report", "--out", out.toString())

    assertEquals(0, report.code, report.stderr)
    val markdown = out.resolve(SmokeChecks.FILE).readText()
    assertEquals(runDir.resolve(SmokeChecks.FILE).readText(), markdown, "the committed CHECKS.md")
    assertNull(
      Regex("(?i)\\b(passed|failed|completion|rate|success)\\b").find(markdown),
      markdown,
    )
    for (key in listOf("records", "prompts", "hints", "grammar", "harness")) {
      assertEquals("verified", verdict(markdown, key), markdown)
    }
    assertFalse(out.resolve("SUMMARY.md").exists())
    assertFalse(out.resolve("ARMS.md").exists(), "five contracts, still no ARMS.md")
    assertFalse(out.resolve("packets").exists())
    assertEquals(2, cli("packets", "--out", out.toString()).code)
    assertFalse(out.resolve("packets").exists())
  }

  @Test
  fun checksPrintThePlanCoverage() {
    val store = copy()

    assertEquals(0, cli("report", "--out", store.root.toString()).code)
    val markdown = store.root.resolve(SmokeChecks.FILE).readText()
    val coverage =
      markdown.lines().dropWhile { it != "## Plan coverage" }.drop(2).takeWhile { it.isNotEmpty() }
    assertEquals(
      listOf(
        "- tasks (4): 01-two-quick-for-three, 02-spinach-for-four, 04-pantry-run-save, " +
          "03-moussaka-request",
        "- models: candidate, reference",
        "- cells: all/constrained, all/unconstrained, state_dependent/constrained, " +
          "state_dependent/unconstrained",
        "- contracts: A0, A, B, C, A+B",
        "- repeats: 1",
        "- planned entries: 160",
      ),
      coverage,
    )
  }

  @Test
  fun aSmokeRunIsNeverSelectedOrEstimated() {
    val out = copy().root
    val selection = temp.resolve("selection.md")

    val select = cli("select", "--batch", out.toString(), "--out", selection.toString())
    assertEquals(2, select.code)
    assertContains(select.stderr, "is a smoke run, which is never scored")
    assertFalse(selection.exists())

    val estimate = cli("report", "--out", out.toString(), "--estimate", "tasks=4,repeats=1")
    assertEquals(2, estimate.code)
    assertContains(estimate.stderr, "a smoke run reports CHECKS.md alone")
    assertFalse(out.resolve(SmokeChecks.FILE).exists())
    assertFalse(out.resolve("SUMMARY.md").exists())
  }

  @Test
  fun promptCheckNamesAMissingDescription() {
    val store = copy()
    val recorded = SmokePrompts.read(store.root)
    assertEquals(5 * 4, recorded.size)
    assertTrue(recorded.all { it.missing.isEmpty() }, "$recorded")
    // The run's record of C's query description missing from all four of C's rendered prompts.
    store.root
      .resolve("prompts/checks.json")
      .writeText(
        PizcoJson.encodeToString(
          ListSerializer(PromptCheck.serializer()),
          recorded.map {
            if (it.contract == "C") it.copy(missing = listOf("C/search_recipes.query")) else it
          },
        )
      )

    assertEquals(0, cli("report", "--out", store.root.toString()).code)
    val markdown = store.root.resolve(SmokeChecks.FILE).readText()
    assertEquals("not verified", verdict(markdown, "prompts"), markdown)
    assertEquals(
      ModelRole.entries.flatMap { role ->
        LlamaMode.entries.map { "C/search_recipes.query (${role.name}, ${it.label})" }
      },
      offending(markdown, "prompts"),
    )
  }

  @Test
  fun hintCheckReadsTheSerializedFieldsFromTheTranscript() {
    val store = copy()
    val attempts = store.attempts()
    assertEquals("verified", verdict(checks(store, attempts), "hints"))
    val b = attempts.first { attempt ->
      attempt.entry.contract == "B" &&
        attempt.record.redactedTranscript.any {
          it.role == "tool" && it.text.contains("\"queryMatchedNothing\":true")
        }
    }
    val hint =
      b.record.redactedTranscript.first {
        it.role == "tool" && it.text.contains("\"queryMatchedNothing\":true")
      }
    assertContains(hint.text, "\"matchesWithoutQuery\":")

    // The same B search, its transcript entry lacking one of the two fields.
    val cut =
      b.copy(
        record =
          b.record.copy(
            redactedTranscript =
              b.record.redactedTranscript.map {
                if (it === hint)
                  it.copy(text = it.text.replace(",\"queryMatchedNothing\":true", ""))
                else it
              }
          )
      )
    val markdown = checks(store, attempts.map { if (it === b) cut else it })

    assertEquals("not verified", verdict(markdown, "hints"), markdown)
    assertEquals(listOf(where(b)), offending(markdown, "hints"))
  }

  @Test
  fun aConstrainedV2EnvelopeDecodeReasonFailsTheGrammarCheck() {
    val store = copy()
    val attempts = store.attempts()
    fun malformed(attempt: CampaignAttempt): CampaignAttempt {
      val grades = assertNotNull(attempt.record.grades)
      val responses =
        grades.responses.mapIndexed { i, grade ->
          if (i == 0) grade.copy(decodeReason = LlamaCodes.MALFORMED_ENVELOPE) else grade
        }
      return attempt.copy(record = attempt.record.copy(grades = grades.copy(responses = responses)))
    }
    fun pick(contract: String, grammar: LlamaMode) = attempts.first {
      it.entry.contract == contract &&
        it.entry.model == ModelRole.candidate &&
        it.entry.cell == Cell(Tools.all, grammar)
    }
    fun markdownWith(vararg tampered: CampaignAttempt): String {
      val set = tampered.toSet()
      return checks(store, attempts.map { if (it in set) malformed(it) else it })
    }

    val constrainedB = pick("B", LlamaMode.CONSTRAINED)
    val markdown = markdownWith(constrainedB)
    assertEquals("not verified", verdict(markdown, "grammar"), markdown)
    assertEquals(
      listOf("${where(constrainedB)}: ${LlamaCodes.MALFORMED_ENVELOPE}"),
      offending(markdown, "grammar"),
    )
    // The same reason off the constrained path, or under a version-1 contract, is not this check's.
    val elsewhere =
      markdownWith(pick("B", LlamaMode.UNCONSTRAINED), pick("A0", LlamaMode.CONSTRAINED))
    assertEquals("verified", verdict(elsewhere, "grammar"), elsewhere)
  }

  @Test
  fun aGrammarValidOutOfBoundsProposalDoesNotFailTheGrammarCheck() {
    val store = copy()
    // Every constrained version-2 search refused by schema validation after the grammar shaped it.
    val v2 = setOf("B", "C", "A+B")
    val attempts =
      store.attempts().map { attempt ->
        if (attempt.entry.cell.grammar != LlamaMode.CONSTRAINED || attempt.entry.contract !in v2) {
          attempt
        } else
          attempt.copy(
            record =
              attempt.record.copy(
                trace =
                  attempt.record.trace.map {
                    if (it.toolName != DinnerToolNames.SEARCH) it
                    else it.copy(dispatched = false, outcomeCode = ErrorCodes.INVALID_ARGUMENTS)
                  }
              )
          )
      }
    assertTrue(
      attempts.any { attempt ->
        attempt.entry.contract in v2 &&
          attempt.entry.cell.grammar == LlamaMode.CONSTRAINED &&
          attempt.record.trace.any { it.toolName == DinnerToolNames.SEARCH && !it.dispatched }
      }
    )

    val markdown = checks(store, attempts)
    assertEquals("verified", verdict(markdown, "grammar"), markdown)
  }

  @Test
  fun noConstrainedV2CallLeavesTheGrammarCheckNotVerified() {
    val store = copy()
    val noSearch =
      store.attempts().map { attempt ->
        attempt.copy(
          record =
            attempt.record.copy(
              trace = attempt.record.trace.filter { it.toolName != DinnerToolNames.SEARCH }
            )
        )
      }
    val noCall = checks(store, noSearch)
    assertEquals("not verified", verdict(noCall, "grammar"), noCall)

    // Calls made only off the constrained path, or only under version 1, do not verify it either.
    val attempts = noSearch.map { attempt ->
      val unconstrainedB =
        attempt.entry.contract == "B" && attempt.entry.cell.grammar == LlamaMode.UNCONSTRAINED
      val constrainedA0 =
        attempt.entry.contract == "A0" && attempt.entry.cell.grammar == LlamaMode.CONSTRAINED
      if (!unconstrainedB && !constrainedA0) attempt
      else attempt.copy(record = attempt.record.copy(trace = listOf(search)))
    }
    val markdown = checks(store, attempts)
    assertEquals("not verified", verdict(markdown, "grammar"), markdown)
  }

  @Test
  fun aHarnessDefectOrAnUnstatedBudgetFailsItsCheck() {
    val store = copy()
    val attempts = store.attempts()
    val defect = attempts[0]
    val unstated = attempts[1]
    val markdown =
      checks(
        store,
        attempts.map {
          when (it) {
            defect -> it.copy(record = it.record.copy(disposition = Disposition.HARNESS_DEFECT))
            unstated ->
              it.copy(record = it.record.copy(budgets = it.record.budgets.copy(maxRepairs = null)))
            else -> it
          }
        },
      )

    assertEquals("not verified", verdict(markdown, "harness"), markdown)
    assertEquals(listOf(where(defect)), offending(markdown, "harness"))
    assertEquals("not verified", verdict(markdown, "records"), markdown)
    assertEquals(listOf("${where(unstated)}: budgets"), offending(markdown, "records"))
  }
}
