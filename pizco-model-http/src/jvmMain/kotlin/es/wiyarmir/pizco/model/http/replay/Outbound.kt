package es.wiyarmir.pizco.model.http.replay

import io.ktor.client.request.HttpRequestData
import io.ktor.content.TextContent
import io.ktor.http.HeadersBuilder
import io.ktor.http.HttpHeaders
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.OutgoingContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The sanitised view of an outbound call, shared by the recorder and the replayer: the replayer
 * sanitises too, so a credential can never reach a violation message either.
 */
internal fun HttpRequestData.sanitised(
  redactHeaders: Set<String>,
  maskBodyFields: Set<String> = emptySet(),
): RecordedRequest =
  RecordedRequest(
    method = method.value,
    path = url.encodedPath,
    headers = HeaderSanitiser.request(headersWithContentType(), redactHeaders),
    body = maskedBody(body, maskBodyFields),
  )

/** The headers as sent, including the content type the body carries out of band. */
private fun HttpRequestData.headersWithContentType() =
  HeadersBuilder()
    .apply {
      appendAll(headers)
      if (HttpHeaders.ContentType !in headers) {
        body.contentType?.let { append(HttpHeaders.ContentType, it.toString()) }
      }
    }
    .build()

private val MASK = JsonPrimitive("<redacted>")

private fun maskedBody(content: OutgoingContent, maskBodyFields: Set<String>): JsonObject {
  val text =
    when (content) {
      is TextContent -> content.text
      is ByteArrayContent -> content.bytes().decodeToString()
      else -> error("cannot record a ${content::class.simpleName} request body")
    }
  val body = Json.parseToJsonElement(text) as JsonObject
  if (maskBodyFields.isEmpty()) return body
  return buildJsonObject {
    body.forEach { (key, value) -> put(key, if (key in maskBodyFields) MASK else value) }
  }
}
