package es.wiyarmir.pizco.testing

import arrow.core.raise.either
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.StoreFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

class CountingStoreTest {
  private val id = SessionId("s")

  private fun state(n: Int) = SessionState(sessionId = id, modelId = "m", droppedMessages = n)

  @Test
  fun countsAcknowledgedPersistsAndExposesDurableState() = runTest {
    val store = CountingStore(InMemorySessionStore())
    val first = either { store.compareAndSet(id, null, state(1)) }
    assertEquals(1, store.persistCount)
    assertEquals(first.getOrNull(), store.lastAcknowledgedRevision)
    assertEquals(1, store.durable(id)!!.value.droppedMessages)
  }

  @Test
  fun refuseNextFiresOnceAndDoesNotWrite() = runTest {
    val store = CountingStore(InMemorySessionStore())
    either { store.compareAndSet(id, null, state(1)) }
    val rev = store.lastAcknowledgedRevision
    store.refuseNext("slot-1")
    val refused = either { store.compareAndSet(id, rev, state(2)) }
    val failure = assertIs<StoreFailure.Io>(refused.leftOrNull())
    assertEquals("fixture:slot-1", failure.message)
    assertEquals(listOf("slot-1"), store.refusals)
    assertEquals(1, store.persistCount)
    assertEquals(1, store.durable(id)!!.value.droppedMessages)
    val ok = either { store.compareAndSet(id, rev, state(3)) }
    assertNull(ok.leftOrNull())
    assertEquals(2, store.persistCount)
  }
}
