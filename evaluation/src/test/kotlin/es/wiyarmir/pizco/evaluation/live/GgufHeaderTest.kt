package es.wiyarmir.pizco.evaluation.live

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class GgufHeaderTest {

  private val dir: Path = createTempDirectory("gguf")

  private fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") {
      "%02x".format(it)
    }

  @Test
  fun readsArchitectureFileTypeNameAndTemplate() {
    val template = "<|im_start|>{{ message }}<|im_end|>"
    val file = dir.resolve("a.gguf")
    GgufTestFile.write(
      file,
      mapOf(
        "general.architecture" to "qwen35",
        "general.file_type" to 15,
        "general.name" to "X",
        "general.basename" to "Qwen",
        "general.size_label" to "2B",
        "general.finetune" to "Instruct",
        "general.quantized_by" to "someone",
        "tokenizer.chat_template" to template,
      ),
      tensorCount = 291,
    )

    val metadata = GgufHeader.read(file)

    assertEquals("qwen35", metadata.architecture)
    assertEquals(15, metadata.fileType)
    assertEquals("X", metadata.name)
    assertEquals("Qwen", metadata.basename)
    assertEquals("2B", metadata.sizeLabel)
    assertEquals("Instruct", metadata.finetune)
    assertEquals("someone", metadata.quantizedBy)
    assertEquals(template, metadata.chatTemplate)
    assertEquals(sha256(template), metadata.chatTemplateSha256)
    assertEquals(291L, metadata.tensorCount)
    assertEquals("X", metadata.kv["general.name"])
  }

  @Test
  fun missingOptionalKeysAreNull() {
    val file = dir.resolve("b.gguf")
    GgufTestFile.write(file, mapOf("general.architecture" to "llama", "general.file_type" to 2))

    val metadata = GgufHeader.read(file)

    assertNull(metadata.name)
    assertNull(metadata.basename)
    assertNull(metadata.sizeLabel)
    assertNull(metadata.finetune)
    assertNull(metadata.quantizedBy)
    assertNull(metadata.chatTemplate)
    assertNull(metadata.chatTemplateSha256)
  }

  @Test
  fun aNonGgufFileIsRefused() {
    val file = dir.resolve("c.gguf")
    Files.write(file, "this is not a model, merely text long enough".encodeToByteArray())

    val error = assertFailsWith<IllegalArgumentException> { GgufHeader.read(file) }

    assertEquals("not a GGUF file", error.message)
  }

  @Test
  fun arraysAndNumericTypesAreSkippedWithoutError() {
    val file = dir.resolve("d.gguf")
    GgufTestFile.write(
      file,
      linkedMapOf(
        "tokenizer.ggml.tokens" to listOf("a", "bb", "ccc"),
        "tokenizer.ggml.scores" to listOf(1.5f, 2.5f),
        "some.long" to 7L,
        "some.double" to 0.25,
        "some.flag" to true,
        "general.architecture" to "qwen35",
        "general.file_type" to 7,
        "general.name" to "after-arrays",
      ),
    )

    val metadata = GgufHeader.read(file)

    assertEquals("after-arrays", metadata.name)
    assertEquals(7, metadata.fileType)
    assertEquals("7", metadata.kv["some.long"])
    assertEquals("0.25", metadata.kv["some.double"])
    assertEquals("true", metadata.kv["some.flag"])
    assertNull(metadata.kv["tokenizer.ggml.tokens"])
  }
}
