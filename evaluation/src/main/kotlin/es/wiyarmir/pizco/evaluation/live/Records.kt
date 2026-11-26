package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.evaluation.OutputTokenLimit
import es.wiyarmir.pizco.evaluation.PredicateResult
import es.wiyarmir.pizco.evaluation.ScenarioBudgets
import es.wiyarmir.pizco.evaluation.TraceEntry
import es.wiyarmir.pizco.evaluation.corpus.AcceptableGrade
import es.wiyarmir.pizco.examples.dinner.CommittedOperation
import es.wiyarmir.pizco.examples.dinner.Plan
import es.wiyarmir.pizco.model.llama.AttemptGrades
import kotlinx.serialization.Serializable

/**
 * The attempt record of M2.2 §4 and the run set built from it.
 *
 * Three labels appear throughout and are load-bearing: [UNAVAILABLE] means "this server or host did
 * not tell us", [NOT_MEASURED] means "this harness does not measure it", and [NOT_OBSERVED] means
 * "the harness measures this mark, but the attempt produced no event for it". None is ever replaced
 * by a zero, because a zero would read as a measurement.
 */
const val UNAVAILABLE: String = "unavailable"

const val NOT_MEASURED: String = "not measured"

/** What [Measures.footprintMaxBytes] is, and what it is not; it travels with every record. */
const val FOOTPRINT_LABEL: String =
  "process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory"

/** The harness measures this mark; the attempt produced no event for it. */
const val NOT_OBSERVED: String = "not observed"

/**
 * Why an attempt ended as it did, orthogonal to [AttemptStatus]: only a `MODEL_OUTCOME` attempt is
 * evidence about the model. An infrastructure failure or a harness defect is retained and counted,
 * never folded into a model `FAILED`.
 */
@Serializable
enum class Disposition {
  MODEL_OUTCOME,
  INFRASTRUCTURE_FAILURE,
  HARNESS_DEFECT,
  UNSUPPORTED_CAPABILITY,
}

/** Present only when the disposition is [Disposition.MODEL_OUTCOME]. */
@Serializable
enum class AttemptStatus {
  PASSED,
  FAILED,
  HUMAN_REVIEW,
}

@Serializable
data class RequestedSampling(
  val temperature: Double? = null,
  val seed: Int? = null,
  val maxTokens: Int? = null,
)

/**
 * [confirmed] carries one entry per requested parameter, each [UNAVAILABLE] unless the server
 * independently echoed that parameter. `system_fingerprint` is backend identity and never
 * confirmation, so it lives in [ResponseMetadataRecord] instead.
 *
 * A baseline attempt sends no request at all: [requested] is empty and every [confirmed] slot reads
 * "not used (baseline)", so the record never claims a parameter was asked for.
 */
@Serializable
data class Sampling(
  val requested: RequestedSampling,
  val confirmed: Map<String, String> = unconfirmed(),
) {
  companion object {
    /** Chat-completions servings (Ollama among them) echo no sampling parameter at all. */
    fun unconfirmed(): Map<String, String> =
      mapOf("temperature" to UNAVAILABLE, "seed" to UNAVAILABLE, "maxTokens" to UNAVAILABLE)
  }
}

@Serializable
data class ResponseMetadataRecord(
  val systemFingerprint: String = UNAVAILABLE,
  val model: String = UNAVAILABLE,
)

@Serializable
data class ModelRecord(
  val name: String,
  val digest: String = UNAVAILABLE,
  val quantization: String = UNAVAILABLE,
  val parameterSize: String = UNAVAILABLE,
  val servingConfig: String = UNAVAILABLE,
)

/** [cpu] and [physicalMemoryBytes] are [UNAVAILABLE]/null when the host does not report them. */
@Serializable
data class Hardware(
  val arch: String = UNAVAILABLE,
  val cpu: String = UNAVAILABLE,
  val cores: Int = 0,
  val physicalMemoryBytes: Long? = null,
  val osName: String = UNAVAILABLE,
  val osVersion: String = UNAVAILABLE,
)

/** What a budget the record does not carry prints as: never its run-time default (M4.4 §1.2). */
const val NOT_RECORDED: String = "not recorded"

/** How a stated uncapped output limit prints: what bounds it instead of a cap. */
const val UNCAPPED_LABEL: String = "uncapped (bounded by `nCtx` 4096 and `wallDeadlineMillis`)"

/**
 * [maxRepairs] and [maxOutputTokens] are null when the task did not state them, and in every record
 * written before M4.4; [line] prints them as [NOT_RECORDED].
 */
