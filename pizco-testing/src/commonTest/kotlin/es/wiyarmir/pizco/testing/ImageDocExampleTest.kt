package es.wiyarmir.pizco.testing

import es.wiyarmir.pizco.ImageReader
import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.ImageSource
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.model.ImageInput
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.runTest

/**
 * Compiles and runs the "Sending an image" example in docs/getting-started.md. Keep the two in sync
 * when the example changes.
 */
class ImageDocExampleTest {
  /** Serves images from memory, in reads of at most the size the session asks for. */
  class MemoryImageSource(private val images: Map<String, ByteArray>) : ImageSource {
    override suspend fun open(id: String): ImageReader? {
      val bytes = images[id] ?: return null
      var position = 0
      return object : ImageReader {
        override suspend fun read(buffer: ByteArray, offset: Int, maxBytes: Int): Int {
          if (position == bytes.size) return -1
          val count = minOf(maxBytes, bytes.size - position)
          bytes.copyInto(buffer, offset, position, position + count)
          position += count
          return count
        }

        override suspend fun close() = Unit
      }
    }
  }

  @Test
  fun sendingAnImageCompletes() = runTest {
    // The image your host holds, and its reference: the compressed file's size and SHA-256.
    val photo = ByteArray(16) { it.toByte() }
    val ref =
      ImageRef(
        id = "photo-1",
        mediaType = "image/png",
        byteCount = photo.size.toLong(),
        sha256 = "be45cb2605bf36bebde684841a28f0fd43c69850a3dce5fedba69928ee3a8991",
      )

    // The adapter declares the image input its model accepts.
    val adapter =
      ScriptedModelAdapter(
        listOf(ScriptedModelAdapter.text("A photo.")),
        capabilities =
          ModelCapabilities(
            structuredActions = true,
            streaming = true,
            imageInput =
              ImageInput(
                mediaTypes = setOf("image/png"),
                maxImagesPerRequest = 1,
                maxBytesPerImage = 5_242_880,
                maxBytesPerRequest = 5_242_880,
              ),
          ),
      )

    val config =
      SessionConfig(
        adapter = adapter,
        tools = ToolRegistry.build {},
        instructions = "Describe images.",
        imageSource = MemoryImageSource(mapOf("photo-1" to photo)),
      )
    val session = Session(SessionId("images"), config)

    val result = session.send(listOf(UserPart.Text("What is in this photo?"), UserPart.Image(ref)))

    assertEquals("A photo.", assertIs<RunResult.Completed>(result).text)
    assertEquals(1, adapter.requests.size)
    assertContentEquals(photo, adapter.requests.single().images.getValue(ref))
  }
}
