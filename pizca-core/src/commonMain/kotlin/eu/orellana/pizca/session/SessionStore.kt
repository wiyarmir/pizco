package eu.orellana.pizca.session

import eu.orellana.pizca.PizcaJson
import eu.orellana.pizca.SessionId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

public data class Versioned<T>(val revision: Long, val value: T)

public sealed interface CasResult {
    public data class Ok(val revision: Long) : CasResult

    public data class Conflict(val current: Versioned<SessionState>?) : CasResult
}

public class IncompatibleSessionFormatException(public val found: Int, public val expected: Int) :
    RuntimeException("session format $found, expected $expected")

public interface SessionStore {
    public suspend fun load(id: SessionId): Versioned<SessionState>?

    /** expectedRevision == null means "create; fail if exists". Implementations must throw IncompatibleSessionFormatException on load when formatVersion != SESSION_FORMAT_VERSION. */
    public suspend fun compareAndSet(id: SessionId, expectedRevision: Long?, state: SessionState): CasResult
}

/** Mutex-guarded map; stores JSON-encoded copies so callers cannot alias state. */
public class InMemorySessionStore : SessionStore {
    private val mutex = Mutex()
    private val entries = HashMap<SessionId, Versioned<String>>()

    override suspend fun load(id: SessionId): Versioned<SessionState>? =
        mutex.withLock {
            val entry = entries[id] ?: return@withLock null
            Versioned(entry.revision, decode(entry.value))
        }

    override suspend fun compareAndSet(id: SessionId, expectedRevision: Long?, state: SessionState): CasResult =
        mutex.withLock {
            val current = entries[id]
            if (expectedRevision == null) {
                if (current != null) {
                    return@withLock CasResult.Conflict(Versioned(current.revision, decode(current.value)))
                }
                entries[id] = Versioned(1L, encode(state))
                return@withLock CasResult.Ok(1L)
            }
            if (current == null || current.revision != expectedRevision) {
                val currentVersioned = current?.let { Versioned(it.revision, decode(it.value)) }
                return@withLock CasResult.Conflict(currentVersioned)
            }
            val newRevision = current.revision + 1
            entries[id] = Versioned(newRevision, encode(state))
            CasResult.Ok(newRevision)
        }

    private fun encode(state: SessionState): String = PizcaJson.encodeToString(SessionState.serializer(), state)

    private fun decode(json: String): SessionState {
        val element = PizcaJson.parseToJsonElement(json).jsonObject
        val formatVersion = element["formatVersion"]?.jsonPrimitive?.intOrNull ?: SESSION_FORMAT_VERSION
        if (formatVersion != SESSION_FORMAT_VERSION) {
            throw IncompatibleSessionFormatException(formatVersion, SESSION_FORMAT_VERSION)
        }
        return PizcaJson.decodeFromJsonElement(SessionState.serializer(), element)
    }
}
