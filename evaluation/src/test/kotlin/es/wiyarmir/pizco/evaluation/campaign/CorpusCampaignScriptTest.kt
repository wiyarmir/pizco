package es.wiyarmir.pizco.evaluation.campaign

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.io.path.exists
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * `evaluation/corpus-campaign.sh` itself, through its dry run, from the repository root where a
 * maintainer runs it. The dry run still verifies both model hashes and reads `campaign.json`: those
 * are the decisions the script makes, and the ones this asserts.
 */
class CorpusCampaignScriptTest {
  @TempDir lateinit var temp: Path

  private val repo = File(System.getProperty("repo.dir") ?: "..")

  private class Run(val code: Int, val stdout: List<String>, val stderr: String)

  private val candidate by lazy { model("candidate.gguf", "candidate weights") }
  private val reference by lazy { model("reference.gguf", "reference weights") }

  private val out
    get() = temp.resolve("campaign")

  private fun model(name: String, content: String): Path =
    temp.resolve(name).also { it.writeBytes(content.encodeToByteArray()) }

  private fun sha256(path: Path): String =
    MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)).joinToString("") {
      "%02x".format(it)
    }

  private fun valid(): Map<String, String> =
    mapOf(
      "PIZCO_OUT" to out.toString(),
      "PIZCO_CANDIDATE" to candidate.toString(),
      "PIZCO_REFERENCE" to reference.toString(),
      "PIZCO_CANDIDATE_SHA256" to sha256(candidate),
      "PIZCO_REFERENCE_SHA256" to sha256(reference),
    )

  private fun dryRun(env: Map<String, String> = valid()): Run {
    val process =
      ProcessBuilder("bash", "evaluation/corpus-campaign.sh")
        .directory(repo)
        .apply {
          environment().keys.removeAll { it.startsWith("PIZCO_") }
          environment()["PIZCO_DRY_RUN"] = "1"
          environment().putAll(env)
        }
        .start()
    val stdout = process.inputStream.bufferedReader().readText()
    val stderr = process.errorStream.bufferedReader().readText()
    return Run(process.waitFor(), stdout.trim().lines().filter { it.isNotBlank() }, stderr)
  }

  private fun deadlineOf(line: String): Instant? =
    Regex("--deadline (\\S+)").find(line)?.groupValues?.get(1)?.let(Instant::parse)

  @Test
  fun freshStartPassesADeadlineFortyEightHoursAhead() {
    val before = Instant.now().truncatedTo(ChronoUnit.SECONDS)
    val run = dryRun()
    val after = Instant.now()

    assertEquals(0, run.code, run.stderr)
    val campaign = run.stdout.first()
    assertTrue(campaign.startsWith("campaign --corpus evaluation/corpus-v1 --out $out "), campaign)
    assertContains(campaign, "--candidate $candidate --reference $reference")
    val deadline = assertNotNull(deadlineOf(campaign), campaign)
    val hours48 = Duration.ofHours(48)
    assertTrue(
      deadline >= before + hours48 && deadline <= after + hours48,
      "$deadline is 48 h after the start",
    )
    assertFalse(out.exists(), "a dry run writes nothing")
  }

  @Test
  fun resumePassesNoDeadline() {
    Files.createDirectories(out)
    out.resolve("campaign.json").writeText("{}")

    val run = dryRun()

    assertEquals(0, run.code, run.stderr)
    assertNull(deadlineOf(run.stdout.first()), "the stored deadline applies: ${run.stdout}")
  }

  @Test
  fun missingOutIsRefused() {
    val run = dryRun(valid() - "PIZCO_OUT")

    assertEquals(2, run.code)
    assertContains(run.stderr, "PIZCO_OUT is required")
    assertEquals(emptyList(), run.stdout, "nothing runs, and no directory is derived from the date")
  }

  @Test
  fun missingReferenceIsRefused() {
    val run = dryRun(valid() - "PIZCO_REFERENCE")

    assertEquals(2, run.code)
    assertContains(run.stderr, "PIZCO_REFERENCE is required")
    assertEquals(emptyList(), run.stdout)
  }

  @Test
  fun hashMismatchIsRefusedBeforeAnything() {
    val run = dryRun(valid() + ("PIZCO_CANDIDATE_SHA256" to "0".repeat(64)))

    assertEquals(2, run.code)
    assertContains(run.stderr, "sha256 mismatch for $candidate")
    assertEquals(emptyList(), run.stdout, "no command is issued for weights that do not match")
  }

  @Test
  fun reportFollowsTheRun() {
    val run = dryRun()

    assertEquals(0, run.code, run.stderr)
    assertEquals(2, run.stdout.size, run.stdout.toString())
    assertTrue(run.stdout[0].startsWith("campaign --corpus "))
    assertEquals("campaign report --out $out", run.stdout[1])
  }
}
