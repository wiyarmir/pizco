package es.wiyarmir.pizco.example.browser

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.example.browser.config.Config
import es.wiyarmir.pizco.example.browser.config.LazyHttpAdapter
import es.wiyarmir.pizco.example.browser.config.scriptedAdapter
import es.wiyarmir.pizco.example.browser.session.BrowserSessionOwner
import es.wiyarmir.pizco.example.browser.session.UiState
import es.wiyarmir.pizco.example.browser.storage.IndexedDbException
import es.wiyarmir.pizco.example.browser.storage.IndexedDbPlanRepository
import es.wiyarmir.pizco.example.browser.storage.IndexedDbSessionStore
import es.wiyarmir.pizco.example.browser.storage.PizcoDatabase
import es.wiyarmir.pizco.example.browser.testing.AfterCommitGate
import es.wiyarmir.pizco.example.browser.testing.PassThrough
import es.wiyarmir.pizco.example.browser.testing.TestHook
import es.wiyarmir.pizco.example.browser.ui.Renderer
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.session.SessionState
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

fun main() {
  val scope = MainScope()
  val config = Config.fromLocation()
  val root = document.getElementById("app") ?: return
  var owner: BrowserSessionOwner? = null
  val renderer = Renderer(root, scope) { owner }
  scope.launch {
    val db =
      try {
        PizcoDatabase.open(config.dbName)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Throwable) {
        val name = (e as? IndexedDbException)?.errorName ?: e::class.simpleName
        renderer.render(
          UiState(
            phase = "failed",
            detail = "database '${config.dbName}' could not be opened: $name: ${e.message}",
            lastResultCode = "store_error",
          )
        )
        return@launch
      }
    val store = IndexedDbSessionStore(db)
    val repository = IndexedDbPlanRepository(db)
    var lastLoaded: Pair<Long, SessionState>? = null
    val gate =
      if (config.gate == "afterCommit") AfterCommitGate { renderer.markCommitted() } else null
    val adapter: ModelAdapter =
      try {
        when (config.adapter) {
          "scripted" -> scriptedAdapter(config.script ?: "text")
          else -> LazyHttpAdapter(config) { renderer.apiKey() }
        }
      } catch (e: IllegalArgumentException) {
        renderer.render(UiState(phase = "failed", detail = e.message ?: "$e"))
        return@launch
      }
    val sessionId = SessionId(config.sessionId)
    val created =
      BrowserSessionOwner(scope, store, repository, adapter, sessionId, gate ?: PassThrough) { state
        ->
        renderer.render(state)
        owner?.session?.snapshots?.value?.let { snapshot ->
          lastLoaded = snapshot.revision to snapshot.state
          document.querySelector("[data-testid=hook-read]")?.textContent =
            snapshot.revision.toString()
          renderer.showMarker(
            snapshot.state.transcript
              .lastOrNull { it is Message.User && it.text.startsWith("marker:") }
              ?.let { (it as Message.User).text }
          )
        }
      }
    owner = created
    TestHook(scope, sessionId, store, repository) { lastLoaded }.install()
    window.addEventListener("pagehide", { created.cancelWithoutJoin() })
    created.open()
  }
}
