package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.PizcoJson
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One line of `runner.jsonl`. */
@Serializable
sealed interface RunnerEvent {
  @Serializable
  @SerialName("start")
  data class Start(val invocation: String, val runnerStartedAt: Long) : RunnerEvent

  @Serializable
  @SerialName("stop")
  data class Stop(val invocation: String, val stoppedAt: Long, val reason: StopReason) : RunnerEvent
}

/**
 * Why an invocation stopped. [complete] means the runner reached the end of the plan, not that
 * every entry is resolved. [bound] is the smoke mode's alone: its execution bound was reached (M4.4
 * §1.10). No run path writes it since the smoke run path went (R-387); a committed run still reads.
 */
@Serializable
enum class StopReason {
  complete,
  deadline,
  error,
  bound,
}

/**
 * One runner invocation; [stoppedAt] and [reason] are null when it wrote no stop (it was killed),
 * and are then written as explicit nulls.
 */
@Serializable(with = StopRecordSerializer::class)
data class StopRecord(
  val invocation: String,
  val runnerStartedAt: Long,
  val stoppedAt: Long?,
  val reason: StopReason?,
)

/**
 * [truncatedLastLine] is true when an append was cut short and its fragment is still in the log,
 * whether it is the last line or a resume has since appended after it.
 */
data class RunnerLogContents(val stops: List<StopRecord>, val truncatedLastLine: Boolean)

/**
 * The append-only record of runner invocations, `<root>/runner.jsonl` (M4.4 §1.4): a `start` line
 * before an invocation plans anything, and a `stop` line on an orderly exit. Every write opens the
 * file with `CREATE, APPEND`, writes one compact JSON line and forces it to disk; no line is ever
 * rewritten. A kill can only truncate the line being appended. That fragment is reported, never
 * repaired: the next append first writes an empty line after it, so the fragment's bytes stay as
 * they are, no later line is merged into it, and the empty line marks it as the runner's own
 * cut-short append. Any other line that does not decode, a repeated invocation, or a stop without a
 * start is refused as a harness defect. Plain synchronous file I/O, for the runner's
 * `Dispatchers.IO`.
 */
class RunnerLog(val root: Path) {
  val path: Path = root.resolve(FILE)

  fun start(invocation: String, at: Long) {
    require(!path.exists() || read().stops.none { it.invocation == invocation }) {
      "invocation $invocation is already in $path"
    }
    append(RunnerEvent.Start(invocation, at))
  }

  fun stop(invocation: String, at: Long, reason: StopReason) =
    append(RunnerEvent.Stop(invocation, at, reason))

  fun read(): RunnerLogContents {
    val stops = linkedMapOf<String, StopRecord>()
    var truncated = false
    // The last element is "" when the file ends with a newline, else a cut-short tail.
    val lines = path.readText().split('\n')
    for ((i, line) in lines.withIndex()) {
      if (line.isEmpty()) continue
      val event =
        try {
          PizcoJson.decodeFromString(RunnerEvent.serializer(), line)
        } catch (_: IllegalArgumentException) {
          val tail = i == lines.lastIndex
          val separated = i + 1 < lines.lastIndex && lines[i + 1].isEmpty()
          check(tail || separated) { "harness defect: line ${i + 1} of $path does not decode" }
          truncated = true
          continue
        }
      when (event) {
        is RunnerEvent.Start -> {
          check(event.invocation !in stops) {
            "harness defect: invocation ${event.invocation} starts twice in $path"
          }
          stops[event.invocation] = StopRecord(event.invocation, event.runnerStartedAt, null, null)
        }
        is RunnerEvent.Stop -> {
          val start =
            checkNotNull(stops[event.invocation]) {
              "harness defect: stop without start for ${event.invocation} in $path"
            }
          check(start.reason == null) {
            "harness defect: invocation ${event.invocation} stops twice in $path"
          }
          stops[event.invocation] = start.copy(stoppedAt = event.stoppedAt, reason = event.reason)
        }
      }
    }
    return RunnerLogContents(stops.values.toList(), truncated)
  }

  private fun append(event: RunnerEvent) {
    val line = PizcoJson.encodeToString(RunnerEvent.serializer(), event) + "\n"
    val text = if (endsMidLine()) "\n\n$line" else line
    FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.APPEND).use { channel ->
      val buffer = ByteBuffer.wrap(text.encodeToByteArray())
      while (buffer.hasRemaining()) channel.write(buffer)
      channel.force(true)
    }
  }

  /** True when the last append was cut short, leaving the file without its final newline. */
  private fun endsMidLine(): Boolean {
    if (!path.exists() || Files.size(path) == 0L) return false
    FileChannel.open(path, StandardOpenOption.READ).use { channel ->
      val last = ByteBuffer.allocate(1)
      channel.read(last, channel.size() - 1)
      return last.get(0) != '\n'.code.toByte()
    }
  }

  companion object {
    const val FILE = "runner.jsonl"
  }
}

/** Writes a [StopRecord] with every field present, a killed invocation's as explicit nulls. */
internal object StopRecordSerializer : KSerializer<StopRecord> {
  @Serializable
  @SerialName("StopRecord")
  private data class Fields(
    val invocation: String,
    val runnerStartedAt: Long,
    val stoppedAt: Long? = null,
    val reason: StopReason? = null,
  )

  override val descriptor: SerialDescriptor = Fields.serializer().descriptor

  override fun serialize(encoder: Encoder, value: StopRecord) =
    (encoder as JsonEncoder).encodeJsonElement(
      buildJsonObject {
        put("invocation", value.invocation)
        put("runnerStartedAt", value.runnerStartedAt)
        put("stoppedAt", value.stoppedAt)
        put("reason", value.reason?.name)
      }
    )

  override fun deserialize(decoder: Decoder): StopRecord =
    decoder.decodeSerializableValue(Fields.serializer()).let {
      StopRecord(it.invocation, it.runnerStartedAt, it.stoppedAt, it.reason)
    }
}
