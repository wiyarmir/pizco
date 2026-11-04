package es.wiyarmir.pizco.example.browser.ui

import es.wiyarmir.pizco.example.browser.session.BrowserSessionOwner
import es.wiyarmir.pizco.example.browser.session.UiState
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.w3c.dom.Element
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement

/**
 * Draws [UiState] into the `<main>` root and wires its controls to the owner. Plain DOM, built once
 * and updated in place. [owner] is read on each click: it is null until the database has opened,
 * and a click before then does nothing.
 *
 * The API key lives in the password field. It is written to `localStorage["pizco.apiKey"]` only
 * while the `remember-key` box is checked, and removed from there when it is unchecked; nothing
 * else stores it.
 */
class Renderer(
  private val root: Element,
  private val scope: CoroutineScope,
  private val owner: () -> BrowserSessionOwner?,
) {
  private fun el(tag: String, testId: String, text: String = ""): HTMLElement {
    val e = document.createElement(tag) as HTMLElement
    e.setAttribute("data-testid", testId)
    e.textContent = text
    return e
  }

  private fun input(testId: String, type: String = "text"): HTMLInputElement =
    (el("input", testId) as HTMLInputElement).also { it.type = type }

  private fun button(testId: String, label: String, onClick: () -> Unit): HTMLButtonElement =
    (el("button", testId, label) as HTMLButtonElement).also { b ->
      b.addEventListener("click", { onClick() })
    }

  private fun row(label: String, value: HTMLElement): HTMLElement {
    val p = document.createElement("p") as HTMLElement
    p.appendChild(document.createTextNode("$label: "))
    p.appendChild(value)
    return p
  }

  private fun group(vararg children: HTMLElement): HTMLElement {
    val div = document.createElement("div") as HTMLElement
    children.forEach { div.appendChild(it) }
    return div
  }

  private val phase = el("span", "phase")
  private val detail = el("span", "detail")
  private val revision = el("span", "revision")
  private val streamed = el("span", "streamed")
  private val ledger = el("span", "ledger")
  private val planRevision = el("span", "plan-revision")
  private val busyRefusals = el("span", "busy-refusals")
  private val lastResult = el("span", "last-result")
  private val marker = el("span", "marker")
  private val prompt = input("prompt")
  private val answerText = input("answer-text")
  private val apiKeyField = input("api-key", "password")
  private val rememberKey = input("remember-key", "checkbox")

  /** Set once by the afterCommit gate; the hold is never released in the page. */
  private var committed = false

  init {
    root.textContent = ""
    root.appendChild(
      group(
        row("phase", phase),
        row("detail", detail),
        row("revision", revision),
        row("streamed", streamed),
        row("ledger", ledger),
        row("plan revision", planRevision),
        row("busy refusals", busyRefusals),
        row("last result", lastResult),
        row("marker", marker),
      )
    )
    root.appendChild(
      group(
        prompt,
        button("send", "Send") { owner()?.send(prompt.value) },
        button("cancel", "Cancel") { scope.launch { owner()?.cancel() } },
        button("recreate", "Recreate session") { owner()?.recreate() },
      )
    )
    root.appendChild(
      group(
        answerText,
        button("answer", "Answer") { owner()?.answer(answerText.value) },
        button("approve", "Approve") { owner()?.approve() },
        button("reject", "Reject") { owner()?.reject() },
        button("recover", "Recover from ledger") { owner()?.recoverFromLedger() },
      )
    )
    val rememberLabel = document.createElement("label") as HTMLElement
    rememberLabel.appendChild(rememberKey)
    rememberLabel.appendChild(document.createTextNode(" remember key"))
    root.appendChild(group(apiKeyField, rememberLabel))
    root.appendChild(
      group(
        row("hook result", el("span", "hook-result")),
        row("hook read", el("span", "hook-read")),
      )
    )
    storedKey()?.let {
      apiKeyField.value = it
      rememberKey.checked = true
    }
    rememberKey.addEventListener("change", { persistKey() })
    apiKeyField.addEventListener("input", { persistKey() })
  }

  /** The key as typed now; read by the HTTP adapter when it first generates. */
  fun apiKey(): String? = apiKeyField.value.takeIf { it.isNotBlank() }

  fun render(state: UiState) {
    phase.textContent = state.phase
    detail.textContent = state.pendingQuestion ?: state.detail
    revision.textContent = state.revision?.toString() ?: ""
    streamed.textContent = state.streamed
    ledger.textContent = state.ledgerSize.toString()
    planRevision.textContent = state.planRevision?.toString() ?: ""
    busyRefusals.textContent = state.busyRefusals.toString()
    lastResult.textContent = state.lastResultCode ?: ""
    val ready = if (committed) "committed" else state.ready
    if (ready != null) root.setAttribute("data-ready", ready)
    else root.removeAttribute("data-ready")
  }

  /** The afterCommit gate is holding `save_plan` after its commit. */
  fun markCommitted() {
    committed = true
    root.setAttribute("data-ready", "committed")
  }

  /** The last `marker:` message of the loaded transcript, or empty. */
  fun showMarker(text: String?) {
    marker.textContent = text ?: ""
  }

  private fun storedKey(): String? =
    try {
      window.localStorage.getItem(KEY_STORAGE)?.takeIf { it.isNotBlank() }
    } catch (e: dynamic) {
      null
    }

  private fun persistKey() {
    try {
      if (rememberKey.checked && apiKeyField.value.isNotBlank()) {
        window.localStorage.setItem(KEY_STORAGE, apiKeyField.value)
      } else {
        window.localStorage.removeItem(KEY_STORAGE)
      }
    } catch (e: dynamic) {
      console.warn("localStorage unavailable; the key is kept in memory only")
    }
  }

  private companion object {
    const val KEY_STORAGE = "pizco.apiKey"
  }
}
