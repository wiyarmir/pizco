package es.wiyarmir.pizco.evaluation.live

import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `evaluation/desktop-llama.sh` itself, through its dry run.
 *
 * The mode order alternates per repeat and the held-out gate is the script's, because the runner
 * takes one mode and one engine per run set (R-168/R-169); so the script is where those two rules
 * live, and it is the script this asserts rather than a Kotlin restatement of it.
 */
class DesktopLlamaScriptTest {

  private val repo = File(System.getProperty("repo.dir") ?: "..")

  private class Run(val code: Int, val stdout: List<String>, val stderr: String)

  private fun dryRun(vararg env: Pair<String, String>): Run {
    return dryRunIn("out", *env)
  }

  private fun dryRunIn(outRoot: String, vararg env: Pair<String, String>): Run {
    val process =
      ProcessBuilder("bash", "evaluation/desktop-llama.sh")
        .directory(repo)
        .apply {
          environment()["PIZCO_DRY_RUN"] = "1"
          environment()["PIZCO_LLAMA_MODEL"] = "/models/pinned.gguf"
          environment()["PIZCO_OUT_ROOT"] = outRoot
          environment().remove("PIZCO_FROZEN_COMMIT")
          environment().remove("PIZCO_PARTITION")
          environment().remove("PIZCO_RUN_LABEL")
          for ((key, value) in env) environment()[key] = value
        }
        .start()
    val stdout = process.inputStream.bufferedReader().readText()
    val stderr = process.errorStream.bufferedReader().readText()
    return Run(process.waitFor(), stdout.trim().lines().filter { it.isNotBlank() }, stderr)
  }

  private fun head(): String =
    ProcessBuilder("git", "rev-parse", "HEAD")
      .directory(repo)
      .start()
      .inputStream
      .bufferedReader()
      .readText()
      .trim()

  private fun modeOrder(lines: List<String>, partition: String): List<Pair<String, String>> =
    lines
      .filter { it.startsWith("live ") && "--partition $partition " in it }
      .map { line ->
        val mode = Regex("--mode (\\S+)").find(line)!!.groupValues[1]
        val seedBase = Regex("--seed-base (\\S+)").find(line)!!.groupValues[1]
        mode to seedBase
      }

  @Test
  fun theDevelopmentPartitionRunsBothModesPerRepeatWithTheOrderAlternating() {
    val run = dryRun()

    assertEquals(0, run.code, run.stderr)
    assertEquals(
      listOf(
        "constrained" to "1",
        "unconstrained" to "1",
        "unconstrained" to "2",
        "constrained" to "2",
        "constrained" to "3",
        "unconstrained" to "3",
      ),
      modeOrder(run.stdout, "development"),
      "repeat 1 runs constrained first, repeat 2 the reverse, and the seed base carries the repeat",
    )
  }

  @Test
  fun everyRunSetRunsOneRepeatOfOneModeAndTheComparisonIsPerRepeat() {
    val run = dryRun()

    val live = run.stdout.filter { it.startsWith("live ") }
    assertTrue(live.all { "--repeats 1" in it }, "each invocation is one repeat of one mode")
    assertTrue(live.all { "--adapter llama" in it && "--tasks evaluation/tasks" in it })

    val comparisons = run.stdout.filter { it.startsWith("compare ") }
    assertEquals(3, comparisons.size, "one mode comparison per repeat")
    assertTrue(comparisons.all { "--dimension mode" in it })
    assertContains(comparisons.first(), "constrained-r1")
    assertContains(comparisons.first(), "unconstrained-r1")
  }

  @Test
  fun theHeldOutPartitionDoesNotRunWithoutAFrozenCommit() {
    val run = dryRun()

    assertEquals(emptyList(), modeOrder(run.stdout, "held-out"))
    assertContains(run.stderr, "PIZCO_FROZEN_COMMIT is not set")
  }

