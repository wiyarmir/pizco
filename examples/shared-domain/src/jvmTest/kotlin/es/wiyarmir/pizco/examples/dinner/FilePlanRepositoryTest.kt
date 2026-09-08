package es.wiyarmir.pizco.examples.dinner

import arrow.core.Either
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest

class FilePlanRepositoryTest {
  private fun op(base: Int = 0) =
    SaveOperation("week-1", base, 2, listOf(RecipeId("veg-chickpea-curry")))

  @Test
  fun createUpdateConflict() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    FilePlanRepository.open(dir).use { repository ->
      repository.commit(op(), idempotencyKey = null, nowMillis = 1L)
      val result = repository.commit(op(base = 0), idempotencyKey = null, nowMillis = 2L)
      val conflict = assertIs<Either.Left<SaveConflict>>(result).value
      assertEquals(SaveConflict.RevisionMismatch("week-1", current = 1, expected = 0), conflict)
    }
  }

  @Test
  fun freshInstanceSeesCommittedState() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    FilePlanRepository.open(dir).use { repository ->
      repository.commit(op(), idempotencyKey = null, nowMillis = 1L)
    }
    FilePlanRepository.open(dir).use { repository ->
      assertNotNull(repository.get("week-1"))
      assertEquals(1, repository.ledger().size)
    }
  }

  @Test
  fun noTempFileAfterCommit() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    FilePlanRepository.open(dir).use { repository ->
      repository.commit(op(), idempotencyKey = null, nowMillis = 1L)
    }
    assertFalse(Files.exists(dir.resolve("${FilePlanRepository.STATE_FILE}.tmp")))
  }

  @Test
  fun concurrentCommitsSerialise() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    FilePlanRepository.open(dir).use { repository ->
      val results =
        (1..10)
          .map { i ->
            async { repository.commit(op(), idempotencyKey = null, nowMillis = i.toLong()) }
          }
          .awaitAll()
      assertEquals(1, results.count { it is Either.Right })
      assertEquals(9, results.count { it is Either.Left })
      assertEquals(1, repository.ledger().size)
    }
  }

  @Test
  fun secondOpenWhileLockedThrows() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    FilePlanRepository.open(dir).use {
      assertFailsWith<RepositoryLockedException> { FilePlanRepository.open(dir) }
    }
  }

  @Test
  fun openSucceedsAfterClose() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    FilePlanRepository.open(dir).close()
    FilePlanRepository.open(dir).close()
  }

  @Test
  fun missingFileIsEmpty() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    FilePlanRepository.open(dir).use { repository ->
      assertTrue(repository.list().isEmpty())
      assertTrue(repository.ledger().isEmpty())
    }
  }
}
