package es.wiyarmir.pizco.evaluation.live

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * `runBlocking`, not `runTest`: both probes bound their work with `withTimeoutOrNull`, which a
 * virtual clock trips instantly — the test would assert the timeout path and never the parsing.
 */
class ModelInfoTest {

  private val tags =
    """
    {"models":[{"name":"qwen3.8:27b-mlx","digest":"sha256:deadbeef",
      "details":{"quantization_level":"Q4_K_M","parameter_size":"27B"}}]}
    """
      .trimIndent()

  private val ps =
    """
    {"models":[{"name":"qwen3.8:27b-mlx","size_vram":123,"context_length":8192}]}
    """
      .trimIndent()

  @Test
  fun readsDigestQuantisationAndServingConfiguration() = runBlocking {
    val client =
      HttpClient(
        MockEngine { request ->
          val body =
            when (request.url.encodedPath) {
              "/api/tags" -> tags
              "/api/ps" -> ps
              else -> error("unexpected ${request.url}")
            }
          respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
      )

    val record = OllamaInfoProbe("http://localhost:11434/v1", client).probe("qwen3.8:27b-mlx")

    assertEquals("sha256:deadbeef", record.digest)
    assertEquals("Q4_K_M", record.quantization)
    assertEquals("27B", record.parameterSize)
    assertTrue(record.servingConfig.contains("size_vram"), record.servingConfig)
    client.close()
  }

  @Test
  fun anUnreachableServerLabelsEveryFieldUnavailable() = runBlocking {
    val client = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) })

    val record = OllamaInfoProbe("http://localhost:11434/v1", client).probe("qwen3.8:27b-mlx")

    assertEquals("qwen3.8:27b-mlx", record.name)
    assertEquals("unavailable", record.digest)
    assertEquals("unavailable", record.quantization)
    assertEquals("unavailable", record.parameterSize)
    assertEquals("unavailable", record.servingConfig)
    client.close()
  }

  @Test
  fun hardwareIsProbedFromTheHost() = runBlocking {
    val hardware = HardwareProbe.current()

    assertTrue(hardware.arch.isNotBlank())
    assertTrue(hardware.cores > 0)
    assertTrue(hardware.osName.isNotBlank())
    assertTrue(hardware.osVersion.isNotBlank())
  }
}
