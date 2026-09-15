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
  @SerialName("android RSS lifetime high-water") RSS_HIGH_WATER,
  @SerialName("android PSS (sampled)") PSS_SAMPLED,
  @SerialName("after close current VmRSS") AFTER_CLOSE_RSS,
  @SerialName("after close current PSS") AFTER_CLOSE_PSS,
}

@Serializable
enum class MeasureUnit {
  @SerialName("ms") MILLISECONDS,
  @SerialName("bytes") BYTES,
  @SerialName("tokens") TOKENS,
  @SerialName("tokens/s") TOKENS_PER_SECOND,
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
