package es.wiyarmir.pizco.examples.dinner

import arrow.core.Either
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** The replay rule of spec §2.4, run against any [PlanRepository]. */
object PlanRepositoryReplayContract {
  private val ids = listOf(RecipeId("veg-chickpea-curry"))

  private fun op(base: Int = 0, servings: Int = 2) = SaveOperation("week-1", base, servings, ids)

  suspend fun sameKeyIdenticalOpReplays(repository: PlanRepository) {
    val first = repository.commit(op(), "k-1", nowMillis = 1L)
    val second = repository.commit(op(), "k-1", nowMillis = 2L)
    val a = assertIs<Either.Right<CommittedOperation>>(first).value
    val b = assertIs<Either.Right<CommittedOperation>>(second).value
    assertEquals(a, b)
    assertEquals(1, repository.ledger().size)
    assertEquals(1, repository.get("week-1")?.revision)
  }

  suspend fun sameKeyDifferentOpIsRejected(repository: PlanRepository) {
    val first = assertIs<Either.Right<CommittedOperation>>(repository.commit(op(), "k-1", 1L)).value
    val result = repository.commit(op(servings = 4), "k-1", nowMillis = 2L)
    assertEquals(
      SaveConflict.IdempotencyKeyReused("k-1", first),
      assertIs<Either.Left<SaveConflict>>(result).value,
    )
    assertEquals(1, repository.ledger().size)
    assertEquals(Plan("week-1", 2, ids, 1), repository.get("week-1"))
  }

  suspend fun nullKeyNeverReplays(repository: PlanRepository) {
    repository.commit(op(), null, 1L)
    val result = repository.commit(op(), null, 2L)
    assertEquals(
      SaveConflict.RevisionMismatch("week-1", current = 1, expected = 0),
      assertIs<Either.Left<SaveConflict>>(result).value,
    )
    assertEquals(1, repository.ledger().size)
    assertNull(repository.ledger().single().idempotencyKey)
  }

  suspend fun concurrentSameKeyCommitsWriteOnce(repository: PlanRepository) = coroutineScope {
    val results = (1..8).map { async { repository.commit(op(), "k-1", it.toLong()) } }.awaitAll()
    val committed = results.map { assertIs<Either.Right<CommittedOperation>>(it).value }
    assertEquals(1, committed.distinct().size)
    assertEquals(1, repository.ledger().size)
  }

  suspend fun keyReplayWinsOverStaleRevision(repository: PlanRepository) {
    // After the first commit the plan is at revision 1; the same key with the same op (base 0)
    // replays rather than reporting a revision mismatch: key lookup precedes the revision check.
    val first = assertIs<Either.Right<CommittedOperation>>(repository.commit(op(), "k-1", 1L)).value
    val again = assertIs<Either.Right<CommittedOperation>>(repository.commit(op(), "k-1", 2L)).value
    assertEquals(first, again)
  }
}
