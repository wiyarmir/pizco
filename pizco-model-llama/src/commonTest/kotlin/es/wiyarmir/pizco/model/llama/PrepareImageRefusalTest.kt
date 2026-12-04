package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PrepareImageRefusalTest {

  private val ref =
    ImageRef(
      "img",
      "image/png",
      1,
      "ca358758f6d27e6cf45272937977a748fd88391db679ceda7dc7bf1f005ee879",
    )

  private fun request(
    messages: List<Message>,
    images: Map<ImageRef, ByteArray> = emptyMap(),
  ) =
    ModelRequest(
      instructions = "be nice",
      messages = messages,
      tools = emptyList(),
      limits = GenerationLimits(),
      images = images,
    )

  @Test
  fun anImagePartIsRefused() {
    val withImage = Message.User(listOf(UserPart.Text("look"), UserPart.Image(ref)))
    for (constrained in listOf(true, false)) {
      val refused =
        assertFailsWith<UnsupportedInputException> {
          LlamaProtocol.prepare(request(listOf(withImage)), constrained)
        }
      assertEquals(LlamaCodes.UNSUPPORTED_INPUT, refused.code)
    }
  }

  @Test
  fun resolvedImageBytesAreRefusedEvenWithoutAnImagePart() {
    val refused =
      assertFailsWith<UnsupportedInputException> {
        LlamaProtocol.prepare(
          request(listOf(Message.User("hi")), mapOf(ref to byteArrayOf(7))),
          constrained = true,
        )
      }
    assertEquals("llama_unsupported_input", refused.code)
  }

  @Test
  fun textOnlyRequestsStillPrepare() {
    val prepared = LlamaProtocol.prepare(request(listOf(Message.User("hi"))), constrained = true)
    assertEquals("hi", prepared.messages.last().content)
  }
}
