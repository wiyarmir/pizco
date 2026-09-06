package eu.orellana.pizca.session

import eu.orellana.pizca.SessionId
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

        val result = store.compareAndSet(SessionId("s1"), null, state())

        assertEquals(CasResult.Ok(1L), result)
    }

    @Test
    fun creatingAgainWithNullExpectedRevisionConflicts() = runTest {
        val store = InMemorySessionStore()
        val id = SessionId("s1")
        store.compareAndSet(id, null, state())

        val result = store.compareAndSet(id, null, state())

        assertIs<CasResult.Conflict>(result)
        val current = assertNotNull(result.current)
        assertEquals(1L, current.revision)
    }

    @Test
    fun casWithStaleRevisionConflictsCarryingCurrent() = runTest {
        val store = InMemorySessionStore()
        val id = SessionId("s1")
        store.compareAndSet(id, null, state())

        val result = store.compareAndSet(id, 0L, state(modelId = "m2"))

        assertIs<CasResult.Conflict>(result)
        val current = assertNotNull(result.current)
        assertEquals(1L, current.revision)
        assertEquals("m1", current.value.modelId)
    }

    @Test
    fun casWithCorrectRevisionSucceeds() = runTest {
        val store = InMemorySessionStore()
        val id = SessionId("s1")
        store.compareAndSet(id, null, state())

        val result = store.compareAndSet(id, 1L, state(modelId = "m2"))

        assertEquals(CasResult.Ok(2L), result)
    }

    @Test
    fun loadReturnsAnEqualButNotIdenticalCopy() = runTest {
        val store = InMemorySessionStore()
        val id = SessionId("s1")
        val original = state()
        store.compareAndSet(id, null, original)

        val loaded = store.load(id)

        assertNotNull(loaded)
        assertEquals(original, loaded.value)
        assertEquals(false, original === loaded.value)
    }

    @Test
    fun loadingUnknownSessionReturnsNull() = runTest {
        val store = InMemorySessionStore()

        val loaded = store.load(SessionId("missing"))

        assertNull(loaded)
    }

    @Test
    fun loadingAnIncompatibleFormatVersionThrows() = runTest {
        val store = InMemorySessionStore()
        val id = SessionId("s1")
        store.compareAndSet(id, null, state().copy(formatVersion = 99))

        try {
            store.load(id)
            error("expected IncompatibleSessionFormatException")
        } catch (e: IncompatibleSessionFormatException) {
            assertEquals(99, e.found)
            assertEquals(SESSION_FORMAT_VERSION, e.expected)
        }
    }
}
