package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.model.llama.LlamaConfig
import es.wiyarmir.pizco.model.llama.LlamaPinned
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class LlamaLiveIdentityTest {

  private fun identity(
    templateSha256: String? = "f".repeat(64),
    finetune: String? = null,
    fileType: Int = 15,
  ) =
    LlamaModelIdentity(
      path = Path.of("/models/two-b.gguf"),
      sha256 = "a".repeat(64),
      bytes = 1_234_567L,
      metadata =
        GgufMetadata(
          architecture = "qwen35",
          fileType = fileType,
          name = "Two B",
          basename = null,
          sizeLabel = "2B",
          finetune = finetune,
          quantizedBy = null,
          chatTemplate = "t",
          chatTemplateSha256 = templateSha256,
          tensorCount = 10,
          kv = emptyMap(),
        ),
    )

  private fun serving(identity: LlamaModelIdentity) =
    Json.parseToJsonElement(
        LlamaLive.servingConfigFor(
          identity,
          LlamaConfig(modelPath = identity.path.toString()),
          LlamaMode.CONSTRAINED,
          seedBase = 7,
        )
      )
      .jsonObject
      .mapValues { it.value.jsonPrimitive.content }

  @Test
  fun servingConfigCarriesTheFileTemplateHashNotThePinnedOne() {
    val identity = identity()
    assertNotEquals(LlamaPinned.TEMPLATE_SHA256, identity.metadata.chatTemplateSha256)

    val config = serving(identity)

    assertEquals(identity.metadata.chatTemplateSha256, config["templateSha256"])
    assertEquals(identity.sha256, config["modelSha256"])
    assertEquals("1234567", config["modelBytes"])
  }

  @Test
  fun servingConfigNamesArchitectureFileTypeAndFinetune() {
    val plain = serving(identity())
    assertEquals("qwen35", plain["architecture"])
    assertEquals("15", plain["fileType"])
    assertEquals("Two B", plain["modelName"])
    assertEquals("none", plain["finetune"])

    assertEquals("Instruct", serving(identity(finetune = "Instruct"))["finetune"])
  }

  @Test
  fun aFileWithoutATemplateIsRecordedAsUnavailableNotAsThePinnedHash() {
    assertEquals(UNAVAILABLE, serving(identity(templateSha256 = null))["templateSha256"])
  }

  @Test
  fun fileTypesNameTheirQuantisation() {
    assertEquals("Q4_K_M", quantizationName(15))
    assertEquals("Q8_0", quantizationName(7))
    assertEquals("Q4_0", quantizationName(2))
    assertEquals("F16", quantizationName(1))
    assertEquals("F32", quantizationName(0))
    assertEquals("file_type_99", quantizationName(99))
  }
}
