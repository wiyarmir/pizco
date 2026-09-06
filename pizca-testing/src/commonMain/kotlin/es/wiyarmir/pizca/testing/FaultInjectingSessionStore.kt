package es.wiyarmir.pizca.testing

import es.wiyarmir.pizca.SessionId
import es.wiyarmir.pizca.session.InMemorySessionStore
import es.wiyarmir.pizca.session.SessionState
import es.wiyarmir.pizca.session.SessionStore
import es.wiyarmir.pizca.session.StoreFailure
import es.wiyarmir.pizca.session.Versioned
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Wraps a store; raises `StoreFailure.Io` on the Nth compareAndSet, either before (state not
 * written) or after (state written, then the failure is raised).
 *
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

    context(_: Raise<StoreFailure>)
    override suspend fun load(id: SessionId): Versioned<SessionState>? = delegate.load(id)

    context(_: Raise<StoreFailure>)
    override suspend fun compareAndSet(id: SessionId, expectedRevision: Long?, state: SessionState): Long {
        val index = mutex.withLock { ++_writes }
        if (failBeforeWrite == index) {
            raise(StoreFailure.Io("injected fault before write $index"))
        }
        val revision = delegate.compareAndSet(id, expectedRevision, state)
        mutex.withLock { _history.add(state) }
        if (failAfterWrite == index) {
            raise(StoreFailure.Io("injected fault after write $index"))
        }
        return revision
    }

    public fun reset() {
        _writes = 0
        _history.clear()
    }
}
