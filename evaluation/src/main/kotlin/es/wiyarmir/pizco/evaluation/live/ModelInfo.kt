package es.wiyarmir.pizco.evaluation.live

import arrow.core.raise.catch
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import java.lang.management.ManagementFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * What one probe saw: the model identity the manifest compares on, and the volatile part of the
 * same observation, which it deliberately does not.
 */
data class ModelProbe(val record: ModelRecord, val observation: Map<String, String> = emptyMap())

/**
 * Reads the served model's identity from Ollama's own endpoints.
 *
 * The probe is best-effort by design: a server that is not Ollama, is busy, or answers with
 * anything unexpected leaves every field [UNAVAILABLE] rather than failing the run set — a missing
 * digest is a labelled gap in the report, not a reason to lose the attempts. Arrow's `catch` owns
 * the filtering so cancellation and fatal errors still propagate.
 *
 * @param baseUrl the adapter's OpenAI-compatible base URL; the Ollama host is that URL without its
 *   trailing `/v1`.
 */
class OllamaInfoProbe(
  baseUrl: String,
  private val client: HttpClient,
  private val timeout: Duration = 3.seconds,
  private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {
  private val host = baseUrl.trimEnd('/').removeSuffix("/v1").trimEnd('/')

  suspend fun probe(model: String): ModelProbe {
    val tags = entryFor(model, "$host/api/tags")
    val details = tags?.get("details")?.jsonObject
    val running = entryFor(model, "$host/api/ps")
    val record =
      ModelRecord(
        name = model,
        digest = tags.text("digest"),
        quantization = details.text("quantization_level"),
        parameterSize = details.text("parameter_size"),
        servingConfig = normalisedServingConfig(running),
      )
    return ModelProbe(record, observation(running))
  }

  /**
   * The volatile half of the same observation: never part of the compared identity.
   *
   * `size` and `size_vram` are here because they are what the server has resident for this model
   * right now — the same weights answer with different allocations between runs — and not a setting
   * anybody chose.
   */
  private fun observation(entry: JsonObject?): Map<String, String> = buildMap {
    put("probedAtEpochMillis", nowMillis().toString())
    put("expires_at", entry.text("expires_at"))
    put("size", entry.text("size"))
    put("size_vram", entry.text("size_vram"))
  }

  /** The `models[]` entry named [model], or null for any answer that does not carry one. */
  private suspend fun entryFor(model: String, url: String): JsonObject? =
    catch({
      withTimeoutOrNull(timeout) {
        val response = client.get(url)
        if (!response.status.isSuccess()) return@withTimeoutOrNull null
        JSON.parseToJsonElement(response.bodyAsText())
          .jsonObject["models"]
          ?.jsonArray
          ?.map { it.jsonObject }
          ?.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull == model }
      }
    }) {
      null
    }

  private fun JsonObject?.text(field: String): String =
    this?.get(field)?.jsonPrimitive?.contentOrNull ?: UNAVAILABLE

  private companion object {
    val JSON = Json { ignoreUnknownKeys = true }
  }
}

/**
 * The stable fields of the `/api/ps` entry, key-sorted, as JSON.
 *
 * The raw entry carries observations of the moment rather than settings: `expires_at` moves with
 * every keep-alive, and `size`/`size_vram` report the allocation the server currently holds, which
 * differs between two runs of the same weights. Two runs of the same configuration would differ in
 * the manifest and `compare` would refuse a legitimate variant comparison over nothing. Only the
 * fields below are kept, and any field the server does not send is simply absent rather than a
 * placeholder. An entry carrying none of them says nothing about the serving configuration and is
 * [UNAVAILABLE], never `{}`: an empty object would read as a configuration, and two servers that
 * reported nothing would compare as agreeing.
 */
internal fun normalisedServingConfig(entry: JsonObject?): String {
  if (entry == null) return UNAVAILABLE
  val kept = sortedMapOf<String, JsonElement>()
  for (field in STABLE_FIELDS) entry[field]?.let { kept[field] = sortedDeep(it) }
  val details = entry["details"]?.jsonObject
  if (details != null) {
    val keptDetails = sortedMapOf<String, JsonElement>()
    for (field in STABLE_DETAIL_FIELDS) details[field]?.let { keptDetails[field] = sortedDeep(it) }
    if (keptDetails.isNotEmpty()) kept["details"] = JsonObject(keptDetails)
  }
  if (kept.isEmpty()) return UNAVAILABLE
  return JsonObject(kept).toString()
}