@Serializable
data class BudgetRecord(
  val maxTurns: Int,
  val maxToolCalls: Int,
  val wallDeadlineMillis: Long,
  val maxRepairs: Int? = null,
  val maxOutputTokens: OutputTokenLimit? = null,
)

/** The record of the budgets a task states, the not-stated ones left null. */
fun ScenarioBudgets.record(): BudgetRecord =
  BudgetRecord(maxTurns, maxToolCalls, wallDeadlineMillis, maxRepairs, maxOutputTokens)

/** All five budgets on one line, as `SUMMARY.md` prints them. */
fun BudgetRecord.line(): String {
  val outputTokens =
    when (val limit = maxOutputTokens) {
      null -> NOT_RECORDED
      OutputTokenLimit.Uncapped -> UNCAPPED_LABEL
      is OutputTokenLimit.Capped -> "${limit.tokens}"
    }
  return "maxTurns $maxTurns, maxToolCalls $maxToolCalls, wallDeadlineMillis $wallDeadlineMillis, " +
    "maxRepairs ${maxRepairs ?: NOT_RECORDED}, maxOutputTokens $outputTokens"
}

/** One model-visible message. Tool outputs are truncated to [TRANSCRIPT_OUTPUT_LIMIT] bytes. */
@Serializable data class TranscriptEntry(val role: String, val text: String)

/** 2 KiB of UTF-8, counted in bytes: a transcript bound must not depend on the alphabet. */
const val TRANSCRIPT_OUTPUT_LIMIT: Int = 2 * 1024

/** Truncates [text] to at most [limit] bytes of UTF-8 without splitting a character. */
fun truncateToBytes(text: String, limit: Int = TRANSCRIPT_OUTPUT_LIMIT): String {
  if (text.encodeToByteArray().size <= limit) return text
  var end = 0
  var bytes = 0
  while (end < text.length) {
    val next = text.offsetByCodePoints(end, 1)
    val width = text.substring(end, next).encodeToByteArray().size
    if (bytes + width > limit) break
    bytes += width
    end = next
  }
  return text.substring(0, end)
}

/**
 * Token usage totalled over the attempt's completed responses.
 *
 * A field is null when no response reported it — never zero, which would read as "the model used no
 * tokens". [responses] counts the completed responses that carried usage at all.
 *
 * Usage from a response the engine later repaired away is still counted: the tokens were spent, and
 * a token total that hid them would understate what the run cost. [Measures.repairs] records how
 * many responses were repaired, so a reader can tell the two apart.
 */
@Serializable
data class UsageRecord(
  val inputTokens: Int? = null,
  val outputTokens: Int? = null,
  val responses: Int = 0,
) {
  val reported: Boolean
    get() = inputTokens != null || outputTokens != null
}

@Serializable data class HumanReviewRecord(val reason: String, val question: String)

/**
 * The measures of M2.2 §4.
 *
 * [usage] totals the tokens the adapter reported; when nothing reported any, its fields stay null
 * and [AttemptRecord.labels] carries `usage: unavailable`. The runtime's own turn/tool/repair
 * counters are carried separately in [AttemptRecord.usage]. [sampledRunnerHeapMaxBytes] is the
 * harness process's heap, not the model's, hence [sampledRunnerHeapLabel]; the model's own peak
 * memory is [NOT_MEASURED]. [footprintMaxBytes] is the process's peak physical footprint, which
 * [footprintLabel] says is not the model's memory; [modelFileBytes] is the weights file's size. No
 * ordering is assumed between [firstStreamedOutputMillis] and [firstActionableToolCallMillis];
 * either may be absent.
 */
@Serializable
data class Measures(
  val taskSuccess: Boolean,
  val unauthorizedEffects: Int,
  val duplicateEffects: Int,
  val invalidProposals: Map<String, Int>,
  val toolCalls: Int,
  val repairs: Int,
  val clarifications: Int,
  val humanReview: Boolean,
  val humanReviewQuestion: String? = null,
  val budgetExhausted: String? = null,
  val firstStreamedOutputMillis: Long? = null,
  val firstActionableToolCallMillis: Long? = null,
  val endToEndMillis: Long,
  val usage: UsageRecord = UsageRecord(),
  val sampledRunnerHeapMaxBytes: Long = 0,
  val sampledRunnerHeapLabel: String = "sampled runner heap, not model",
  val modelPeakMemory: String = NOT_MEASURED,
  val footprintMaxBytes: Long? = null,
  val footprintLabel: String = FOOTPRINT_LABEL,
  val modelFileBytes: Long? = null,
)

