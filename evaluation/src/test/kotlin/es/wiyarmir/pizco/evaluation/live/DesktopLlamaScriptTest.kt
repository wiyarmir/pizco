package es.wiyarmir.pizco.evaluation.live

import java.io.File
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
    val process =
      ProcessBuilder("bash", "evaluation/desktop-llama.sh")
        .directory(repo)
        .apply {
          environment()["PIZCO_DRY_RUN"] = "1"
          environment()["PIZCO_LLAMA_MODEL"] = "/models/pinned.gguf"
          environment()["PIZCO_OUT_ROOT"] = "out"
          environment().remove("PIZCO_FROZEN_COMMIT")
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
    assertEquals(emptyList(), modeOrder(run.stdout, "held-out"))
    assertContains(run.stderr, "held-out partition refused")
    assertContains(run.stderr, head())
  }
}
