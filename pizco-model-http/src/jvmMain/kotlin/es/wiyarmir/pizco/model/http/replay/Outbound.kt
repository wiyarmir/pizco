package es.wiyarmir.pizco.model.http.replay

import io.ktor.client.request.HttpRequestData
import io.ktor.content.TextContent
import io.ktor.http.HeadersBuilder
import io.ktor.http.HttpHeaders
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.OutgoingContent
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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
  val body = maskImageData(Json.parseToJsonElement(text) as JsonObject)
  if (maskBodyFields.isEmpty()) return body
  return buildJsonObject {
    body.forEach { (key, value) -> put(key, if (key in maskBodyFields) MASK else value) }
  }
}

/**
 * Replaces every inline image in [body] with its digest and size, so a fixture never holds image
 * bytes: each `image_url.url` beginning `data:` becomes `data:<mediaType>;sha256=<hex>;bytes=<n>`,
 * computed over the decoded bytes. Applied to the recorded and the replayed side alike, so the two
 * still compare equal exactly when the images are.
 */
internal fun maskImageData(body: JsonObject): JsonObject = masked(body) as JsonObject

private fun masked(element: JsonElement): JsonElement =
  when (element) {
    is JsonArray -> JsonArray(element.map(::masked))
    is JsonObject ->
      buildJsonObject {
        element.forEach { (key, value) ->
          val url = (value as? JsonObject)?.get("url") as? JsonPrimitive
          if (
            key == "image_url" && url != null && url.isString && url.content.startsWith("data:")
          ) {
            put(key, JsonObject(value + ("url" to JsonPrimitive(digestUrl(url.content)))))
          } else {
            put(key, masked(value))
          }
        }
      }
    else -> element
  }

private fun digestUrl(url: String): String {
  val header = url.substringBefore(',')
  require(header.endsWith(";base64") && ',' in url) {
    "cannot mask a data: URL that is not base64: ${header.take(64)}"
  }
  val mediaType = header.removePrefix("data:").removeSuffix(";base64")
  val bytes = Base64.getDecoder().decode(url.substringAfter(','))
  val sha256 =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
  return "data:$mediaType;sha256=$sha256;bytes=${bytes.size}"
}
