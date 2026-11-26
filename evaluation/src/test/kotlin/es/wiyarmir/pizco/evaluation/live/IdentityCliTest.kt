package es.wiyarmir.pizco.evaluation.live

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class IdentityCliTest {

  private val template = "{% for m in messages %}<|im_start|>{{ m.role }}\n{% endfor %}"

  @Test
  fun identityPrintsTheHeaderFieldsAndHash() {
    val file = createTempDirectory("identity").resolve("model.gguf")
    GgufTestFile.write(
      file,
      linkedMapOf(
        "general.architecture" to "qwen3",
        "general.file_type" to 15,
        "general.name" to "Qwen3 1.7B",
        "general.size_label" to "1.7B",
        "general.quantized_by" to "someone",
        "tokenizer.chat_template" to template,
        "tokenizer.ggml.tokens" to listOf("a", "b"),
      ),
      tensorCount = 3,
    )

    val (code, out, err) = capturing { runIdentity(listOf("--model", file.toString())) }

    assertEquals(0, code, err)
    assertEquals(1, out.trim().lines().size, "one line of JSON: $out")
    val json = Json.parseToJsonElement(out).jsonObject
    assertEquals(
      listOf(
        "architecture",
        "basename",
        "bytes",
        "fileType",
        "finetune",
        "name",
        "path",
        "quantizedBy",
        "sha256",
        "sizeLabel",
        "templateContainsImStart",
        "templateSha256",
      ),
      json.keys.toList(),
      "every field, key-sorted",
    )
    assertEquals(JsonPrimitive(sha256(Files.readAllBytes(file))), json["sha256"])
    assertEquals(JsonPrimitive(Files.size(file)), json["bytes"])
    assertEquals(JsonPrimitive(file.toAbsolutePath().toString()), json["path"])
    assertEquals(JsonPrimitive("qwen3"), json["architecture"])
    assertEquals(JsonPrimitive(15), json["fileType"])
    assertEquals(JsonPrimitive("Qwen3 1.7B"), json["name"])
    assertEquals(JsonPrimitive("1.7B"), json["sizeLabel"])
    assertEquals(JsonPrimitive("someone"), json["quantizedBy"])
    assertEquals(JsonNull, json["basename"])
    assertEquals(JsonNull, json["finetune"])
    assertEquals(JsonPrimitive(sha256(template.encodeToByteArray())), json["templateSha256"])
    assertEquals(JsonPrimitive(true), json["templateContainsImStart"])
  }

  @Test
  fun identityRefusesANonGgufFile() {
    val file = createTempDirectory("identity").resolve("notes.txt")
    file.writeText("these are not weights")

    val (code, out, err) = capturing { runIdentity(listOf("--model", file.toString())) }

    assertEquals(2, code)
    assertContains(err, "not a GGUF")
    assertTrue(out.isEmpty(), "nothing on stdout that could be read as an identity: $out")
  }

  @Test
  fun identityWithoutAnExistingModelPrintsTheUsage() {
    val missing = createTempDirectory("identity").resolve("absent.gguf")

    for (argv in listOf(emptyList(), listOf("--model", missing.toString()))) {
      val (code, out, err) = capturing { runIdentity(argv) }
      assertEquals(2, code, "argv $argv")
      assertContains(err, "Usage:")
      assertTrue(out.isEmpty(), "argv $argv printed $out")
    }
  }

  private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun capturing(block: () -> Int): Triple<Int, String, String> {
    val out = ByteArrayOutputStream()
    val err = ByteArrayOutputStream()
    val originalOut = System.out
    val originalErr = System.err
    System.setOut(PrintStream(out, true))
    System.setErr(PrintStream(err, true))
    return try {
      val code = block()
      Triple(code, out.toString(), err.toString())
    } finally {
      System.setOut(originalOut)
      System.setErr(originalErr)
    }
  }
}
