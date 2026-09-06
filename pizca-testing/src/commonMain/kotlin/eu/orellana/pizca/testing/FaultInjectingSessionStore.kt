package eu.orellana.pizca.testing

import eu.orellana.pizca.SessionId
import eu.orellana.pizca.session.CasResult
import eu.orellana.pizca.session.InMemorySessionStore
import eu.orellana.pizca.session.SessionState
import eu.orellana.pizca.session.SessionStore
import eu.orellana.pizca.session.Versioned
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Wraps a store; throws FaultInjectedException on the Nth compareAndSet, either before (state not written) or after (state written, then throw). */
public class FaultInjectedException(message: String) : RuntimeException(message)

/**
 * Not thread-safe beyond the internal Mutex guarding the write counter: concurrent calls are
 * serialized against each other for the purpose of counting, but [writes]/[history] are otherwise
 * unprotected against unrelated concurrent mutation.
 */
public class FaultInjectingSessionStore(private val delegate: SessionStore = InMemorySessionStore()) : SessionStore {
    private val mutex = Mutex()
    private var _writes = 0
    private val _history = mutableListOf<SessionState>()

    public var failBeforeWrite: Int? = null
    public var failAfterWrite: Int? = null

    public val writes: Int get() = _writes
    public val history: List<SessionState> get() = _history

    override suspend fun load(id: SessionId): Versioned<SessionState>? = delegate.load(id)

    override suspend fun compareAndSet(id: SessionId, expectedRevision: Long?, state: SessionState): CasResult {
        val index = mutex.withLock { ++_writes }
        if (failBeforeWrite == index) {
            throw FaultInjectedException("fault injected before write $index")
        }
        val result = delegate.compareAndSet(id, expectedRevision, state)
        if (result is CasResult.Ok) {
            mutex.withLock { _history.add(state) }
        }
        if (failAfterWrite == index) {
            throw FaultInjectedException("fault injected after write $index")
        }
        return result
    }

    public fun reset() {
        _writes = 0
        _history.clear()
    }
}
