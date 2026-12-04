package es.wiyarmir.pizco.session

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import es.wiyarmir.pizco.SessionId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

public data class Versioned<T>(val revision: Long, val value: T)

public sealed interface StoreFailure {
  public data class IncompatibleFormat(val found: Int, val expected: Int) : StoreFailure

  /** expectedRevision did not match, or create-if-absent found an existing session. */
  public data class Conflict(val current: Versioned<SessionState>?) : StoreFailure

  public data class Io(val message: String, val cause: Throwable? = null) : StoreFailure
}

public interface SessionStore {
  /**
   * Implementations must decode stored state with [SessionStateCodec], which reads the stored
   * `formatVersion` (a missing key means format 1, which it migrates), and raises
   * [StoreFailure.IncompatibleFormat] for any format it does not know. Loading never rewrites the
   * stored record and never changes its revision (see [InMemorySessionStore]).
   */
  context(_: Raise<StoreFailure>)
  public suspend fun load(id: SessionId): Versioned<SessionState>?

  /**
   * expectedRevision == null means create; returns the new revision. Implementations must encode
   * with [SessionStateCodec], so what is written is readable by [load] and names its
   * `formatVersion`.
   */
  context(_: Raise<StoreFailure>)
  public suspend fun compareAndSet(
    id: SessionId,
    expectedRevision: Long?,
    state: SessionState,
  ): Long
}

/** Mutex-guarded map; stores JSON-encoded copies so callers cannot alias state. */
public class InMemorySessionStore : SessionStore {
  private val mutex = Mutex()
  private val entries = HashMap<SessionId, Versioned<String>>()

  context(_: Raise<StoreFailure>)
  override suspend fun load(id: SessionId): Versioned<SessionState>? = mutex.withLock {
    val entry = entries[id] ?: return@withLock null
    Versioned(entry.revision, SessionStateCodec.decodeFromString(entry.value))
  }

  context(_: Raise<StoreFailure>)
  override suspend fun compareAndSet(
    id: SessionId,
    expectedRevision: Long?,
    state: SessionState,
  ): Long = mutex.withLock {
    val current = entries[id]
    if (expectedRevision == null) {
      if (current != null) {
        raise(
          StoreFailure.Conflict(
            Versioned(current.revision, SessionStateCodec.decodeFromString(current.value))
          )
        )
      }
      entries[id] = Versioned(1L, SessionStateCodec.encodeToString(state))
      return@withLock 1L
    }
    if (current == null || current.revision != expectedRevision) {
      val currentVersioned = current?.let {
        Versioned(it.revision, SessionStateCodec.decodeFromString(it.value))
      }
      raise(StoreFailure.Conflict(currentVersioned))
    }
    val newRevision = current.revision + 1
    entries[id] = Versioned(newRevision, SessionStateCodec.encodeToString(state))
    newRevision
  }

  /** Test-only: plants [json] verbatim at [revision], as an older build would have written it. */
  internal suspend fun seedRaw(id: SessionId, revision: Long, json: String) {
    mutex.withLock { entries[id] = Versioned(revision, json) }
  }

  /** Test-only: the stored text and revision exactly as held. */
  internal suspend fun rawEntry(id: SessionId): Versioned<String>? = mutex.withLock { entries[id] }
}
