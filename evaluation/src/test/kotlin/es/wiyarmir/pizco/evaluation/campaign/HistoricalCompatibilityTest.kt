package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.ReportJson
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import es.wiyarmir.pizco.evaluation.corpus.CorpusFiles
import es.wiyarmir.pizco.evaluation.live.line
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * M4.4 §1.8: the new optional fields change nothing the committed 2026-11-25 campaigns recorded.
 * The expected hashes are the recorded ones and are never adjusted to the code.
 */
class HistoricalCompatibilityTest {
  private val reportsDir: Path = Paths.get(System.getProperty("reports.dir") ?: "reports")
  private val corpusDir: Path = Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1")
  private val tasksDir: Path = Paths.get(System.getProperty("tasks.dir") ?: "tasks")

  private fun manifest(dir: String): CampaignManifest =
    ReportJson.decodeFromString(
      CampaignManifest.serializer(),
      reportsDir.resolve(dir).resolve("campaign.json").readText(),
    )

  @Test
  fun corpusV1HashIsUnchanged() {
    val recorded = "e7580d01a31e48370727480944f403ac1abd50f88cae2afc51a339dda854ecca"
    assertEquals(recorded, corpusHash(CorpusFiles.loadAll(corpusDir)))
    assertEquals(recorded, manifest("2026-11-25-corpus-v1-eval-1").corpusHash)
  }

  @Test
  fun developmentBenchmarkHashesAreUnchanged() {
    val recorded = "bbd213a5025cab7e8cc073c8c8fc850aa3f01ef4d89d7b80c314e95e75b7e5f3"
    assertEquals(recorded, corpusHash(ScenarioFiles.loadAll(tasksDir).filterNot { it.heldOut }))
    for (dir in
      listOf(
        "2026-11-25-development-benchmark-eval-1",
        "2026-11-25-development-benchmark-eval-1-scoping",
      )) {
      assertEquals(recorded, manifest(dir).corpusHash, dir)
    }
  }

  @Test
  fun legacyManifestAndAttemptDecodeWithNewFieldsNotRecorded() {
    val eval1 = reportsDir.resolve("2026-11-25-corpus-v1-eval-1")
    val budgets = manifest(eval1.fileName.toString()).budgets
    assertNull(budgets.maxRepairs)
    assertNull(budgets.maxOutputTokens)
    assertContains(budgets.line(), "maxRepairs not recorded")
    assertContains(budgets.line(), "maxOutputTokens not recorded")

    val attempt =
      ReportJson.decodeFromString(
        CampaignAttempt.serializer(),
        eval1
          .resolve("attempts/01-quick-trio-for-two/r1/candidate-all-constrained.json")
          .readText(),
      )
    assertNull(attempt.record.adapterFailureCode)
    assertNull(attempt.record.budgets.maxRepairs)
  }
}
