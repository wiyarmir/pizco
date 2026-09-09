package es.wiyarmir.pizco.examples.dinner

import arrow.core.Either
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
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
  fun closedRepositoryCannotWriteUnderAnotherOwnersLock() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    val a = FilePlanRepository.open(dir)
    a.commit(op(), idempotencyKey = null, nowMillis = 1L)
    a.close()

    FilePlanRepository.open(dir).use { b ->
      val failure =
        assertFailsWith<IllegalStateException> {
          a.commit(op(base = 1), idempotencyKey = null, nowMillis = 2L)
        }
      assertTrue(failure.message!!.endsWith("is closed"), failure.message!!)
      assertFailsWith<IllegalStateException> { a.get("week-1") }
      assertFailsWith<IllegalStateException> { a.list() }
      assertFailsWith<IllegalStateException> { a.ledger() }

      assertEquals(1, b.ledger().size)
      assertEquals(1, assertNotNull(b.get("week-1")).revision)
    }
  }

  @Test
  fun concurrentSameJvmOpensYieldExactlyOneInstance() {
    val dir = Files.createTempDirectory("file-plan-repo")
    val threads = 8
    val pool = Executors.newFixedThreadPool(threads)
    val gate = CountDownLatch(1)
    try {
      val futures =
        (1..threads).map {
          pool.submit<Result<FilePlanRepository>> {
            gate.await()
            runCatching { FilePlanRepository.open(dir) }
          }
        }
      gate.countDown()
      val results = futures.map { it.get() }
      val opened = results.mapNotNull { it.getOrNull() }
      assertEquals(1, opened.size, results.map { it.exceptionOrNull() }.toString())
      assertTrue(
        results.filter { it.isFailure }.all { it.exceptionOrNull() is RepositoryLockedException },
        results.map { it.exceptionOrNull() }.toString(),
      )
      opened.single().close()
      // The losers rolled their reservation back, so the directory is free again.
      FilePlanRepository.open(dir).close()
    } finally {
      pool.shutdownNow()
    }
  }

  @Test
  fun corruptDocumentIsIllegalState() = runTest {
    val malformed = Files.createTempDirectory("file-plan-repo")
    Files.writeString(malformed.resolve(FilePlanRepository.STATE_FILE), "{not json")
    FilePlanRepository.open(malformed).use { repository ->
      val failure = assertFailsWith<IllegalStateException> { repository.list() }
      assertTrue(
        failure.message!!.startsWith("corrupt ${FilePlanRepository.STATE_FILE}"),
        failure.message!!,
      )
    }

    val invalidUtf8 = Files.createTempDirectory("file-plan-repo")
    val state = invalidUtf8.resolve(FilePlanRepository.STATE_FILE)
    Files.write(state, byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
    FilePlanRepository.open(invalidUtf8).use { repository ->
      val failure = assertFailsWith<IllegalStateException> { repository.list() }
      assertTrue(
        failure.message!!.startsWith("corrupt ${FilePlanRepository.STATE_FILE}"),
        failure.message!!,
      )
    }
  }

  @Test
  fun returnedPlanCannotRewriteCommittedEvidence() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    FilePlanRepository.open(dir).use { repository ->
      val result =
        repository.commit(
          SaveOperation("week", 0, 2, listOf(RecipeId("a"), RecipeId("b"))),
          idempotencyKey = null,
          nowMillis = 1L,
        )
      val committed = assertIs<Either.Right<CommittedOperation>>(result).value
      val expected = listOf(RecipeId("a"), RecipeId("b"))

      // A ClassCastException here means toList() already returned an immutable list on this
      // target - isolation holds regardless.
      runCatching { (committed.recipeIds as MutableList<RecipeId>).clear() }

      assertEquals(expected, repository.ledger().single().recipeIds)
      assertEquals(expected, assertNotNull(repository.get("week")).recipeIds)
    }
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
