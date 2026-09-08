package es.wiyarmir.pizco.examples.dinner

import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.test.runTest

class FilePlanRepositoryProcessTest {

  private fun launchChild(dir: String, mode: String): Process =
    ProcessBuilder(
        Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
        "-cp",
        System.getProperty("java.class.path"),
        "es.wiyarmir.pizco.examples.dinner.FilePlanRepositoryChildMain",
        dir,
        mode,
      )
      .redirectErrorStream(false)
      .start()

  private fun awaitChild(process: Process): Int {
    if (!process.waitFor(60, TimeUnit.SECONDS)) {
      process.destroyForcibly()
      fail(
        "child process timed out after 60s; stderr: ${process.errorStream.readBytes().decodeToString()}"
      )
    }
    return process.exitValue()
  }

  @Test
  fun childProcessCommitIsVisibleAfterExit() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo-process")
    val process = launchChild(dir.toString(), "commit")
    val stderr = process.errorStream.readBytes().decodeToString()
    val exitCode = awaitChild(process)
    assertEquals(0, exitCode, "child stderr: $stderr")

    FilePlanRepository.open(dir).use { repository ->
      val plan = repository.get("child-plan")
      assertEquals(1, plan?.revision)
      assertEquals(1, repository.ledger().size)
      assertEquals("child-key", repository.ledger().single().idempotencyKey)
    }
  }

  @Test
  fun childCannotOpenWhileParentHoldsLock() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo-process")
    FilePlanRepository.open(dir).use {
      val process = launchChild(dir.toString(), "open-only")
      val stderr = process.errorStream.readBytes().decodeToString()
      val exitCode = awaitChild(process)
      assertEquals(3, exitCode)
      assertTrue(stderr.contains("RepositoryLockedException"), "stderr was: $stderr")
    }
  }
}
