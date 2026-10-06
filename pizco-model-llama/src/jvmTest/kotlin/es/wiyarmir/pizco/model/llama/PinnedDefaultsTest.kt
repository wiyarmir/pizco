package es.wiyarmir.pizco.model.llama

import java.io.File
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `LlamaConfig`'s defaults are the pinned configuration of R-150, and `pinned.properties` is where
 * that ruling's values live. Two copies of a pinned number drift; this fails when they do.
 */
class PinnedDefaultsTest {

  private val pinned =
    Properties().apply { File(System.getProperty("pinned.properties")).inputStream().use(::load) }

  private fun value(key: String): String =
    requireNotNull(pinned.getProperty(key)) { "$key is missing from pinned.properties" }

  @Test
  fun theEngineDefaultsAreThePinnedOnes() {
    val config = LlamaConfig(modelPath = "unused")
    assertEquals(value("nCtx").toInt(), config.nCtx)
    assertEquals(value("nBatch").toInt(), config.nBatch)
    assertEquals(value("backendAppleGpuLayers").toInt(), config.gpuLayers)
    assertEquals(value("thinkingSuppressionPrefix"), config.thinkingSuppressionPrefix)
  }

  @Test
  fun theSamplingDefaultsAreThePinnedOnes() {
    val sampling = LlamaSampling()
    assertEquals(value("temperature").toFloat(), sampling.temperature)
    assertEquals(value("topP").toFloat(), sampling.topP)
    assertEquals(value("seed").toInt(), sampling.seed)
  }

  @Test
  fun theRecordedIdentitiesAreThePinnedOnes() {
    assertEquals(value("llamaBuild"), LlamaPinned.ENGINE_BUILD)
    assertEquals(value("templateFamily"), LlamaPinned.TEMPLATE_FAMILY)
    assertEquals(value("templateSha256"), LlamaPinned.TEMPLATE_SHA256)
    assertEquals(value("backendApple"), LlamaPinned.BACKEND_APPLE)
    assertEquals(value("backendAndroid"), LlamaPinned.BACKEND_CPU)
  }

  @Test
  fun theShimBuildsThePinnedLlamaCppRevision() {
    val cmake = File("native/CMakeLists.txt").readText()
    assertEquals(
      true,
      cmake.contains("\"${value("llamaBuild")}\""),
      "native/CMakeLists.txt does not pin llamaBuild",
    )
    assertEquals(
      true,
      cmake.contains("\"${value("llamaSourceSha256")}\""),
      "native/CMakeLists.txt does not pin llamaSourceSha256",
    )
  }
}
