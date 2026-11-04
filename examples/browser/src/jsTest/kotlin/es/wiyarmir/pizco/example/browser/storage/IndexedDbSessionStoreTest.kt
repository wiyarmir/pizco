package es.wiyarmir.pizco.example.browser.storage

import arrow.core.raise.either
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.session.SESSION_FORMAT_VERSION
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

class IndexedDbSessionStoreTest {
  private suspend fun fresh(): IDBDatabase {
    val name = "store-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    return PizcoDatabase.open(name)
  }

  private val id = SessionId("s-1")

  private fun state(marker: String): SessionState =
    SessionState(sessionId = id, modelId = "scripted", transcript = listOf(Message.User(marker)))

  @Test
  fun createThenUpdateReturnsRevisionsAndReadsBack() = runTest {
    val store = IndexedDbSessionStore(fresh())
    val r1 = either { store.compareAndSet(id, null, state("a")) }
    assertEquals(1L, r1.getOrNull())
    val r2 = either { store.compareAndSet(id, 1L, state("b")) }
    assertEquals(2L, r2.getOrNull())
    val loaded = either { store.load(id) }.getOrNull()
    assertEquals(2L, loaded?.revision)
    assertEquals(state("b"), loaded?.value)
  }

  @Test
  fun revisionPastIntMaxIsStoredAndReadBackExactly() = runTest {
    val db = fresh()
    val encoded = PizcoJson.encodeToString(SessionState.serializer(), state("a"))
    transaction<Nothing, Unit>(db, arrayOf(PizcoDatabase.SESSIONS), "readwrite") { tx, out ->
      tx
        .objectStore(PizcoDatabase.SESSIONS)
        .put(jsObject("id" to id.value, "revision" to 2147483647, "state" to encoded))
        .onsuccess =
        {
          out.succeed(Unit)
        }
    }
    val store = IndexedDbSessionStore(db)
    val r1 = either { store.compareAndSet(id, 2147483647L, state("b")) }
    assertEquals(2147483648L, r1.getOrNull())
    assertEquals(2147483648L, either { store.load(id) }.getOrNull()?.revision)
    val r2 = either { store.compareAndSet(id, 2147483648L, state("c")) }
    assertEquals(2147483649L, r2.getOrNull(), "second CAS: $r2")
  }

  @Test
  fun staleRevisionIsConflictCarryingCurrent() = runTest {
    val store = IndexedDbSessionStore(fresh())
    either { store.compareAndSet(id, null, state("a")) }
    either { store.compareAndSet(id, 1L, state("b")) }
    val r = either { store.compareAndSet(id, 1L, state("c")) }
    val conflict = assertIs<StoreFailure.Conflict>(r.leftOrNull())
    assertEquals(Versioned(2L, state("b")), conflict.current)
    assertEquals(state("b"), either { store.load(id) }.getOrNull()?.value)
  }

  @Test
  fun createWhenPresentIsConflict() = runTest {
    val store = IndexedDbSessionStore(fresh())
    either { store.compareAndSet(id, null, state("a")) }
    val r = either { store.compareAndSet(id, null, state("b")) }
    assertIs<StoreFailure.Conflict>(r.leftOrNull())
  }

  @Test
  fun updateOfMissingIsConflictWithNullCurrent() = runTest {
    val store = IndexedDbSessionStore(fresh())
    val r = either { store.compareAndSet(id, 3L, state("a")) }
    assertEquals(StoreFailure.Conflict(null), r.leftOrNull())
  }

  @Test
  fun loadOfMissingIsNull() = runTest {
    assertNull(either { IndexedDbSessionStore(fresh()).load(id) }.getOrNull())
  }

  @Test
  fun formatVersionMismatchIsIncompatibleFormat() = runTest {
    val db = fresh()
    transaction<Nothing, Unit>(db, arrayOf(PizcoDatabase.SESSIONS), "readwrite") { tx, out ->
      tx
        .objectStore(PizcoDatabase.SESSIONS)
        .put(jsObject("id" to id.value, "revision" to 1, "state" to "{\"formatVersion\":99}"))
        .onsuccess =
        {
          out.succeed(Unit)
        }
    }
    val r = either { IndexedDbSessionStore(db).load(id) }
    assertEquals(StoreFailure.IncompatibleFormat(99, SESSION_FORMAT_VERSION), r.leftOrNull())
  }

  @Test
  fun corruptRecordIsIo() = runTest {
    val db = fresh()
    transaction<Nothing, Unit>(db, arrayOf(PizcoDatabase.SESSIONS), "readwrite") { tx, out ->
      tx
        .objectStore(PizcoDatabase.SESSIONS)
        .put(jsObject("id" to id.value, "revision" to 1, "state" to "not json"))
        .onsuccess =
        {
          out.succeed(Unit)
        }
    }
    assertIs<StoreFailure.Io>(either { IndexedDbSessionStore(db).load(id) }.leftOrNull())
  }

  @Test
  fun closedConnectionIsIo() = runTest {
    val db = fresh()
    db.close()
    assertIs<StoreFailure.Io>(either { IndexedDbSessionStore(db).load(id) }.leftOrNull())
  }

  @Test
  fun cancelledWriteLeavesEitherOldOrNewRevisionNeverTorn() = runTest {
    val db = fresh()
    val store = IndexedDbSessionStore(db)
    either { store.compareAndSet(id, null, state("a")) }
    val job = async { either { store.compareAndSet(id, 1L, state("b")) } }
    yield()
    job.cancel()
    try {
      job.await()
    } catch (_: CancellationException) {}
    val loaded = either { store.load(id) }.getOrNull()!!
    val ok =
      (loaded.revision == 1L && loaded.value == state("a")) ||
        (loaded.revision == 2L && loaded.value == state("b"))
    assertEquals(true, ok, "loaded $loaded")
  }

  @Test
  fun twoStoresOnTwoConnectionsSeeOneWinner() = runTest {
    val name = "store-race-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    val a = IndexedDbSessionStore(PizcoDatabase.open(name))
    val b = IndexedDbSessionStore(PizcoDatabase.open(name))
    either { a.compareAndSet(id, null, state("base")) }
    val ra = async { either { a.compareAndSet(id, 1L, state("A")) } }
    val rb = async { either { b.compareAndSet(id, 1L, state("B")) } }
    val results = listOf(ra.await(), rb.await())
    assertEquals(1, results.count { it.isRight() })
    assertEquals(1, results.count { it.leftOrNull() is StoreFailure.Conflict })
    assertEquals(2L, either { a.load(id) }.getOrNull()?.revision)
  }
}
