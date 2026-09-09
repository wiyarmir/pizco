package es.wiyarmir.pizco.examples.dinner

import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.test.runTest

class FilePlanRepositoryProcessTest {

  private fun launchChild(dir: String, mode: String, stderrFile: File): Process =
    ProcessBuilder(
        Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
        "-cp",
        System.getProperty("java.class.path"),
        "es.wiyarmir.pizco.examples.dinner.FilePlanRepositoryChildMain",
        dir,
        mode,
      )
      .redirectErrorStream(false)
      .redirectError(stderrFile)
      .start()

  /**
   * Waits up to 60s for [process] to exit. Stderr is redirected to a file by the caller (via
   * [launchChild]) rather than read from the process's stderr pipe here, so this wait is not masked
   * by [java.io.InputStream.readBytes] blocking to EOF before the timeout is reached.
   */
  private fun awaitChild(process: Process, stderrFile: File): Int {
    val exited = process.waitFor(60, TimeUnit.SECONDS)
    val stderr = stderrFile.readText()
    if (!exited) {
      process.destroyForcibly()
      fail("child process timed out after 60s; stderr: $stderr")
    }
    return process.exitValue()
  }

  @Test
  fun childProcessCommitIsVisibleAfterExit() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo-process")
    val stderrFile = Files.createTempFile("child-stderr", ".log").toFile()
    val process = launchChild(dir.toString(), "commit", stderrFile)
    val exitCode = awaitChild(process, stderrFile)
    assertEquals(0, exitCode, "child stderr: ${stderrFile.readText()}")

    val repository = FilePlanRepository.open(dir)
    try {
      val plan = repository.get("child-plan")
      assertEquals(1, plan?.revision)
      assertEquals(1, repository.ledger().size)
      assertEquals("child-key", repository.ledger().single().idempotencyKey)
    } finally {
      repository.close()
    }
  }

  @Test
  fun childCannotOpenWhileParentHoldsLock() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo-process")
    val repository = FilePlanRepository.open(dir)
    try {
      val stderrFile = Files.createTempFile("child-stderr", ".log").toFile()
      val process = launchChild(dir.toString(), "open-only", stderrFile)
      val exitCode = awaitChild(process, stderrFile)
      val stderr = stderrFile.readText()
      assertEquals(3, exitCode)
      assertTrue(stderr.contains("RepositoryLockedException"), "stderr was: $stderr")
    } finally {
      repository.close()
    }
  }

  @Test
  fun secondSameJvmOpenLeavesFirstLockIntact() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo-process")
    val repository = FilePlanRepository.open(dir)
    try {
      assertFailsWith<RepositoryLockedException> { FilePlanRepository.open(dir) }

      val stderrFile = Files.createTempFile("child-stderr", ".log").toFile()
      val process = launchChild(dir.toString(), "open-only", stderrFile)
      val exitCode = awaitChild(process, stderrFile)
      val stderr = stderrFile.readText()
      assertEquals(3, exitCode, "stderr was: $stderr")
      assertTrue(stderr.contains("RepositoryLockedException"), "stderr was: $stderr")
    } finally {
      repository.close()
    }
  }
}
