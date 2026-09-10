package es.wiyarmir.pizco.model.http.replay

import io.ktor.http.Headers

/**
 * Removes credential-bearing headers from a recording, in both directions.
 *
 * Header names are case-insensitive on the wire, so the comparison is too: a server that answers
 * `SET-COOKIE` and a client that sends `AUTHORIZATION` must both be caught. The lists are fixed
 * rather than configurable for the known credential carriers, and extended by the caller with
 * [redact] for whatever `OpenAiChatConfig.extraHeaders` carries — the adapter lets a host put its
 * own credential in a header of its own naming, and only the host knows that name.
 */
internal object HeaderSanitiser {

  private val REQUEST_SECRETS =
    setOf(
      "authorization",
      "proxy-authorization",
      "cookie",
      "api-key",
      "x-api-key",
      "openai-organization",
      "openai-project",
    )

  private val RESPONSE_SECRETS = setOf("set-cookie")

  fun request(headers: Headers, redact: Set<String>): Map<String, String> =
    sanitise(headers, REQUEST_SECRETS, redact)

  fun response(headers: Headers, redact: Set<String>): Map<String, String> =
    sanitise(headers, RESPONSE_SECRETS, redact)

  private fun sanitise(
    headers: Headers,
    secrets: Set<String>,
    redact: Set<String>,
  ): Map<String, String> {
    val removed = secrets + redact.map { it.lowercase() }
    return headers
      .entries()
      .filterNot { it.key.lowercase() in removed }
      .associate { it.key to it.value.joinToString(", ") }
  }
}
