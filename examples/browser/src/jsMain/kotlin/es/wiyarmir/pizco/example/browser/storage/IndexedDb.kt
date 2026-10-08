package es.wiyarmir.pizco.example.browser.storage

import arrow.core.Either
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** A DOM failure surfaced from IndexedDB; [errorName] is the `DOMException.name` when known. */
class IndexedDbException(message: String, val errorName: String?, cause: Throwable? = null) :
  Exception(message, cause)

/**
 * Filled by request callbacks inside a transaction; read only after the transaction terminates.
 * [succeed] records the value `complete` will deliver; [fail] records the deliberate outcome an
 * `abort` will deliver, and the callback that recorded it calls `tx.abort()` itself.
 */
class Outcome<F, T> {
  internal var result: T? = null
  internal var hasResult = false
  internal var failure: F? = null
  internal var hasFailure = false

  fun succeed(value: T) {
    result = value
    hasResult = true
  }

  fun fail(value: F) {
    failure = value
    hasFailure = true
  }
}

private fun errorName(error: dynamic): String? = (error?.name as? String)

private fun errorMessage(error: dynamic, fallback: String): String =
  (error?.message as? String) ?: fallback

/**
 * Runs [body] synchronously to issue the transaction's first requests; later requests are issued
 * from earlier requests' `onsuccess` callbacks. Nothing is delivered to the caller until the
 * transaction's `complete` or `abort` event. Cancellation of the caller aborts the transaction on a
 * best-effort basis and rethrows the cancellation; if `complete` had already fired the write stands
 * and the next read establishes it (spec §2.1).
 */
suspend fun <F, T> transaction(
  db: IDBDatabase,
  stores: Array<String>,
  mode: String,
  body: (IDBTransaction, Outcome<F, T>) -> Unit,
): Either<F, T> = suspendCancellableCoroutine { cont ->
  val tx =
    try {
      db.transaction(stores, mode)
    } catch (e: dynamic) {
      cont.resumeWithException(
        IndexedDbException(errorMessage(e, "transaction could not be created"), errorName(e))
      )
      return@suspendCancellableCoroutine
    }
  val outcome = Outcome<F, T>()
  var requestError: dynamic = null
  // A synchronous throw from `body` (a request that could not be issued) is recorded here and
  // delivered from `onabort`, so the caller still resumes only on a terminal transaction event.
  var setupFailure: Throwable? = null
  tx.onerror = { event -> requestError = event.target.asDynamic().error }
  tx.oncomplete = {
    if (cont.isActive) {
      if (outcome.hasResult) {
        @Suppress("UNCHECKED_CAST") cont.resume(Either.Right(outcome.result as T))
      } else {
        cont.resumeWithException(
          IndexedDbException("transaction completed without a recorded result", null)
        )
      }
    }
  }
  tx.onabort = {
    if (cont.isActive) {
      val setup = setupFailure
      if (outcome.hasFailure) {
        @Suppress("UNCHECKED_CAST") cont.resume(Either.Left(outcome.failure as F))
      } else if (setup != null) {
        cont.resumeWithException(
          IndexedDbException(
            "request could not be issued: ${setup.message}",
            errorName(setup.asDynamic()),
            setup,
          )
        )
      } else {
        val error = tx.error ?: requestError
        cont.resumeWithException(
          IndexedDbException(errorMessage(error, "transaction aborted"), errorName(error))
        )
      }
    }
  }
  cont.invokeOnCancellation { abortQuietly(tx) }
  try {
    body(tx, outcome)
  } catch (e: Throwable) {
    setupFailure = e
    if (!abortQuietly(tx) && cont.isActive) {
      // The transaction had already finished, so no abort event will come: deliver directly.
      cont.resumeWithException(
        IndexedDbException(
          "request could not be issued: ${e.message}",
          errorName(e.asDynamic()),
          e,
        )
      )
    }
  }
}

/** Aborts if the transaction is still live; false when it had already finished. */
private fun abortQuietly(tx: IDBTransaction): Boolean =
  try {
    tx.abort()
    true
  } catch (_: dynamic) {
    // InvalidStateError: the transaction already finished.
    false
  }

/**
 * Opens [name] at [version]. `blocked` is logged and the open stays pending; the delivered
 * connection closes itself on `versionchange`; if the caller was cancelled before delivery the
 * connection is closed on arrival. A `VersionError` (stored schema newer than [version]) surfaces
 * from `PizcoDatabase.open` as `IndexedDbException(errorName = "VersionError")` (R-313).
 */
suspend fun openDatabase(
  name: String,
  version: Int,
  upgrade: (IDBDatabase, IDBVersionChangeEvent) -> Unit,
): IDBDatabase = suspendCancellableCoroutine { cont ->
  val request =
    try {
      indexedDb.open(name, version)
    } catch (e: dynamic) {
      cont.resumeWithException(IndexedDbException(errorMessage(e, "open failed"), errorName(e)))
      return@suspendCancellableCoroutine
    }
  request.onblocked = {
    console.warn("indexeddb: open of '$name' is blocked by another connection")
  }
  request.onupgradeneeded = { event ->
    val db = request.result.unsafeCast<IDBDatabase>()
    upgrade(db, event)
  }
  request.onsuccess = {
    val db = request.result.unsafeCast<IDBDatabase>()
    db.onversionchange = { db.close() }
    if (cont.isActive) cont.resume(db) else db.close()
  }
  request.onerror = { event ->
    event.preventDefault()
    if (cont.isActive) {
      val error = request.error
      cont.resumeWithException(
        IndexedDbException(errorMessage(error, "open failed"), errorName(error))
      )
    }
  }
}

suspend fun deleteDatabase(name: String): Unit = suspendCancellableCoroutine { cont ->
  val request = indexedDb.deleteDatabase(name)
  request.onsuccess = { if (cont.isActive) cont.resume(Unit) }
  request.onblocked = { console.warn("indexeddb: delete of '$name' is blocked") }
  request.onerror = {
    if (cont.isActive) {
      cont.resumeWithException(IndexedDbException("delete failed", errorName(request.error)))
    }
  }
}