/**
 * The domain state an attempt left behind: the repository's plans in id order and every committed
 * operation of its ledger. A reader judges the attempt from these, never by re-running it.
 */
@Serializable
data class FinalStateRecord(val plans: List<Plan>, val ledger: List<CommittedOperation>)

/**
 * One attempt, complete: everything a reader needs to judge it without the harness that produced
 * it. [startedAt] and [finishedAt] are epoch milliseconds from the runner's injected clock; the
 * attempts of a run set never overlap, so the spans are also the sequential-execution evidence.
 */
@Serializable
data class AttemptRecord(
  val taskId: String,
  val taskVersion: Int,
  val category: TaskCategory? = null,
  val heldOut: Boolean = false,
  val model: ModelRecord,
  val inferenceMode: String,
  val variant: Variant,
  val attemptIndex: Int,
  val sampling: Sampling,
  val responseMetadata: ResponseMetadataRecord = ResponseMetadataRecord(),
  val budgets: BudgetRecord,
  val disposition: Disposition,
  val dispositionReason: String? = null,
  /**
   * The code the adapter reported with its failure, null when it reported none and in every record
   * before M4.4. It is the last code the adapter reported during the attempt, so it may differ from
   * what [terminal] says ended the run. The message is never recorded: it can carry host paths.
   */
  val adapterFailureCode: String? = null,
  /**
   * False for an attempt run without grading (the smoke mode, M4.4 §1.10): its [status] is then
   * null and [Measures.taskSuccess] false, whatever happened.
   */
  val graded: Boolean = true,
  val status: AttemptStatus? = null,
  val terminal: String? = null,
  val predicates: List<PredicateResult> = emptyList(),
  /** A corpus task's any-of grade, entry by entry; null for a development task. */
  val acceptableGrade: AcceptableGrade? = null,
  val trace: List<TraceEntry> = emptyList(),
  /** Null when no report was produced (a harness defect), and in every record before M4.3. */
  val finalState: FinalStateRecord? = null,
  /**
   * The per-response grades of design §6.2, or null when there was no model response to grade: a
   * baseline attempt runs a scripted planner, and a run set recorded before M3.3 carries none.
   */
  val grades: AttemptGrades? = null,
  val redactedTranscript: List<TranscriptEntry> = emptyList(),
  val usage: BudgetUsage = BudgetUsage(),
  val measures: Measures,
  /**
   * Every measurement this attempt could not make, as `<field>: <label>` lines. The report's
   * "Measurement labels" section is built from these, so an unavailable measure is never a zero.
   */
  val labels: List<String> = emptyList(),
  /** [SaveGate.evidence] under `STATE_DEPENDENT_TOOLS`; null when the variant has no gate. */
  val gateEvidence: Map<String, Boolean>? = null,
  val loadCondition: String,
  val hardware: Hardware,
  val pizcoCommit: String? = null,
  val startedAt: Long,
  val finishedAt: Long,
)

@Serializable data class SamplingSchedule(val temperature: Double?, val seedBase: Int)

/**
 * Everything that must be identical for two run sets to be comparable outside the dimension under
 * comparison (M2.2 §5).
 */
@Serializable
data class Manifest(
  val catalogueId: String,
  /**
   * Content hash of the decoded task set, not of the task directory: an edit to a file the decoder
   * never reads (`HELD_OUT.md`, say) leaves it unchanged.
   */
  val taskDirHash: String,
  val instructionsHash: String,
  val budgets: BudgetRecord,
  val repeats: Int,
  val samplingSchedule: SamplingSchedule,
  val classifierVersion: String,
  val pizcoCommit: String? = null,
  val adapterModuleVersion: String,
  val adapterIdentity: String,
  val variant: Variant,
  val model: ModelRecord,
  val hardware: Hardware,
  val loadConditionPolicy: String,
)

@Serializable
data class RunSet(
  val manifest: Manifest,
  val attempts: List<AttemptRecord>,
  /** Latency of the single unrecorded warm-up request, or null when none was made. */
  val warmUpMillis: Long? = null,
  /**
   * The volatile half of the serving observation — `expires_at` and the time of the probe.
   *
   * It lives here and **not** in [Manifest] on purpose: `compare` gates on every manifest field,
   * and a keep-alive deadline that moves between two runs of the same configuration would refuse a
   * legitimate comparison. [ModelRecord.servingConfig] carries the stable half, which is compared.
   */
  val servingObservation: Map<String, String> = emptyMap(),
  val constrainedGeneration: String = "deferred in this implementation",
)
