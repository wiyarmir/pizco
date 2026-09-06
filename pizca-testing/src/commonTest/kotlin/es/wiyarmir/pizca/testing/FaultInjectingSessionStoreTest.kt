package es.wiyarmir.pizca.testing

import es.wiyarmir.pizca.SessionId
import es.wiyarmir.pizca.session.InMemorySessionStore
import es.wiyarmir.pizca.session.SessionState
import es.wiyarmir.pizca.session.StoreFailure
import arrow.core.raise.either
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.runTest

private fun state(modelId: String = "m1") = SessionState(sessionId = SessionId("s1"), modelId = modelId)

class FaultInjectingSessionStoreTest {
    @Test
    fun failBeforeWriteThrowsWithoutDelegatingThatCall() = runTest {
        val delegate = InMemorySessionStore()
        val store = FaultInjectingSessionStore(delegate)
        store.failBeforeWrite = 2
        val id = SessionId("s1")
        either { store.compareAndSet(id, null, state()) }

        val result = either { store.compareAndSet(id, 1L, state(modelId = "m2")) }

        assertIs<StoreFailure.Io>(result.leftOrNull())

        val current = either { delegate.load(id) }.getOrNull()
        assertEquals(1L, current?.revision)
        assertEquals("m1", current?.value?.modelId)
    }

    @Test
    fun failAfterWriteThrowsAfterDelegatingThatCall() = runTest {
        val delegate = InMemorySessionStore()
        val store = FaultInjectingSessionStore(delegate)
        store.failAfterWrite = 2
        val id = SessionId("s1")
        either { store.compareAndSet(id, null, state()) }

        val result = either { store.compareAndSet(id, 1L, state(modelId = "m2")) }

        assertIs<StoreFailure.Io>(result.leftOrNull())

        val current = either { delegate.load(id) }.getOrNull()
        assertEquals(2L, current?.revision)
        assertEquals("m2", current?.value?.modelId)
    }

    @Test
    fun writesCountsEveryCompareAndSetCall() = runTest {
        val store = FaultInjectingSessionStore()
        val id = SessionId("s1")

        either { store.compareAndSet(id, null, state()) }
        either { store.compareAndSet(id, 1L, state(modelId = "m2")) }

        assertEquals(2, store.writes)
    }

    @Test
    fun historyRecordsOnlySuccessfulWrites() = runTest {
        val store = FaultInjectingSessionStore()
        val id = SessionId("s1")

        either { store.compareAndSet(id, null, state()) }
        either { store.compareAndSet(id, 0L, state(modelId = "conflicted")) }

        assertEquals(1, store.history.size)
        assertEquals("m1", store.history[0].modelId)
    }

    @Test
    fun resetClearsCountersAndHistoryButKeepsDelegateState() = runTest {
        val store = FaultInjectingSessionStore()
        val id = SessionId("s1")
        either { store.compareAndSet(id, null, state()) }

        store.reset()

        assertEquals(0, store.writes)
        assertEquals(emptyList(), store.history)
        assertEquals(2L, either { store.compareAndSet(id, 1L, state(modelId = "m2")) }.getOrNull())
    }
}
