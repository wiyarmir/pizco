package es.wiyarmir.pizco.example.browser.storage

import arrow.core.Either
import es.wiyarmir.pizco.examples.dinner.CommittedOperation
import es.wiyarmir.pizco.examples.dinner.Plan
import es.wiyarmir.pizco.examples.dinner.RecipeId
import es.wiyarmir.pizco.examples.dinner.SaveConflict
import es.wiyarmir.pizco.examples.dinner.SaveOperation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest

class IndexedDbPlanRepositoryTest {
  private val ids = listOf(RecipeId("veg-chickpea-curry"))

  private fun op(base: Int = 0, servings: Int = 2) = SaveOperation("week-1", base, servings, ids)

  private suspend fun fresh(): IndexedDbPlanRepository {
    val name = "repo-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    return IndexedDbPlanRepository(PizcoDatabase.open(name))
  }

  @Test
  fun createAtBaseZero() = runTest {
    val r = fresh()
    val c = assertIs<Either.Right<CommittedOperation>>(r.commit(op(), null, 1L)).value
    assertEquals("week-1@1", c.operationId)
    assertEquals(Plan("week-1", 2, ids, 1), r.get("week-1"))
    assertEquals(listOf(c), r.ledger())
  }

  @Test
  fun staleBaseIsConflictAndWritesNothing() = runTest {
    val r = fresh()
    r.commit(op(), null, 1L)
    val c = r.commit(op(base = 0), null, 2L)
    assertEquals(
      SaveConflict.RevisionMismatch("week-1", 1, 0),
      assertIs<Either.Left<SaveConflict>>(c).value,
    )
    assertEquals(1, r.ledger().size)
  }

  @Test
  fun sameKeyIdenticalOpReplays() = runTest {
    val r = fresh()
    val a = assertIs<Either.Right<CommittedOperation>>(r.commit(op(), "k-1", 1L)).value
    val b = assertIs<Either.Right<CommittedOperation>>(r.commit(op(), "k-1", 2L)).value
    assertEquals(a, b)
    assertEquals(1, r.ledger().size)
  }

  @Test
  fun sameKeyDifferentOpIsRejected() = runTest {
    val r = fresh()
    val a = assertIs<Either.Right<CommittedOperation>>(r.commit(op(), "k-1", 1L)).value
    val c = r.commit(op(servings = 4), "k-1", 2L)
    assertEquals(
      SaveConflict.IdempotencyKeyReused("k-1", a),
      assertIs<Either.Left<SaveConflict>>(c).value,
    )
    assertEquals(1, r.ledger().size)
    assertEquals(Plan("week-1", 2, ids, 1), r.get("week-1"))
  }

  @Test
  fun nullKeyNeverReplaysAndIsNotIndexed() = runTest {
    val r = fresh()
    r.commit(op(), null, 1L)
    val c = r.commit(op(), null, 2L)
    assertIs<SaveConflict.RevisionMismatch>(assertIs<Either.Left<SaveConflict>>(c).value)
    assertNull(r.ledger().single().idempotencyKey)
  }

  @Test
  fun concurrentSameKeyCommitsWriteOnce() = runTest {
    val r = fresh()
    val results = (1..8).map { async { r.commit(op(), "k-1", it.toLong()) } }.awaitAll()
    assertEquals(
      1,
      results.map { assertIs<Either.Right<CommittedOperation>>(it).value }.distinct().size,
    )
    assertEquals(1, r.ledger().size)
  }

  @Test
  fun listAndLedgerSurviveReopen() = runTest {
    val name = "repo-reopen-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    val first = IndexedDbPlanRepository(PizcoDatabase.open(name))
    first.commit(op(), "k-1", 1L)
    val second = IndexedDbPlanRepository(PizcoDatabase.open(name))
    assertEquals(1, second.list().size)
    assertEquals("k-1", second.ledger().single().idempotencyKey)
  }
}
