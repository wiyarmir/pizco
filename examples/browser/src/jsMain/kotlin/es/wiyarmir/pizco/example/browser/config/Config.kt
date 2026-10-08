package es.wiyarmir.pizco.example.browser.config

import kotlinx.browser.window
import org.w3c.dom.url.URLSearchParams

/** Runtime configuration from the query string. No credential is ever read from it. */
data class Config(
  val adapter: String,
  val script: String?,
  val baseUrl: String?,
  val model: String?,
  val sessionId: String,
  val gate: String?,
  val dbName: String,
) {
  companion object {
    fun fromLocation(): Config {
      val p = URLSearchParams(window.location.search)
      return Config(
        adapter = p.get("adapter") ?: "http",
        script = p.get("script"),
        baseUrl = p.get("baseUrl"),
        model = p.get("model"),
        sessionId = p.get("session") ?: "browser-session",
        gate = p.get("gate"),
        dbName = p.get("db") ?: "pizco",
      )
    }
  }
}
