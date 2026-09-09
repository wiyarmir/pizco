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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

class FilePlanRepositoryTest {
  private fun op(base: Int = 0) =
    SaveOperation("week-1", base, 2, listOf(RecipeId("veg-chickpea-curry")))

  @Test
  fun createUpdateConflict() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    val repository = FilePlanRepository.open(dir)
    try {
      repository.commit(op(), idempotencyKey = null, nowMillis = 1L)
      val result = repository.commit(op(base = 0), idempotencyKey = null, nowMillis = 2L)
      val conflict = assertIs<Either.Left<SaveConflict>>(result).value
      assertEquals(SaveConflict.RevisionMismatch("week-1", current = 1, expected = 0), conflict)
    } finally {
      repository.close()
    }
  }

  @Test
  fun freshInstanceSeesCommittedState() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    val first = FilePlanRepository.open(dir)
    try {
      first.commit(op(), idempotencyKey = null, nowMillis = 1L)
    } finally {
      first.close()
    }
    val second = FilePlanRepository.open(dir)
    try {
      assertNotNull(second.get("week-1"))
      assertEquals(1, second.ledger().size)
    } finally {
      second.close()
    }
  }

  @Test
  fun noTempFileAfterCommit() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    val repository = FilePlanRepository.open(dir)
    try {
      repository.commit(op(), idempotencyKey = null, nowMillis = 1L)
    } finally {
      repository.close()
    }
    assertFalse(Files.exists(dir.resolve("${FilePlanRepository.STATE_FILE}.tmp")))
  }

  @Test
  fun concurrentCommitsSerialise() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    val repository = FilePlanRepository.open(dir)
    try {
      val results =
        (1..10)
          .map { i ->
            async { repository.commit(op(), idempotencyKey = null, nowMillis = i.toLong()) }
          }
          .awaitAll()
      assertEquals(1, results.count { it is Either.Right })
      assertEquals(9, results.count { it is Either.Left })
      assertEquals(1, repository.ledger().size)
    } finally {
      repository.close()
    }
  }

  @Test
  fun secondOpenWhileLockedThrows() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    val repository = FilePlanRepository.open(dir)
    try {
      assertFailsWith<RepositoryLockedException> { FilePlanRepository.open(dir) }
    } finally {
      repository.close()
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

    val b = FilePlanRepository.open(dir)
    try {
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
    } finally {
      b.close()
    }
  }

  @Test
  fun concurrentSameJvmOpensYieldExactlyOneInstance() = runTest {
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
    val malformedRepository = FilePlanRepository.open(malformed)
    try {
      val failure = assertFailsWith<IllegalStateException> { malformedRepository.list() }
      assertTrue(
        failure.message!!.startsWith("corrupt ${FilePlanRepository.STATE_FILE}"),
        failure.message!!,
      )
    } finally {
      malformedRepository.close()
    }

    val invalidUtf8 = Files.createTempDirectory("file-plan-repo")
    val state = invalidUtf8.resolve(FilePlanRepository.STATE_FILE)
    Files.write(state, byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
    val invalidUtf8Repository = FilePlanRepository.open(invalidUtf8)
    try {
      val failure = assertFailsWith<IllegalStateException> { invalidUtf8Repository.list() }
      assertTrue(
        failure.message!!.startsWith("corrupt ${FilePlanRepository.STATE_FILE}"),
        failure.message!!,
      )
    } finally {
      invalidUtf8Repository.close()
    }
  }

  @Test
  fun returnedPlanCannotRewriteCommittedEvidence() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    val repository = FilePlanRepository.open(dir)
    try {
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
    } finally {
      repository.close()
    }
  }

  @Test
  fun missingFileIsEmpty() = runTest {
    val dir = Files.createTempDirectory("file-plan-repo")
    val repository = FilePlanRepository.open(dir)
    try {
      assertTrue(repository.list().isEmpty())
      assertTrue(repository.ledger().isEmpty())
    } finally {
      repository.close()
    }
  }

  @Test
  fun closeWaitsForInFlightCommit(): Unit =
    runBlocking(Dispatchers.Default) {
      val dir = Files.createTempDirectory("file-plan-repo")
      val repository = FilePlanRepository.open(dir)
      val largeOp = SaveOperation("week-1", 0, 2, (1..2000).map { RecipeId("recipe-$it") })

      // CoroutineStart.UNDISPATCHED runs the commit body synchronously, on this thread, up to its
      // first real suspension - the switch to Dispatchers.IO - so by the time control returns here
      // the commit has already acquired the repository mutex and is mid-write. close(), launched
      // after, must then queue behind it.
      val commitResult =
        async(start = CoroutineStart.UNDISPATCHED) {
          repository.commit(largeOp, idempotencyKey = null, nowMillis = 1L)
        }
      val closeResult = async { repository.close() }

      val result = commitResult.await()
      closeResult.await()

      assertIs<Either.Right<CommittedOperation>>(result)
      val contents = Files.readString(dir.resolve(FilePlanRepository.STATE_FILE))
      assertTrue(contents.contains("week-1"), contents)

      assertFailsWith<IllegalStateException> {
        repository.commit(op(base = 1), idempotencyKey = null, nowMillis = 2L)
      }
    }

  @Test
  fun closeReleasesLockEvenWhenCallerIsCancelled(): Unit = runBlocking {
    val dir = Files.createTempDirectory("file-plan-repo")
    val repository = FilePlanRepository.open(dir)

    val job = launch {
      try {
        awaitCancellation()
      } finally {
        repository.close()
      }
    }
    yield()
    job.cancelAndJoin()

    // The OS lock and the JVM-wide registry entry were released, so a fresh open succeeds.
    val reopened = FilePlanRepository.open(dir)
    try {
      assertFailsWith<IllegalStateException> {
        repository.commit(op(), idempotencyKey = null, nowMillis = 1L)
      }
    } finally {
      reopened.close()
    }
  }
}