/**
 * A stored [ModelRecord.servingConfig] read back through the *current* stable-field set.
 *
 * A llama serving configuration ([LLAMA_ENGINE]) is not an Ollama `/api/ps` entry and is kept
 * whole: every key in it — engine build, model hash, template identity, sampling, context, backend
 * — is a setting somebody chose, and narrowing it to the Ollama field set would erase all of them
 * and make two differently configured engines compare as equal. The one exemption is [dimension]
 * `mode`, which removes the `mode` key alone: the mode is the axis under comparison, and every
 * other setting stays under the gate.
 *
 * A run set records the stable fields as they were defined the day it ran. When that definition
 * narrows — a field turns out to be an observation rather than a setting — the sets already
 * committed must still compare on today's definition, and rewriting a recorded manifest to achieve
 * that would falsify the record. So the comparator projects instead: nothing is written back, and
 * the run sets on disk stay byte-identical.
 *
 * A value that is not a JSON object — [UNAVAILABLE], or anything a future writer stored — is
 * returned unchanged: only a config this function can read is a config it may narrow.
 */
internal fun projectedServingConfig(
  stored: String,
  dimension: CompareDimension? = null,
): String {
  val entry = catch({ Json.parseToJsonElement(stored) as? JsonObject }) { null } ?: return stored
  if (entry["engine"]?.jsonPrimitive?.contentOrNull == LLAMA_ENGINE) {
    val kept = if (dimension == CompareDimension.mode) entry - "mode" else entry
    return JsonObject(kept.toSortedMap()).toString()
  }
  return normalisedServingConfig(entry)
}

/** Key order is an artefact of the server's serialiser, never of the configuration. */
private fun sortedDeep(element: JsonElement): JsonElement =
  when (element) {
    is JsonObject ->
      JsonObject(element.entries.sortedBy { it.key }.associate { it.key to sortedDeep(it.value) })
    is JsonArray -> JsonArray(element.map { sortedDeep(it) })
    else -> element
  }

/**
 * Stable `/api/ps` fields. `expires_at` and anything else time-shaped is deliberately out, and so
 * are `size` and `size_vram`: those are the allocation the server happens to hold, not a
 * configuration.
 */
private val STABLE_FIELDS = listOf("model", "name", "digest", "context_length", "options")

private val STABLE_DETAIL_FIELDS =
  listOf("format", "family", "parameter_size", "quantization_level")

/**
 * Host description recorded on every attempt: OS name and version only, never a path or a host
 * name.
 */
object HardwareProbe {

  suspend fun current(): Hardware =
    Hardware(
      arch = System.getProperty("os.arch") ?: UNAVAILABLE,
      cpu = cpuDescription(),
      cores = Runtime.getRuntime().availableProcessors(),
      physicalMemoryBytes = physicalMemoryBytes(),
      osName = System.getProperty("os.name") ?: UNAVAILABLE,
      osVersion = System.getProperty("os.version") ?: UNAVAILABLE,
    )

  private fun physicalMemoryBytes(): Long? =
    catch({
      (ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean)
        ?.totalMemorySize
    }) {
      null
    }

  /**
   * macOS names its CPU in `sysctl`; nothing portable does. The call is bounded at a second and any
   * failure is [UNAVAILABLE] — a CPU string is nice to have in a report, never worth a hang.
   */
  private suspend fun cpuDescription(): String {
    if (System.getProperty("os.name")?.startsWith("Mac") != true) return UNAVAILABLE
    return withContext(Dispatchers.IO) {
      catch({
        val process =
          ProcessBuilder("sysctl", "-n", "machdep.cpu.brand_string")
            .redirectErrorStream(true)
            .start()
        val finished = process.waitFor(1, TimeUnit.SECONDS)
        if (!finished) {
          process.destroyForcibly()
          UNAVAILABLE
        } else {
          process.inputStream.bufferedReader().readText().trim().ifBlank { UNAVAILABLE }
        }
      }) {
        UNAVAILABLE
      }
    }
  }
}

/**
 * Maximum used heap of the harness process, sampled while an attempt runs.
 *
 * This is the runner's heap, not the model's: the model is a separate process reached over HTTP.
 * The sampler is a coroutine on its own dispatcher (a heap sample must follow wall time, not a
 * test's virtual time); the maximum is an [AtomicLong] because the attempt boundary takes a final
 * sample of its own after cancelling the sampler.
 */
class HeapSampler(private val interval: Duration = 100.milliseconds) {

  private val max = AtomicLong(0)

  val maxObserved: Long
    get() = max.get()

  fun sample() {
    val runtime = Runtime.getRuntime()
    val used = runtime.totalMemory() - runtime.freeMemory()
    max.updateAndGet { seen -> maxOf(seen, used) }
  }

  /** Samples until the returned job is cancelled. */
  fun start(scope: CoroutineScope): Job =
    scope.launch(Dispatchers.Default) {
      while (isActive) {
        sample()
        delay(interval)
      }
    }
}
