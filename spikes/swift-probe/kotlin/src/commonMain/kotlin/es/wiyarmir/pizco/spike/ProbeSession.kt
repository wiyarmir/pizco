package es.wiyarmir.pizco.spike

import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedModelAdapter.Companion.call
import es.wiyarmir.pizco.testing.ScriptedModelAdapter.Companion.text
import es.wiyarmir.pizco.testing.echoArgs
import es.wiyarmir.pizco.testing.echoTool
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** What a Swift caller gets back from one [ProbeSession.send]: no Kotlin-only types. */
data class ProbeResult(val kind: String, val text: String, val toolCalls: Int)

/**
 * A spike-local, deliberately narrow wrapper over [Session] — **not** a production facade.
 *
 * Everything Swift finds awkward about the direct API is hidden here on purpose: `suspend`
 * functions become callbacks, `Either` becomes a nullable error string, the `RunResult` hierarchy
 * becomes a `kind` string, and the run's events are counted on this side of the boundary.
 *
 * The scripted adapter answers the first turn with a call to `echo` and the second with the text
 * `Done!`, so one `send` is a full model → tool → model round trip with a deterministic result.
 *
 * Concurrency: everything the wrapper owns (the scope, the per-send counter) is confined to the
 * main dispatcher — [MainScope] launches there and the [EventSink] is invoked inline on the run's
 * own coroutine — so the counter needs no further protection, and callbacks reach Swift on the main
 * queue.
 */
class ProbeSession {
  private val scope = MainScope()

  private val session =
    Session(
      SessionId("probe"),
      SessionConfig(
        adapter = ScriptedModelAdapter(listOf(call("echo", echoArgs("hi")), text("Done!"))),
        tools = ToolRegistry.build { add(echoTool()) },
        instructions = "probe",
      ),
    )

  /** Invokes [callback] with a store-failure description, or `null` when the session opened. */
  fun open(callback: (String?) -> Unit) {
    scope.launch { callback(session.open().fold({ it.toString() }, { null })) }
  }

  fun send(text: String, callback: (ProbeResult) -> Unit) {
    scope.launch {
      var toolCalls = 0
      val result =
        session.send(text, EventSink { event -> if (event is RunEvent.ActionStarted) toolCalls++ })
      callback(result.toProbeResult(toolCalls))
    }
  }

  /** Cancels the wrapper-owned scope; pending callbacks are dropped with it. */
  fun close() {
    scope.cancel()
  }
}

private fun RunResult.toProbeResult(toolCalls: Int): ProbeResult =
  when (this) {
    is RunResult.Completed -> ProbeResult("completed", text, toolCalls)
    is RunResult.AwaitingInput -> ProbeResult("awaiting_input", question, toolCalls)
    is RunResult.AwaitingConfirmation ->
      ProbeResult("awaiting_confirmation", pending.actionKey.value, toolCalls)
    is RunResult.Exhausted -> ProbeResult("exhausted", limit.toString(), toolCalls)
    is RunResult.Failed -> ProbeResult("failed", "${failure.code}: ${failure.message}", toolCalls)
    is RunResult.RecoveryRequired -> ProbeResult("recovery_required", action.toolName, toolCalls)
    is RunResult.Busy -> ProbeResult("busy", runId.value, toolCalls)
  }
