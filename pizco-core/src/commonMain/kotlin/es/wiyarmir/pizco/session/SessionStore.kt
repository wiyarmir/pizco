package es.wiyarmir.pizco.session

import arrow.core.raise.Raise
import arrow.core.raise.catch
import arrow.core.raise.context.raise
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.SessionId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

public data class Versioned<T>(val revision: Long, val value: T)

public sealed interface StoreFailure {
  public data class IncompatibleFormat(val found: Int, val expected: Int) : StoreFailure

  /** expectedRevision did not match, or create-if-absent found an existing session. */
  public data class Conflict(val current: Versioned<SessionState>?) : StoreFailure

  public data class Io(val message: String, val cause: Throwable? = null) : StoreFailure
}

public interface SessionStore {
  /**
   * Implementations must check the stored `formatVersion` and raise
   * [StoreFailure.IncompatibleFormat] when it differs from [SESSION_FORMAT_VERSION]; because
   * [PizcoJson] does not encode defaults, the key is absent whenever it equals that default, so a
   * missing key means [SESSION_FORMAT_VERSION] (see [InMemorySessionStore]).
   */
  context(_: Raise<StoreFailure>)
  public suspend fun load(id: SessionId): Versioned<SessionState>?

  /**
   * expectedRevision == null means create; returns the new revision. What is written must be
   * readable by [load], including its format-version check.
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
    Versioned(entry.revision, decode(entry.value))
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
        raise(StoreFailure.Conflict(Versioned(current.revision, decode(current.value))))
      }
      entries[id] = Versioned(1L, encode(state))
      return@withLock 1L
    }
    if (current == null || current.revision != expectedRevision) {
      val currentVersioned = current?.let { Versioned(it.revision, decode(it.value)) }
      raise(StoreFailure.Conflict(currentVersioned))
    }
    val newRevision = current.revision + 1
    entries[id] = Versioned(newRevision, encode(state))
    newRevision
  }

  private fun encode(state: SessionState): String =
    PizcoJson.encodeToString(SessionState.serializer(), state)

  context(_: Raise<StoreFailure>)
  private fun decode(json: String): SessionState =
    catch({
      val element = PizcoJson.parseToJsonElement(json).jsonObject
      val formatVersion =
        element["formatVersion"]?.jsonPrimitive?.intOrNull ?: SESSION_FORMAT_VERSION
      if (formatVersion != SESSION_FORMAT_VERSION) {
        raise(StoreFailure.IncompatibleFormat(formatVersion, SESSION_FORMAT_VERSION))
      }
      PizcoJson.decodeFromJsonElement(SessionState.serializer(), element)
    }) { e ->
      raise(StoreFailure.Io("corrupt session state", e))
    }
}
