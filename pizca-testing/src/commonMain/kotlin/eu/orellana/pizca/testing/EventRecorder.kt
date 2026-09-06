package eu.orellana.pizca.testing

import eu.orellana.pizca.runtime.EventSink
import eu.orellana.pizca.runtime.RunEvent
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

public class EventRecorder : EventSink {
    private val mutex = Mutex()
    private val _events = mutableListOf<RunEvent>()

    public val events: List<RunEvent> get() = _events

    override suspend fun emit(event: RunEvent) {
        mutex.withLock { _events.add(event) }
    }

    public inline fun <reified T : RunEvent> ofType(): List<T> = events.filterIsInstance<T>()
}
