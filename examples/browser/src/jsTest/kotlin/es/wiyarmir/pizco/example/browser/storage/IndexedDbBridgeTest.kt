package es.wiyarmir.pizco.example.browser.storage

import arrow.core.Either
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

class IndexedDbBridgeTest {
  private var counter = 0

  private suspend fun fresh(): IDBDatabase {
    val name = "bridge-${counter++}-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    return openDatabase(name, 1) { db, _ -> db.createObjectStore("kv", jsObject("keyPath" to "k")) }
  }

  @Test
  fun transactionCompletesWithRecordedResult() = runTest {
    val db = fresh()
    val r =
      transaction<Nothing, Int>(db, arrayOf("kv"), "readwrite") { tx, out ->
        val put = tx.objectStore("kv").put(jsObject("k" to "a", "v" to 1))
        put.onsuccess = { out.succeed(42) }
      }
    assertEquals(Either.Right(42), r)
    val read =
      transaction<Nothing, Int?>(db, arrayOf("kv"), "readonly") { tx, out ->
        val get = tx.objectStore("kv").get("a")
        get.onsuccess = { out.succeed(get.result?.v as? Int) }
      }
    assertEquals(Either.Right(1), read)
  }

  @Test
  fun readOnlyTransactionWithoutWritesStillCompletes() = runTest {
    val db = fresh()
    val r =
      transaction<Nothing, String>(db, arrayOf("kv"), "readonly") { tx, out ->
        val get = tx.objectStore("kv").get("missing")
        get.onsuccess = { out.succeed(if (get.result == undefined) "absent" else "present") }
      }
    assertEquals(Either.Right("absent"), r)
  }

  @Test
  fun deliberateAbortDeliversTheRecordedFailureAndWritesNothing() = runTest {
    val db = fresh()
    val r =
      transaction<String, Int>(db, arrayOf("kv"), "readwrite") { tx, out ->
        val put = tx.objectStore("kv").put(jsObject("k" to "a", "v" to 1))
        put.onsuccess = {
          out.fail("conflict")
          tx.abort()
        }
      }
    assertEquals(Either.Left("conflict"), r)
    val read =
      transaction<Nothing, Boolean>(db, arrayOf("kv"), "readonly") { tx, out ->
        val get = tx.objectStore("kv").get("a")
        get.onsuccess = { out.succeed(get.result != undefined) }
      }
    assertEquals(Either.Right(false), read)
  }

  @Test
  fun aFailingRequestAbortsAsIndexedDbException() = runTest {
    val db = fresh()
    val e =
      assertFailsWith<IndexedDbException> {
        transaction<Nothing, Unit>(db, arrayOf("kv"), "readwrite") { tx, out ->
          val store = tx.objectStore("kv")
          store.add(jsObject("k" to "dup"))
          val second = store.add(jsObject("k" to "dup"))
          second.onsuccess = { out.succeed(Unit) }
        }
      }
    assertEquals("ConstraintError", e.errorName)
  }

  @Test
  fun aThrowingCallbackAbortsAsIndexedDbException() = runTest {
    val db = fresh()
    // The browser reports an exception escaping a request callback to window.onerror (and aborts
    // the transaction). The harness would blame the test for it, so the expected report is
    // captured here instead of leaking.
    val reported = mutableListOf<String>()
    val window = js("window")
    val previous = window.onerror
    window.onerror = { message: dynamic, _: dynamic, _: dynamic, _: dynamic, _: dynamic ->
      reported += message.toString()
      true
    }
    try {
      assertFailsWith<IndexedDbException> {
        transaction<Nothing, Unit>(db, arrayOf("kv"), "readwrite") { tx, _ ->
          val get = tx.objectStore("kv").get("x")
          get.onsuccess = { throw IllegalStateException("corrupt") }
        }
      }
    } finally {
      window.onerror = previous
    }
    assertTrue(reported.any { "corrupt" in it }, "the callback's exception was reported: $reported")
  }

  @Test
  fun aThrowingBodyIsDeliveredAfterTheAbortEventAndWritesNothing() = runTest {
    val db = fresh()
    val e =
      assertFailsWith<IndexedDbException> {
        transaction<Nothing, Unit>(db, arrayOf("kv"), "readwrite") { tx, _ ->
          tx.objectStore("kv").put(jsObject("k" to "a"))
          tx.objectStore("missing") // NotFoundError thrown synchronously after a request was issued
        }
      }
    assertEquals("NotFoundError", e.errorName)
    val read =
      transaction<Nothing, Boolean>(db, arrayOf("kv"), "readonly") { tx, out ->
        val get = tx.objectStore("kv").get("a")
        get.onsuccess = { out.succeed(get.result != undefined) }
      }
    assertEquals(Either.Right(false), read)
  }

  @Test
  fun missingResultOnCompleteIsIndexedDbException() = runTest {
    val db = fresh()
    assertFailsWith<IndexedDbException> {
      transaction<Nothing, Unit>(db, arrayOf("kv"), "readonly") { _, _ -> }
    }
  }