  @Test
  fun theHeldOutPartitionRunsOnlyWhenTheFrozenCommitIsTheCheckedOutOne() {
    val run = dryRun("PIZCO_FROZEN_COMMIT" to head())

    assertEquals(0, run.code, run.stderr)
    assertEquals(
      listOf(
        "constrained" to "1",
        "unconstrained" to "1",
        "unconstrained" to "2",
        "constrained" to "2",
        "constrained" to "3",
        "unconstrained" to "3",
      ),
      modeOrder(run.stdout, "held-out"),
      "the held-out partition runs the same schedule as the development one",
    )
    assertContains(run.stderr, "frozen at ${head()}")
  }

  @Test
  fun aFrozenCommitThatIsNotHeadRefusesTheHeldOutPartitionAndFails() {
    val run = dryRun("PIZCO_FROZEN_COMMIT" to "0000000000000000000000000000000000000000")

    assertEquals(1, run.code, "a stale freeze is a failure, not a silent skip")
    assertEquals(
      emptyList(),
      run.stdout,
      "the freeze is decided before the development half runs, not after 84 attempts",
    )
    assertContains(run.stderr, "held-out partition refused")
    assertContains(run.stderr, head())
  }

  @Test
  fun aPartitionDirectoryThatAlreadyHoldsFilesIsRefusedBeforeAnythingRuns() {
    val outRoot = createTempDirectory()
    val occupied = File(outRoot, "${today()}-desktop-llama/development/constrained-r1")
    occupied.mkdirs()
    File(occupied, "runset.json").writeText("{}")

    val run = dryRunIn(outRoot.absolutePath)

    assertEquals(1, run.code, "a run set directory that already holds records is another run's")
    assertEquals(emptyList(), run.stdout, "nothing is invoked before the refusal")
    assertContains(run.stderr, "already holds files")
    assertContains(run.stderr, "PIZCO_RUN_LABEL")

    val labelled = dryRunIn(outRoot.absolutePath, "PIZCO_RUN_LABEL" to "run2")
    assertEquals(0, labelled.code, labelled.stderr)
    assertTrue(
      labelled.stdout
        .filter { it.startsWith("live ") }
        .all { "${today()}-desktop-llama-run2/development/" in it },
      "the label gives a deliberate second run a directory of its own",
    )
  }

  @Test
  fun theHeldOutPartitionCanBeRunAloneAgainstAnExistingDevelopmentDirectory() {
    val run = dryRun("PIZCO_PARTITION" to "held-out", "PIZCO_FROZEN_COMMIT" to head())

    assertEquals(0, run.code, run.stderr)
    assertEquals(
      emptyList(),
      modeOrder(run.stdout, "development"),
      "the development half is not re-run",
    )
    assertEquals(
      listOf(
        "constrained" to "1",
        "unconstrained" to "1",
        "unconstrained" to "2",
        "constrained" to "2",
        "constrained" to "3",
        "unconstrained" to "3",
      ),
      modeOrder(run.stdout, "held-out"),
    )
    val comparisons = run.stdout.filter { it.startsWith("compare ") }
    assertEquals(3, comparisons.size, "one mode comparison per repeat, all of them held-out")
    assertTrue(comparisons.all { "/held-out/" in it && "/development/" !in it })
  }

  @Test
  fun theHeldOutPartitionAloneStillRequiresAFrozenCommit() {
    val run = dryRun("PIZCO_PARTITION" to "held-out")

    assertEquals(1, run.code, "a held-out run that was asked for and did not happen is a failure")
    assertEquals(emptyList(), run.stdout)
    assertContains(run.stderr, "held-out partition refused")
    assertContains(run.stderr, "PIZCO_FROZEN_COMMIT is not set")
  }

  @Test
  fun theDevelopmentPartitionCanBeRunAloneEvenUnderAFrozenCommit() {
    val run = dryRun("PIZCO_PARTITION" to "development", "PIZCO_FROZEN_COMMIT" to head())

    assertEquals(0, run.code, run.stderr)
    assertEquals(emptyList(), modeOrder(run.stdout, "held-out"))
    assertEquals(6, modeOrder(run.stdout, "development").size)
  }

  private fun today(): String = LocalDate.now(ZoneOffset.UTC).toString()

  private fun createTempDirectory(): File =
    File.createTempFile("desktop-llama-script", "").let {
      it.delete()
      it.mkdirs()
      it.deleteOnExit()
      it
    }
}
