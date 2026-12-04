package es.wiyarmir.pizco.testing

import es.wiyarmir.pizco.ImageLimits
import es.wiyarmir.pizco.ImageReader
import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.ImageSource
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.model.ImageInput
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.session.ContextSelector
import kotlinx.coroutines.awaitCancellation

/**
 * Serves images by id from a mutable map, in chunks of at most the requested size. [opens] counts
 * every open per id; [reads] counts, per id, readers drained to their end; [openCount] and
 * [readCount] are their totals across ids. Every reader from the [stallFromOpen]th open on (counted
 * across ids) suspends until cancelled on its first read; with [stallAfterFirstChunk] every reader
 * does so once it has served one chunk, setting [stalled].
 */
internal class KeyedImageSource(
  images: Map<String, ByteArray> = emptyMap(),
  private val stallFromOpen: Int = Int.MAX_VALUE,
  private val stallAfterFirstChunk: Boolean = false,
) : ImageSource {
  val images: MutableMap<String, ByteArray> = images.toMutableMap()
  val opens: MutableMap<String, Int> = mutableMapOf()
  val reads: MutableMap<String, Int> = mutableMapOf()
  var closes: Int = 0
  var stalled: Boolean = false
  private var totalOpens = 0

  val openCount: Int
    get() = opens.values.sum()

  val readCount: Int
    get() = reads.values.sum()

  fun reads(id: String): Int = reads[id] ?: 0

  fun opens(id: String): Int = opens[id] ?: 0

  override suspend fun open(id: String): ImageReader? {
    opens[id] = opens(id) + 1
    totalOpens += 1
    val bytes = images[id] ?: return null
    val stall = totalOpens >= stallFromOpen
    return object : ImageReader {
      private var position = 0

      override suspend fun read(buffer: ByteArray, offset: Int, maxBytes: Int): Int {
        if (stall) awaitCancellation()
        if (stallAfterFirstChunk && position > 0) {
          stalled = true
          awaitCancellation()
        }
        if (position == bytes.size) {
          reads[id] = reads(id) + 1
          return -1
        }
        val n = minOf(maxBytes, bytes.size - position)
        bytes.copyInto(buffer, offset, position, position + n)
        position += n
        return n
      }

      override suspend fun close() {
        closes += 1
      }
    }
  }
}

/** Fixed image contents, each with its SHA-256; `pattern(n)` is `ByteArray(n) { it % 251 }`. */
internal object Pictures {
  fun pattern(n: Int): ByteArray = ByteArray(n) { (it % 251).toByte() }

  val ONE: ByteArray = byteArrayOf(7)
  const val ONE_SHA256 = "ca358758f6d27e6cf45272937977a748fd88391db679ceda7dc7bf1f005ee879"

  val SMALL: ByteArray = pattern(16)
  const val SMALL_SHA256 = "be45cb2605bf36bebde684841a28f0fd43c69850a3dce5fedba69928ee3a8991"

  /** 16 bytes `(it + 100)`: same length as [SMALL], different content. */
  val OTHER16: ByteArray = ByteArray(16) { (it + 100).toByte() }
  const val OTHER16_SHA256 = "076f819029f2523b31e8dac8270fa3d2ce28c9fcb9eadd96369002499b02e516"

  val B800: ByteArray = pattern(800)
  const val B800_SHA256 = "aa93d03f36b1ae08887c3af467bdf524b430e67599bf53e270edc115c73c0b0e"

  val B1001: ByteArray = pattern(1001)
  const val B1001_SHA256 = "d57f2a1c8961773c8653c0fc54fb91c8f71c62e5f0a61d7c3c8169f5c42ecd52"

  const val MIB2_SHA256 = "1e075c8d478ad21844e33e830a695ef03a4d2488b69ee275bd8947618bb1be1e"
  const val MIB4_SHA256 = "a117210941a0b00dcb2d8577e680d84b6fa0eaf760d2afc654c953b9859d54fa"
  const val MIB5_SHA256 = "16b632f11cf950dda67dc4c184a3f9e0aa1ffa4c18927bb8977e7da97ca25bca"

  /** An image part for [id] declaring [bytes]' length and the given digest. */
  fun part(id: String, bytes: ByteArray, sha256: String, mediaType: String = "image/png") =
    UserPart.Image(ImageRef(id, mediaType, bytes.size.toLong(), sha256))

  /** Image input equal to core's own ceilings. */
  val CORE_DEFAULT_INPUT: ImageInput =
    ImageInput(
      mediaTypes = ImageLimits.DEFAULT_MEDIA_TYPES,
      maxImagesPerRequest = 8,
      maxBytesPerImage = 5_242_880,
      maxBytesPerRequest = 20_971_520,
    )

  fun capabilities(imageInput: ImageInput? = CORE_DEFAULT_INPUT): ModelCapabilities =
    ModelCapabilities(structuredActions = true, streaming = true, imageInput = imageInput)

  /** Selects the whole transcript. */
  val KEEP_ALL: ContextSelector = ContextSelector { transcript, _ -> transcript }
}