  @Test
  fun synchronousCreationFailureIsIndexedDbException() = runTest {
    val db = fresh()
    val e =
      assertFailsWith<IndexedDbException> {
        transaction<Nothing, Unit>(db, arrayOf("no-such-store"), "readonly") { _, out ->
          out.succeed(Unit)
        }
      }
    assertEquals("NotFoundError", e.errorName)
  }

  @Test
  fun cancellationWhileSuspendedRethrowsCancellation() = runTest {
    val db = fresh()
    val job = async {
      transaction<Nothing, Unit>(db, arrayOf("kv"), "readwrite") { tx, out ->
        // A long chain: each success issues another put, so the transaction stays open.
        var n = 0
        fun next() {
          val put = tx.objectStore("kv").put(jsObject("k" to "k$n", "v" to n))
          put.onsuccess = { if (++n < 50) next() else out.succeed(Unit) }
        }
        next()
      }
    }
    yield()
    job.cancel()
    assertFailsWith<CancellationException> { job.await() }
    // The abort is what keeps the cancelled chain from committing; the cancellation alone proves
    // nothing. This readonly transaction waits for the aborted readwrite one to finish.
    val read =
      transaction<Nothing, Boolean>(db, arrayOf("kv"), "readonly") { tx, out ->
        val get = tx.objectStore("kv").get("k0")
        get.onsuccess = { out.succeed(get.result != undefined) }
      }
    assertEquals(Either.Right(false), read)
  }

  /** Queues dispatched tasks until [drain]: the test decides when a resumed coroutine runs. */
  private class ManualDispatcher : CoroutineDispatcher() {
    val queue = ArrayDeque<Runnable>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
      queue.addLast(block)
    }

    fun drain() {
      while (queue.isNotEmpty()) queue.removeFirst().run()
    }
  }

  @Test
  fun cancellationAfterCompleteIsHarmless() = runTest {
    // The race R-285 names: `complete` has fired and the bridge's `oncomplete` has resumed the
    // continuation, but the caller has not run yet when the cancellation arrives. The caller runs
    // on a dispatcher that only queues, so the resume from `oncomplete` cannot run until drained;
    // a `complete` listener added after `oncomplete` was assigned runs after it in the same event
    // dispatch and cancels the job there. (With a dispatcher that runs in a microtask, the
    // continuation would run in the checkpoint between the two listeners and the cancel would
    // arrive too late, which is why the queue is explicit.)
    // Observed in Chrome (Karma, ChromeHeadless 155): the job ends cancelled; prompt cancellation
    // discards the delivered Right(7). The contract allows that or Right(7), never an
    // IndexedDbException, and in both cases the committed write stands.
    val db = fresh()
    val caller = ManualDispatcher()
    val jobHandle = CompletableDeferred<Job>()
    val completeSeen = CompletableDeferred<Int>()
    val job =
      async(caller) {
        transaction<Nothing, Int>(db, arrayOf("kv"), "readwrite") { tx, out ->
          tx.objectStore("kv").put(jsObject("k" to "a")).onsuccess = { out.succeed(7) }
          tx.addEventListener(
            "complete",
            {
              // The resume `oncomplete` dispatched is queued, not yet run.
              val queued = caller.queue.size
              jobHandle.getCompleted().cancel()
              completeSeen.complete(queued)
            },
          )
        }
      }
    jobHandle.complete(job)
    caller.drain() // runs the body: the transaction is issued and the caller suspends
    assertEquals(1, completeSeen.await(), "oncomplete had resumed the caller before the cancel")
    caller.drain()
    val outcome =
      try {
        job.await()
      } catch (e: CancellationException) {
        e
      }
    assertTrue(
      outcome == Either.Right(7) || outcome is CancellationException,
      "completed with Right(7) or cancelled, never an IndexedDbException; got $outcome",
    )
    val read =
      transaction<Nothing, Boolean>(db, arrayOf("kv"), "readonly") { tx, out ->
        val get = tx.objectStore("kv").get("a")
        get.onsuccess = { out.succeed(get.result != undefined) }
      }
    assertEquals(Either.Right(true), read)
  }

  @Test
  fun versionChangeClosesTheOlderConnectionAndItsNextTransactionFails() = runTest {
    val name = "bridge-vc-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    val first =
      openDatabase(name, 1) { db, _ -> db.createObjectStore("kv", jsObject("keyPath" to "k")) }
    var upgraded = false
    val second =
      openDatabase(name, 2) { db, _ ->
        upgraded = true
        db.createObjectStore("other", jsObject("keyPath" to "k"))
      }
    assertTrue(upgraded)
    val e =
      assertFailsWith<IndexedDbException> {
        transaction<Nothing, Unit>(first, arrayOf("kv"), "readonly") { _, out -> out.succeed(Unit) }
      }
    assertEquals("InvalidStateError", e.errorName)
    second.close()
  }

  @Test
  fun openingAnOlderSchemaVersionIsVersionError() = runTest {
    val name = "bridge-ver-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    openDatabase(name, 2) { db, _ -> db.createObjectStore("kv", jsObject("keyPath" to "k")) }
      .close()
    val e = assertFailsWith<IndexedDbException> { openDatabase(name, 1) { _, _ -> } }
    assertEquals("VersionError", e.errorName)
  }
}
