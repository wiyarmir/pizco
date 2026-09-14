package es.wiyarmir.pizco.example.session

import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.session.PendingConfirmation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The [EventSink] the owner passes to every operation.
 *
 * Core invokes a sink inline on the run's coroutine, so all writes here happen on one coroutine;
 * the reads, however, come from the UI and from tests on other threads, so the whole observation is
 * one immutable value in a single [MutableStateFlow] updated with [update] — a compare-and-set on
 * that flow is the only mechanism protecting it, and no reader can see half of an update.
 *
 * The event log is bounded to the last [maxEvents] events: it exists so a test can assert on the
 * order and shape of what core emitted, not as an audit trail.
 */
class EventCollector(private val maxEvents: Int = 200) : EventSink {
  private val _collected = MutableStateFlow(Collected())

  val collected: StateFlow<Collected> = _collected.asStateFlow()

  /** Drops the streamed text and the recorded run of the previous operation. The log survives. */
  fun startOperation() {
    _collected.update { Collected(events = it.events) }
  }

  override suspend fun emit(event: RunEvent) {
    _collected.update { current ->
      val events = (current.events + event).let { if (it.size > maxEvents) it.drop(1) else it }
      when (event) {
        is RunEvent.RunStarted -> current.copy(runId = event.runId, events = events)
        is RunEvent.TextDelta ->
          current.copy(streamedText = current.streamedText + event.text, events = events)
        is RunEvent.ConfirmationRequired ->
          current.copy(lastConfirmation = event.pending, events = events)
        // A run that answered without streaming — a non-streaming adapter, or a model that sent
        // its whole answer in the terminal response — has nothing in [Collected.streamedText], and
        // that field is the only answer the screen draws. The terminal text fills an empty display
        // and never appends to a streamed one: when deltas arrived, the streamed accumulation is
        // what the user watched and it wins.
        is RunEvent.RunFinished ->
          current.copy(
            streamedText = current.streamedText.ifEmpty { terminalText(event.result) },
            lastResult = event.result,
            events = events,
          )
        else -> current.copy(events = events)
      }
    }
  }

  /** The answer a terminal [RunResult] carries, or "" for one that answers nothing. */
  private fun terminalText(result: RunResult): String =
    when (result) {
      is RunResult.Completed -> result.text
      is RunResult.AwaitingInput -> result.question
      else -> ""
    }

  data class Collected(
    val streamedText: String = "",
    val runId: RunId? = null,
    val lastConfirmation: PendingConfirmation? = null,
    val lastResult: RunResult? = null,
    val events: List<RunEvent> = emptyList(),
  )
}
