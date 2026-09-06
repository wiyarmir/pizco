package es.wiyarmir.pizca.session

import es.wiyarmir.pizca.SessionId
import arrow.core.raise.either
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

private fun state(sessionId: SessionId = SessionId("s1"), modelId: String = "m1") =
    SessionState(sessionId = sessionId, modelId = modelId)

class InMemorySessionStoreTest {
    @Test
    fun creatingWithNullExpectedRevisionSucceeds() = runTest {
        val store = InMemorySessionStore()

        val result = either { store.compareAndSet(SessionId("s1"), null, state()) }

        assertEquals(1L, result.getOrNull())
    }

    @Test
    fun creatingAgainWithNullExpectedRevisionConflicts() = runTest {
        val store = InMemorySessionStore()
        val id = SessionId("s1")
        either { store.compareAndSet(id, null, state()) }

        val result = either { store.compareAndSet(id, null, state()) }

        val failure = assertIs<StoreFailure.Conflict>(result.leftOrNull())
        val current = assertNotNull(failure.current)
        assertEquals(1L, current.revision)
    }

    @Test
    fun casWithStaleRevisionConflictsCarryingCurrent() = runTest {
        val store = InMemorySessionStore()
        val id = SessionId("s1")
        either { store.compareAndSet(id, null, state()) }

        val result = either { store.compareAndSet(id, 0L, state(modelId = "m2")) }

        val failure = assertIs<StoreFailure.Conflict>(result.leftOrNull())
        val current = assertNotNull(failure.current)
        assertEquals(1L, current.revision)
        assertEquals("m1", current.value.modelId)
    }

    @Test
    fun casWithCorrectRevisionSucceeds() = runTest {
        val store = InMemorySessionStore()
        val id = SessionId("s1")
        either { store.compareAndSet(id, null, state()) }

        val result = either { store.compareAndSet(id, 1L, state(modelId = "m2")) }

        assertEquals(2L, result.getOrNull())
    }

    @Test
    fun loadReturnsAnEqualButNotIdenticalCopy() = runTest {
        val store = InMemorySessionStore()
        val id = SessionId("s1")
        val original = state()
        either { store.compareAndSet(id, null, original) }

        val loaded = either { store.load(id) }.getOrNull()

        assertNotNull(loaded)
        assertEquals(original, loaded.value)
        assertEquals(false, original === loaded.value)
    }

    @Test
    fun loadingUnknownSessionReturnsNull() = runTest {
        val store = InMemorySessionStore()

        val loaded = either { store.load(SessionId("missing")) }

        assertNull(loaded.getOrNull())
    }

    @Test
    fun loadingAnIncompatibleFormatVersionRaisesIncompatibleFormat() = runTest {
        val store = InMemorySessionStore()
        val id = SessionId("s1")
        either { store.compareAndSet(id, null, state().copy(formatVersion = 99)) }

        val loaded = either { store.load(id) }

        val failure = assertIs<StoreFailure.IncompatibleFormat>(loaded.leftOrNull())
        assertEquals(99, failure.found)
        assertEquals(SESSION_FORMAT_VERSION, failure.expected)
    }
}
