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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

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

    val record =
      OllamaInfoProbe("http://localhost:11434/v1", client).probe("qwen3.8:27b-mlx").record

    assertEquals("sha256:deadbeef", record.digest)
    assertEquals("Q4_K_M", record.quantization)
    assertEquals("27B", record.parameterSize)
    assertTrue(record.servingConfig.contains("context_length"), record.servingConfig)
    client.close()
  }

  @Test
  fun anUnreachableServerLabelsEveryFieldUnavailable() = runBlocking {
    val client = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) })

    val record =
      OllamaInfoProbe("http://localhost:11434/v1", client).probe("qwen3.8:27b-mlx").record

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

  /** `/api/ps` with an arbitrary `expires_at` and quantisation, everything else fixed. */
  private fun psBody(expiresAt: String, quantisation: String = "Q4_K_M") =
    """
    {"models":[{"name":"qwen3.8:27b-mlx","size_vram":123,"context_length":8192,
      "expires_at":"$expiresAt",
      "details":{"quantization_level":"$quantisation","parameter_size":"27B"}}]}
    """
      .trimIndent()

  private fun probeWith(ps: String): ModelProbe = runBlocking {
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
    val probed =
      OllamaInfoProbe("http://localhost:11434/v1", client, nowMillis = { 7 })
        .probe("qwen3.8:27b-mlx")
    client.close()
    probed
  }

  @Test
  fun twoKeepAliveDeadlinesAreTheSameServingConfiguration() {
    val early = probeWith(psBody("2026-09-10T10:00:00Z"))
    val late = probeWith(psBody("2026-09-10T18:30:00Z"))

    assertEquals(
      early.record,
      late.record,
      "expires_at moves with every keep-alive and is not part of the served identity",
    )
    assertFalse(early.record.servingConfig.contains("expires_at"), early.record.servingConfig)
    assertEquals(
      mapOf(
        "probedAtEpochMillis" to "7",
        "expires_at" to "2026-09-10T10:00:00Z",
        "size" to "unavailable",
        "size_vram" to "123",
      ),
      early.observation,
      "the dropped observation is kept, outside the manifest",
    )
  }

  /** `/api/ps` with an arbitrary resident allocation, everything else fixed. */
  private fun psBodyResident(size: Long) =
    """
    {"models":[{"name":"qwen3.8:27b-mlx","size":$size,"size_vram":$size,"context_length":8192,
      "expires_at":"2026-09-10T10:00:00Z",
      "details":{"quantization_level":"Q4_K_M","parameter_size":"27B"}}]}
    """
      .trimIndent()

  @Test
  fun twoResidentAllocationsAreTheSameServingConfiguration() {
    val first = probeWith(psBodyResident(29224193752))
    val second = probeWith(psBodyResident(34689506964))

    assertEquals(
      first.record,
      second.record,
      "size/size_vram are what the server has resident now, not the configuration under comparison",
    )
    assertFalse(first.record.servingConfig.contains("size_vram"), first.record.servingConfig)
    assertFalse(first.record.servingConfig.contains("\"size\""), first.record.servingConfig)
    assertEquals(
      mapOf(
        "probedAtEpochMillis" to "7",
        "expires_at" to "2026-09-10T10:00:00Z",
        "size" to "29224193752",
        "size_vram" to "29224193752",
      ),
      first.observation,
      "the resident allocation is kept, outside the manifest",
    )
  }

  @Test
  fun runSetsThatDifferOnlyInTheResidentAllocationStillCompare() {
    val first = probeWith(psBodyResident(29224193752))
    val second = probeWith(psBodyResident(34689506964))

    val result =
      ReportWriter.compare(
        listOf(
          runSetFor(first, Variant.ALL_TOOLS),
          runSetFor(second, Variant.STATE_DEPENDENT_TOOLS),
        ),
        CompareDimension.variant,
        allowIncompatible = false,
      )

    assertIs<CompareResult.Ok>(result)
  }

  @Test
  fun runSetsThatDifferOnlyInTheKeepAliveDeadlineStillCompare() {
    val early = probeWith(psBody("2026-09-10T10:00:00Z"))
    val late = probeWith(psBody("2026-09-10T18:30:00Z"))

    val result =
      ReportWriter.compare(
        listOf(runSetFor(early, Variant.ALL_TOOLS), runSetFor(late, Variant.STATE_DEPENDENT_TOOLS)),
        CompareDimension.variant,
        allowIncompatible = false,
      )

    assertIs<CompareResult.Ok>(result)
  }

  /**
   * Not reachable through [OllamaInfoProbe.probe] — the entry lookup matches on `name`, which is
   * itself a stable field — so the normalisation is called directly.
   */
  @Test
  fun anEntryWithNoStableFieldIsUnavailableNotAnEmptyObject() {
    val entry =
      Json.parseToJsonElement("""{"expires_at":"2026-09-10T10:00:00Z","details":{"foo":"bar"}}""")
        .jsonObject

    assertEquals("unavailable", normalisedServingConfig(entry))
  }

  @Test
  fun aDifferentQuantisationIsStillADifferentServingConfiguration() {
    val q4 = probeWith(psBody("2026-09-10T10:00:00Z"))
    val q8 = probeWith(psBody("2026-09-10T10:00:00Z", quantisation = "Q8_0"))

    assertNotEquals(q4.record.servingConfig, q8.record.servingConfig)
    val result =
      ReportWriter.compare(
        listOf(runSetFor(q4, Variant.ALL_TOOLS), runSetFor(q8, Variant.STATE_DEPENDENT_TOOLS)),
        CompareDimension.variant,
        allowIncompatible = false,
      )
    val incompatible = assertIs<CompareResult.Incompatible>(result)
    assertEquals(listOf("model"), incompatible.differingFields)
  }

  private fun runSetFor(probe: ModelProbe, variant: Variant): RunSet =
    RunSet(
      manifest = testManifest(model = probe.record, variant = variant),
      attempts = listOf(testAttempt(model = probe.record, variant = variant)),
      servingObservation = probe.observation,
    )
}
