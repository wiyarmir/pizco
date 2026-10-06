package es.wiyarmir.pizco.example.instrumented

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The two process-memory figures design §6.4 names on Android, read where Android exposes them.
 *
 * `VmRSS` is the current resident set and `VmHWM` its process-lifetime high-water mark — a maximum
 * that never decreases, so it is attributable to one load only when the process loaded once. Both
 * are in kilobytes in `/proc/self/status`; they are returned here in bytes, which is what the
 * record carries.
 */
object Vm {
  private val status = File("/proc/self/status")

  fun rssBytes(): Long? = read("VmRSS:")

  fun highWaterBytes(): Long? = read("VmHWM:")

  private fun read(prefix: String): Long? = runCatching {
    status.useLines { lines ->
      lines
        .firstOrNull { it.startsWith(prefix) }
        ?.removePrefix(prefix)
        ?.trim()
        ?.removeSuffix(" kB")
        ?.trim()
        ?.toLongOrNull()
        ?.times(1024)
    }
  }
    .getOrNull()
}

/** Total PSS for this process, in bytes, or null when the platform refuses to answer. */
fun currentPssBytes(context: Context): Long? = runCatching {
  val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
  manager
    .getProcessMemoryInfo(intArrayOf(Process.myPid()))
    .firstOrNull()
    ?.totalPss
    ?.toLong()
    ?.times(1024)
}
  .getOrNull()

/**
 * Samples total PSS every [INTERVAL_MILLIS] over a stated window and reports the maximum, which is
 * how design §6.4 defines the Android PSS figure. The window is the caller's: it starts the sampler
 * before what it wants to measure and stops it after, and names that window in the record's label.
 */
class PssSampler(private val context: Context) {
  private val maximum = AtomicLong(0)
  private var job: Job? = null

  /** The maximum sampled so far, in bytes, or null if no sample ever succeeded. */
  val maxBytes: Long?
    get() = maximum.get().takeIf { it > 0 }

  fun start(scope: CoroutineScope) {
    check(job == null) { "the sampler is already running" }
    job =
      scope.launch(Dispatchers.Default) {
        while (isActive) {
          currentPssBytes(context)?.let { sample ->
            // Append-only maximum, touched from the sampler and read from the test thread: an
            // atomic accumulate is the whole of the protection this needs.
            maximum.accumulateAndGet(sample) { current, value -> maxOf(current, value) }
          }
          delay(INTERVAL_MILLIS)
        }
      }
  }

  suspend fun stop() {
    val running = job ?: return
    job = null
    running.cancel()
    running.join()
  }

  companion object {
    const val INTERVAL_MILLIS: Long = 500
  }
}
