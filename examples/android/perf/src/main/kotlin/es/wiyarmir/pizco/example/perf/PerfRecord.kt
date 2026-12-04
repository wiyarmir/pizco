package es.wiyarmir.pizco.example.perf

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One performance record: one case, measured once, in one fresh process (P-14).
 *
 * `examples/android/perf.sh` starts every record's process with its own `am instrument`, so [pid]
 * differs between records and `examples/perf/perf_summary.py` refuses a case whose eleven records
 * do not carry eleven pids. The metric keys are the ones `docs/evidence/README.md` maps to its
 * terms.
 */
@Serializable
data class PerfRecord(
  val case: String,
  val platform: String = "android",
  val device: String,
  val os: String,
  val build: String = "benchmark",
  val repeat: Int,
  val warmUp: Boolean,
  val pid: Int,
  val thermalAtStart: String,
  val thermalAtEnd: String,
  val metrics: Map<String, Double>,
  val labels: Map<String, String>,
)

/**
 * The invocation's own parameters and its record's destination.
 *
 * `pizcoPerfRepeat` and `pizcoPerfWarmUp` are instrumentation arguments perf.sh passes on every
 * invocation; a run without them is not a performance run, so both are required. The thermal status
 * is read at construction, before anything is measured, and again when the record is written.
 */
class PerfRun private constructor(private val case: String) {
  private val arguments = InstrumentationRegistry.getArguments()

  /**
   * The app under test: its files, the model it reads, and the record, under its
   * `externalMediaDirs[0]/perf`. Not the instrumentation context's media directory: the
   * instrumentation runs in the app's process, under the app's uid, and the platform refuses that
   * uid the instrumentation package's `Android/media` directory (EPERM; R-497).
   */
  val targetContext: Context = InstrumentationRegistry.getInstrumentation().targetContext

  val repeat: Int =
    checkNotNull(arguments.getString(ARG_REPEAT)?.toIntOrNull()) {
      "$ARG_REPEAT is required: perf.sh passes it on every invocation"
    }

  val warmUp: Boolean =
    when (arguments.getString(ARG_WARM_UP)) {
      "1" -> true
      "0" -> false
      else -> error("$ARG_WARM_UP must be 0 or 1: perf.sh passes it on every invocation")
    }

  private val thermalAtStart: String = thermalStatus()

  fun argument(name: String): String? = arguments.getString(name)?.takeIf { it.isNotBlank() }

  /** Writes the record and returns its file. Called once, after the measurement. */
  fun write(metrics: Map<String, Double>, labels: Map<String, String>): File {
    val record =
      PerfRecord(
        case = case,
        device = "${Build.MANUFACTURER} ${Build.MODEL}",
        os = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        repeat = repeat,
        warmUp = warmUp,
        pid = Process.myPid(),
        thermalAtStart = thermalAtStart,
        thermalAtEnd = thermalStatus(),
        metrics = metrics,
        labels = labels,
      )
    val directory =
      File(
          checkNotNull(targetContext.externalMediaDirs.firstOrNull()) {
            "the app under test has no external media directory"
          },
          "perf",
        )
        .apply { mkdirs() }
    val file = File(directory, "$case-$repeat.json")
    file.writeText(JSON.encodeToString(PerfRecord.serializer(), record))
    println("perf record: ${file.absolutePath}")
    return file
  }

  /** `PowerManager.getCurrentThermalStatus()`, which exists from API 29. */
  private fun thermalStatus(): String {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "unavailable (API < 29)"
    val power = targetContext.getSystemService(PowerManager::class.java)
    return power.currentThermalStatus.toString()
  }

  companion object {
    const val ARG_REPEAT = "pizcoPerfRepeat"
    const val ARG_WARM_UP = "pizcoPerfWarmUp"

    private val JSON = Json { encodeDefaults = true }

    fun of(case: String): PerfRun = PerfRun(case)
  }
}
