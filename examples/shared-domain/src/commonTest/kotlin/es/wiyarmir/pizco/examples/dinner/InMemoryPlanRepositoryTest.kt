package es.wiyarmir.pizco.examples.dinner

import arrow.core.Either
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest

class InMemoryPlanRepositoryTest {
  @Test
  fun createAtBaseZero() = runTest {
    val repository = InMemoryPlanRepository()
    val result = repository.commit(op(), idempotencyKey = null, nowMillis = 1L)
    val committed = assertIs<Either.Right<CommittedOperation>>(result).value
    assertEquals("week-1@1", committed.operationId)
    assertEquals(1, repository.ledger().size)
  }

  @Test
  fun updateRequiresCurrentRevision() = runTest {
    val repository = InMemoryPlanRepository()
    repository.commit(op(), idempotencyKey = null, nowMillis = 1L)
    val result = repository.commit(op(base = 1), idempotencyKey = null, nowMillis = 2L)
    val committed = assertIs<Either.Right<CommittedOperation>>(result).value
    assertEquals(2, committed.revision)
    assertEquals(2, repository.ledger().size)
  }

  @Test
  fun staleBaseIsConflict() = runTest {
    val repository = InMemoryPlanRepository()
    repository.commit(op(), idempotencyKey = null, nowMillis = 1L)
    val result = repository.commit(op(base = 0), idempotencyKey = null, nowMillis = 2L)
    val conflict = assertIs<Either.Left<SaveConflict>>(result).value
    assertEquals(SaveConflict.RevisionMismatch("week-1", current = 1, expected = 0), conflict)
    assertEquals(1, repository.ledger().size)
  }

  @Test
  fun seedDoesNotWriteLedger() = runTest {
    val repository = InMemoryPlanRepository(seed = listOf(Plan("week-1", 2, vegQuick, 1)))
    assertEquals(Plan("week-1", 2, vegQuick, 1), repository.get("week-1"))
    assertTrue(repository.ledger().isEmpty())
  }

  @Test
  fun committedLedgerDoesNotChangeWhenCallerMutatesInput() = runTest {
    val repository = InMemoryPlanRepository()
    val ids = mutableListOf(RecipeId("a"))
    repository.commit(op(ids = ids), idempotencyKey = null, nowMillis = 1L)
    ids.clear()

    assertEquals(listOf(RecipeId("a")), repository.ledger().single().recipeIds)
    assertEquals(listOf(RecipeId("a")), assertNotNull(repository.get("week-1")).recipeIds)
  }

  @Test
  fun seededPlanDoesNotChangeWhenCallerMutatesInput() = runTest {
    val ids = mutableListOf(RecipeId("a"))
    val repository = InMemoryPlanRepository(seed = listOf(Plan("week-1", 2, ids, 1)))
    ids.clear()

    assertEquals(listOf(RecipeId("a")), assertNotNull(repository.get("week-1")).recipeIds)
    assertEquals(listOf(RecipeId("a")), repository.list().single().recipeIds)
  }

  @Test
  fun returnedPlanCannotRewriteCommittedEvidence() = runTest {
    val repository = InMemoryPlanRepository()
    val result =
      repository.commit(
        SaveOperation("week", 0, 2, listOf(RecipeId("a"), RecipeId("b"))),
        idempotencyKey = null,
        nowMillis = 1L,
      )
    val committed = assertIs<Either.Right<CommittedOperation>>(result).value
    val expected = listOf(RecipeId("a"), RecipeId("b"))

    // Attempt to corrupt the stored evidence via every returned recipeIds list. A
    // ClassCastException
    // means toList() returned an already-immutable list on this target - isolation holds
    // regardless.
    runCatching { (committed.recipeIds as MutableList<RecipeId>).clear() }
    runCatching {
      (assertNotNull(repository.get("week")).recipeIds as MutableList<RecipeId>).clear()
    }
    runCatching { (repository.list().single().recipeIds as MutableList<RecipeId>).clear() }
    runCatching { (repository.ledger().single().recipeIds as MutableList<RecipeId>).clear() }

    assertEquals(expected, repository.ledger().single().recipeIds)
    assertEquals(expected, assertNotNull(repository.get("week")).recipeIds)
    assertEquals(expected, repository.list().single().recipeIds)
  }

  @Test
  fun concurrentCommitsAtSameBaseYieldOneSuccess() = runTest {
    val repository = InMemoryPlanRepository()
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
