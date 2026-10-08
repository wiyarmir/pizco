package es.wiyarmir.pizco.example.browser.testing

import arrow.core.raise.either
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.example.browser.storage.IndexedDbPlanRepository
import es.wiyarmir.pizco.example.browser.storage.IndexedDbSessionStore
import es.wiyarmir.pizco.examples.dinner.RecipeId
import es.wiyarmir.pizco.examples.dinner.SaveOperation
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.StoreFailure
import kotlin.js.Date
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import org.w3c.dom.MessageEvent

/**
 * Commands from Playwright (spec §5.2), delivered with `window.postMessage` on the target page.
 * Results are written to `[data-testid=hook-result]` as JSON text.
 *
 * Only messages the page posted to itself are honoured (same source window, same origin): any other
 * window that can reach this one, an opener or a frame, must not drive the stores.
 */
class TestHook(
  private val scope: CoroutineScope,
  private val sessionId: SessionId,
  private val store: IndexedDbSessionStore,
  private val repository: IndexedDbPlanRepository,
  private val lastLoaded: () -> Pair<Long, SessionState>?,
) {
  fun install() {
    window.addEventListener(
      "message",
      { event ->
        val message = event as MessageEvent
        if (message.source != window || message.origin != window.location.origin) {
          return@addEventListener
        }
        val data = message.data.asDynamic()
        when (data?.type as? String) {
          "cas" -> command { cas(string(data, "marker")) }
          "commit" ->
            command {
              val op =
                SaveOperation(
                  string(data, "planId"),
                  int(data, "baseRevision"),
                  int(data, "servings"),
                  strings(data, "recipeIds").map(::RecipeId),
                )
              val key = if (data.key == null) null else string(data, "key")
              commit(op, key)
            }
          else -> {}
        }
      },
    )
  }

  /**
   * Parses and runs one command. A malformed field or a failing store call writes
   * `{"error":"<message>"}` to `hook-result`, so a test sees the failure instead of waiting for a
   * result that never comes.
   */
  private fun command(block: suspend () -> Unit) {
    scope.launch {
      try {
        block()
      } catch (e: dynamic) {
        if (e is CancellationException) throw e
        val message = (e?.message as? String) ?: "$e"
        result("""{"error":${JsonPrimitive(message)}}""")
      }
    }
  }

  private fun string(data: dynamic, name: String): String =
    data[name] as? String ?: throw IllegalArgumentException("$name must be a string")

  private fun int(data: dynamic, name: String): Int =
    (data[name] as? Number)?.toInt() ?: throw IllegalArgumentException("$name must be a number")

  private fun strings(data: dynamic, name: String): List<String> {
    val value = data[name]
    require(js("Array").isArray(value) as Boolean) { "$name must be an array of strings" }
    return (value as Array<dynamic>).map {
      it as? String ?: throw IllegalArgumentException("$name must be an array of strings")
    }
  }

  /** Writes a trailing `marker:` user message against the last revision this page loaded. */
  private suspend fun cas(marker: String) {
    val (revision, state) = lastLoaded() ?: return result("""{"error":"nothing loaded"}""")
    val marked = state.copy(transcript = state.transcript + Message.User("marker:$marker"))
    val r = either { store.compareAndSet(sessionId, revision, marked) }
    result(
      r.fold(
        { f ->
          when (f) {
            is StoreFailure.Conflict ->
              """{"outcome":"conflict","current":${f.current?.revision}}"""
            else -> """{"outcome":"error","kind":"${f::class.simpleName}"}"""
          }
        },
        { rev -> """{"outcome":"ok","revision":$rev}""" },
      )
    )
  }

  private suspend fun commit(op: SaveOperation, key: String?) {
    val r = repository.commit(op, key, Date.now().toLong())
    result(
      r.fold(
        { c -> """{"outcome":"conflict","kind":"${c::class.simpleName}"}""" },
        { c -> """{"outcome":"ok","operationId":"${c.operationId}","revision":${c.revision}}""" },
      )
    )
  }

  private fun result(json: String) {
    document.querySelector("[data-testid=hook-result]")?.textContent = json
  }
}
