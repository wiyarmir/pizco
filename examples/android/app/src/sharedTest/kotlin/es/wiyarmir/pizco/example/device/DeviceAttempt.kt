package es.wiyarmir.pizco.example.device

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One attempt of one device scenario, in one mode, on one device (design §6.3).
 *
 * The authority for this shape is `evaluation/device-scenarios/device-attempt.schema.json`, which
 * the iOS suite reads too. `DeviceAttemptSchemaTest` asserts that this type and that file agree
 * field by field and value by value, and the Android suite validates every record it writes against
 * the schema before writing it, so neither can drift from the other unnoticed.
 */
@Serializable
data class DeviceAttempt(
  val format: Int,
  val scenario: String,
  val mode: AttemptMode,
  val repeat: Int,
  /** The first attempt of each mode. Reported, never excluded (design §6.4). */
  val warmUp: Boolean,
  val outcome: AttemptOutcome,
  val grades: AttemptGrades,
  /** Present only for the cancellation scenario, which is graded as a contract, not an outcome. */
  val cancellation: CancellationContract?,
  val device: DeviceIdentity,
  /**
   * `PowerManager.getCurrentThermalStatus()`'s name, where the platform exposes it (API 29+), null
   * where it does not. Design §6.4 asks every record to state it: a throttled device's latencies
   * are not the device's latencies.
   */
  val thermalState: String?,
  /**
   * Current RSS and PSS after `close()`, for each of three load–close cycles (design §6.4's "after
   * close" row). Measured once per suite run and carried on the first attempt; null on every other
   * attempt, because repeating it per attempt would measure the same three cycles again.
   */
  val loadCloseCycles: List<CloseCycle>?,
  val measures: List<Measure> = emptyList(),
  /** Why the outcome is not [AttemptOutcome.PASSED]. Empty when it is. */
  val failures: List<String> = emptyList(),
) {
  companion object {
    const val FORMAT: Int = 1

    /**
     * `encodeDefaults` so a record always carries every field the schema names, and `prettyPrint`
     * because these files are pulled off a device and read in a diff.
     */
    val JSON: Json = Json {
      encodeDefaults = true
      prettyPrint = true
    }
  }
}

@Serializable
enum class AttemptMode {
  @SerialName("constrained") CONSTRAINED,
  @SerialName("unconstrained") UNCONSTRAINED;

  val wireName: String
    get() = name.lowercase()
}

@Serializable
enum class AttemptOutcome {
  @SerialName("passed") PASSED,
  @SerialName("failed") FAILED,
  @SerialName("cancelled") CANCELLED,
  /** The generation completed before cancellation took effect: evidence neither way (§6.3). */
  @SerialName("inconclusive") INCONCLUSIVE,
}

/** Design §6.2's three independent facts, aggregated over the attempt's responses. */
@Serializable
data class AttemptGrades(
  val envelope: EnvelopeGrade,
  val arguments: ArgumentGrade,
  val envelopeReason: String? = null,
  val argumentViolations: List<String> = emptyList(),
  /** Policy outcome and store-predicate verdicts, one line each. */
  val effect: List<String> = emptyList(),
)

@Serializable
enum class EnvelopeGrade {
  @SerialName("valid") VALID,
  @SerialName("invalid") INVALID,
  @SerialName("not_evaluated") NOT_EVALUATED,
}

@Serializable
enum class ArgumentGrade {
  @SerialName("valid") VALID,
  @SerialName("schema_invalid") SCHEMA_INVALID,
  @SerialName("na") NA,
}

/**
 * One load-close cycle's current footprint after the close. Never a high-water mark.
 *
 * [footprintBytes] is the iOS figure (`phys_footprint`) and is null on Android, which reports
 * [rssBytes] and [pssBytes] instead. The field lives here, in the one shared shape, because
 * `device-attempt.schema.json` is a single contract both suites validate against (R-190).
 */
@Serializable
data class CloseCycle(
  val cycle: Int,
  val rssBytes: Long?,
  val pssBytes: Long?,
  val label: String?,
  val footprintBytes: Long? = null,
)

/** The five facts §6.3 requires of a cancellation. Any missing one fails the scenario. */
@Serializable
data class CancellationContract(
  val started: Boolean,
  val requested: Boolean,
  val nativeExitedWithinBound: Boolean,
  val boundMillis: Long,
  /** Cancel call to native loop exit (design §6.4). */
  val latencyMillis: Long?,
  val noEventsAfterExit: Boolean,
  /** A following generation on the same engine succeeded. */
  val engineReusable: Boolean,
)

/**
 * One §6.4 figure. [value] is null when the figure was not available on this attempt, and [label]
 * then says why; a figure whose meaning depends on a window carries that window in [label].
 */
@Serializable
data class Measure(
  val term: MeasureTerm,
  val value: Double?,
  val unit: MeasureUnit,
  val label: String?,
)

@Serializable
enum class MeasureTerm {
  @SerialName("fresh-process model load") MODEL_LOAD,
  @SerialName("native first token") NATIVE_FIRST_TOKEN,
  @SerialName("first visible output") FIRST_VISIBLE_OUTPUT,
  @SerialName("end to end") END_TO_END,
  @SerialName("tokens generated") TOKENS_GENERATED,
  @SerialName("decode rate") DECODE_RATE,
  @SerialName("pre-load baseline VmRSS") PRE_LOAD_BASELINE_RSS,
  @SerialName("pre-load baseline PSS") PRE_LOAD_BASELINE_PSS,
  @SerialName("prompt token count") PROMPT_TOKENS,
  @SerialName("context occupancy") CONTEXT_OCCUPANCY,
  @SerialName("android RSS lifetime high-water") RSS_HIGH_WATER,
  @SerialName("android PSS (sampled)") PSS_SAMPLED,
  @SerialName("after close current VmRSS") AFTER_CLOSE_RSS,
  @SerialName("after close current PSS") AFTER_CLOSE_PSS,
  // The iOS half of the §6.4 memory rows. This suite never writes them; they are in the shared
  // vocabulary because the schema is one contract for both platforms (R-190).
  @SerialName("pre-load baseline phys_footprint") PRE_LOAD_BASELINE_FOOTPRINT,
  @SerialName("ios physical footprint (sampled)") FOOTPRINT_SAMPLED,
  @SerialName("after close current phys_footprint") AFTER_CLOSE_FOOTPRINT,
}

@Serializable
enum class MeasureUnit {
  @SerialName("ms") MILLISECONDS,
  @SerialName("bytes") BYTES,
  @SerialName("tokens") TOKENS,
  @SerialName("tokens/s") TOKENS_PER_SECOND,
  /** Prompt tokens over the engine's `nCtx`: context occupancy, between 0 and 1. */
  @SerialName("ratio") RATIO,
}

@Serializable
data class DeviceIdentity(
  val model: String,
  val os: String,
  val backend: String,
  val build: BuildConfiguration,
)

@Serializable
enum class BuildConfiguration {
  @SerialName("debug") DEBUG,
  @SerialName("release") RELEASE,
}
