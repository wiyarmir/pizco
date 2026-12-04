package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelRequest
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The host request's versioned wire contract (P-12). */
class HostModelJsonTest {

  private val bytes = ByteArray(300) { (it * 7).toByte() }
  private val ref = ImageRef("img-1", "image/png", bytes.size.toLong(), "a".repeat(64))

  private val request =
    ModelRequest(
      instructions = "describe it",
      messages = listOf(Message.User(listOf(UserPart.Text("what is this?"), UserPart.Image(ref)))),
      tools = emptyList(),
      limits = GenerationLimits(),
      images = mapOf(ref to bytes),
    )

  @Test
  fun formatTwoIsAlwaysWrittenWithImages() {
    val json = encodeHostRequest(request)

    assertContains(json, "\"format\":2")
    val images = PizcoJson.parseToJsonElement(json).jsonObject.getValue("images").jsonArray
    val image = images.single().jsonObject
    assertEquals("img-1", image.getValue("id").jsonPrimitive.content)
    assertEquals("image/png", image.getValue("mediaType").jsonPrimitive.content)
    assertEquals(300L, image.getValue("byteCount").jsonPrimitive.content.toLong())
    assertEquals("a".repeat(64), image.getValue("sha256").jsonPrimitive.content)
    assertContentEquals(bytes, Base64.decode(image.getValue("data").jsonPrimitive.content))

    val decoded = assertRight(decodeHostRequest(json))
    assertEquals(2, decoded.format)
    assertEquals(request.messages, decoded.messages)
  }

  @Test
  fun missingFormatIsRejected() {
    val json = encodeHostRequest(request).replace("\"format\":2,", "")
    assertTrue("\"format\"" !in json, json)

    assertLeft(decodeHostRequest(json))
  }

  @Test
  fun formatOneIsRejected() {
    val json = encodeHostRequest(request).replace("\"format\":2", "\"format\":1")

    assertContains(assertLeft(decodeHostRequest(json)), "format 1")
  }

  private fun <T> assertRight(either: arrow.core.Either<String, T>): T =
    either.fold({ throw AssertionError("expected a decoded request, got: $it") }, { it })

  private fun assertLeft(either: arrow.core.Either<String, *>): String =
    either.fold({ it }, { throw AssertionError("expected a rejection, got: $it") })
}
