package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.testing.EventRecorder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest

class CompositeSinkTest {

  private val runId = RunId("run-1")
  private val events =
    listOf(
      RunEvent.RunStarted(runId),
      RunEvent.TextDelta(runId, "hello"),
      RunEvent.TurnStarted(runId, turn = 1, allowedTools = setOf("search_recipes")),
    )

  @Test
  fun everySinkReceivesEveryEventInOrder() = runTest {
    val first = EventRecorder()
    val second = EventRecorder()

    val composite = CompositeSink(listOf(first, second))
    events.forEach { composite.emit(it) }

    assertEquals(events, first.events)
    assertEquals(events, second.events)
  }

  @Test
  fun sinksAreCalledInDeclarationOrderPerEvent() = runTest {
    val calls = mutableListOf<String>()
    fun sink(name: String) = EventSink { calls += "$name:${it::class.simpleName}" }

    CompositeSink(listOf(sink("a"), sink("b"))).let { composite ->
      composite.emit(events[0])
      composite.emit(events[1])
    }

    assertEquals(listOf("a:RunStarted", "b:RunStarted", "a:TextDelta", "b:TextDelta"), calls)
  }

  /** Fail-fast: the throwing sink's failure reaches the engine and later sinks miss that event. */
  @Test
  fun aThrowingSinkPropagatesAndStopsTheFan() = runTest {
    val later = EventRecorder()
    val composite = CompositeSink(listOf(EventSink { error("sink boom") }, later))

    val thrown = assertFailsWith<IllegalStateException> { composite.emit(events[0]) }

    assertEquals("sink boom", thrown.message)
    assertEquals(emptyList(), later.events)
  }

  @Test fun anEmptyCompositeIsANoOp() = runTest { CompositeSink(emptyList()).emit(events[0]) }
}
