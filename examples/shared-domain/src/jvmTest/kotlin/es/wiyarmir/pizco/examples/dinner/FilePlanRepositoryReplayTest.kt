package es.wiyarmir.pizco.examples.dinner

import arrow.core.Either
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.runTest

class FilePlanRepositoryReplayTest {
  private suspend fun withRepository(block: suspend (PlanRepository) -> Unit) {
    val repository = FilePlanRepository.open(Files.createTempDirectory("pizco-replay"))
    try {
      block(repository)
    } finally {
      repository.close()
    }
  }

  @Test
  fun sameKeyIdenticalOpReplays() = runTest {
    withRepository { PlanRepositoryReplayContract.sameKeyIdenticalOpReplays(it) }
  }

  @Test
  fun sameKeyDifferentOpIsRejected() = runTest {
    withRepository { PlanRepositoryReplayContract.sameKeyDifferentOpIsRejected(it) }
  }

  @Test
  fun nullKeyNeverReplays() = runTest {
    withRepository { PlanRepositoryReplayContract.nullKeyNeverReplays(it) }
  }

  @Test
  fun concurrentSameKeyCommitsWriteOnce() = runTest {
    withRepository { PlanRepositoryReplayContract.concurrentSameKeyCommitsWriteOnce(it) }
  }

  @Test
  fun keyReplayWinsOverStaleRevision() = runTest {
    withRepository { PlanRepositoryReplayContract.keyReplayWinsOverStaleRevision(it) }
  }

  @Test
  fun replayHoldsAcrossReopen() = runTest {
    val ids = listOf(RecipeId("veg-chickpea-curry"))
    val dir = Files.createTempDirectory("pizco-replay")
    val first = FilePlanRepository.open(dir)
    val committed =
      try {
        assertIs<Either.Right<CommittedOperation>>(
            first.commit(SaveOperation("week-1", 0, 2, ids), "k-1", 1L)
          )
          .value
      } finally {
        first.close()
      }
    val reopened = FilePlanRepository.open(dir)
    try {
      val again = reopened.commit(SaveOperation("week-1", 0, 2, ids), "k-1", 2L)
      assertEquals(committed, assertIs<Either.Right<CommittedOperation>>(again).value)
      val mismatched = reopened.commit(SaveOperation("week-1", 0, 3, ids), "k-1", 3L)
      assertIs<Either.Left<SaveConflict>>(mismatched)
      assertEquals(1, reopened.ledger().size)
    } finally {
      reopened.close()
    }
  }
}
