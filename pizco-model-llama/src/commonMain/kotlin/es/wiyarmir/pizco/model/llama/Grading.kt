package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Whether one model response carried a well-formed envelope (design §6.2).
 *
 * [NOT_EVALUATED] is the honest third value: the run was cancelled or failed before that response
 * existed, so the model was never asked to be right or wrong about it.
 */
@Serializable
public enum class EnvelopeGrade {
  VALID,
  INVALID,
  NOT_EVALUATED,
}

/**
 * Whether the arguments inside a well-formed envelope validated. [NA]: the response called no tool.
 */
@Serializable
public enum class ArgumentGrade {
  VALID,
  SCHEMA_INVALID,
  NA,
}

/**
 * What one response did to the world: the policy outcome of each action it proposed, and a pointer
 * into the attempt's own predicate results.
 *
 * [predicateRefs] is a list of names, never a copy of the verdicts: the verdicts are the attempt's,
 * not the response's. A response that dispatched nothing points at nothing, so a rejected or
 * repaired response never reads as having produced the domain state the predicates graded.
 */
@Serializable
public data class EffectGrade(
  val policyOutcomes: List<String> = emptyList(),
  val predicateRefs: List<String> = emptyList(),
)

/** The three independent facts of design §6.2 for one model response. */
@Serializable
public data class ResponseGrade(
  val index: Int,
  val envelope: EnvelopeGrade,
  val envelopeReason: String? = null,
  /**
   * The adapter's own decode-level reason for an invalid envelope, where the host supplied one.
   *
   * Core's [envelopeReason] says what core refused (`truncated`, `model reported an error finish
   * reason`); this says what the decoder saw. They are joined by order (R-207): the k-th decode
   * rejection belongs to the k-th response core repaired away *for a decode-level reason*, because
   * core emits `RepairRequested` in the same order the adapter recorded the rejections.
   */
  val decodeReason: String? = null,
  val arguments: ArgumentGrade,
  val argumentViolations: List<String> = emptyList(),
  val effect: EffectGrade = EffectGrade(),
)

/** The attempt's domain outcome, stated once, apart from every per-response fact. */
@Serializable
public data class FinalGrade(
  val terminal: String? = null,
  val status: String? = null,
  val failedPredicates: List<String> = emptyList(),
)

/**
 * The explicit aggregation design §6.2 asks for: the per-response grades, counts of each envelope
 * and argument value, whether a repair followed an invalid output, and the final domain outcome.
 *
 * Nothing here is inferred from anything else. An attempt can hold an invalid response followed by
 * a successful repair and both facts survive into the record; task success never implies schema
 * validity, and schema validity never implies task success.
 */
@Serializable
public data class AttemptGrades(
  val responses: List<ResponseGrade> = emptyList(),
  val envelopeCounts: Map<String, Int> = emptyMap(),
  val argumentCounts: Map<String, Int> = emptyMap(),
  val invalidThenRepaired: Boolean = false,
  val final: FinalGrade = FinalGrade(),
)

/**
 * The events grading reads, in the order the runtime produced them.
 *
 * A deliberately small vocabulary, translated from `RunEvent` and `ModelEvent` by
 * [GradingRecorder], so [Grading.grade] is a pure function over a sequence a test can write down.
 * It is `@Serializable` because the Apple binding grades through a string bridge over exactly this
 * sequence (R-202): one algorithm, one vocabulary, two callers.
 */
@Serializable
public sealed interface GradeEvent {

  /**
   * A turn opened, and every response of that turn follows it: core emits it once per turn, before
   * it asks the adapter for anything. A turn that ends without a response of its own is the
   * [EnvelopeGrade.NOT_EVALUATED] case.
   */
  @Serializable @SerialName("turn_started") public data object TurnStarted : GradeEvent

  /**
   * Core accepted a response: `RunEvent.AssistantMessage`, emitted after the transcript was
   * persisted and **before** the action it proposed is prepared (`TurnEngine.kt:728-731` precede
   * `prepareAction` at `TurnEngine.kt:742`). It is the boundary of an accepted response.
   *
   * [actions] is how many tool calls the accepted message carried.
   */
  @Serializable
  @SerialName("assistant_message")
  public data class AssistantMessage(val actions: Int) : GradeEvent

  /**
   * The run ended failed: `RunEvent.RunFinished(RunResult.Failed)`, whose [code] is the run
   * failure's own (`model_error` for an engine failure). It is the boundary of a response the
   * engine never produced, where the turn it ends had no response of its own — or had one core
   * repaired away and was still waiting on the regeneration it asked for (R-208).
   */
  @Serializable @SerialName("run_failed") public data class RunFailed(val code: String) : GradeEvent

  /**
   * One model response as the **adapter** reported it, terminal. [actions] is how many tool calls
   * it proposed.
   *
   * A host-side marker, not one of core's events: only the desktop evaluation runner records it,
   * because its recorder sees the adapter's `ModelEvent` stream inline with core's (R-207). A trace
   * that carries these is graded from them; a trace of core's events alone is graded from
   * [AssistantMessage], [RepairRequested] and [RunFailed], and both readings agree.
   */
  @Serializable
  @SerialName("response_completed")
  public data class ResponseCompleted(val finishReason: FinishReason, val actions: Int) : GradeEvent

  /** The adapter failed instead of completing: no response to grade, and the code says why. */
  @Serializable
  @SerialName("response_failed")
  public data class ResponseFailed(val code: String) : GradeEvent

  /**
   * Core asked for a regeneration, with its reason: the envelope it repaired away was not valid
   * (`TurnEngine.kt:801`, inside `generateWithRepairs`, and core emits it **instead of** an
   * [AssistantMessage] for that response). It is therefore the boundary of a repaired response.
   */
  @Serializable
  @SerialName("repair_requested")
  public data class RepairRequested(val reason: String) : GradeEvent

  @Serializable
  @SerialName("action_rejected")
  public data class ActionRejected(val toolName: String, val code: String, val message: String) :
    GradeEvent

  @Serializable
  @SerialName("action_completed")
  public data class ActionCompleted(val toolName: String, val outcome: String) : GradeEvent

  @Serializable
  @SerialName("action_deduplicated")
  public data class ActionDeduplicated(val toolName: String) : GradeEvent
}

/**
 * Grades one attempt's responses from its event sequence.
 *
 * This is the **one** grading algorithm (R-202). The desktop evaluation runner, both device suites
 * and the Apple string bridge all call it: a device record and an evaluation record therefore say
 * the same thing about the same event sequence, and neither infers a response's envelope from the
 * run's final outcome.
 */
public object Grading {

  /** Core's own prefix on a schema rejection message; the violations follow it, comma-separated. */
  private const val VIOLATION_PREFIX = "schema violations: "

  /**
   * Core's reasons for a repair that the **decoder** also has something to say about.
   *
   * A batch or a duplicate action id is core's own reading of a well-decoded envelope; a truncation
   * or an error finish reason is the decoder's rejection reaching core. Only the latter consumes a
   * decode reason, so the join by order stays honest (R-207).
   */
  private val DECODE_LEVEL_REPAIRS = listOf("truncated", "model reported an error finish reason")

  /**
   * The three facts per response, and the attempt's explicit aggregation of them.
   *
   * **Response boundaries come from core's own event order (R-207).** An accepted response is its
   * [GradeEvent.AssistantMessage]; a repaired one is its [GradeEvent.RepairRequested], which core
   * emits instead of an assistant message; a run the engine failed is its [GradeEvent.RunFailed]. A
   * trace that also carries the adapter's own [GradeEvent.ResponseCompleted] markers — only the
   * desktop evaluation runner records those — is graded from the markers instead, and the two
   * readings agree response for response.
   *
   * A response window runs from one boundary to the next, and never across a
   * [GradeEvent.TurnStarted]: core finishes a turn's actions before it opens the next turn, so a
   * turn's action events belong to the response of that turn and to no other.
   *
   * [predicateNames] and [failedPredicates] are the attempt's own domain predicates: the first is
   * what a response that dispatched something points at, the second is stated once in [FinalGrade].
   * A policy outcome is never an argument grade — an `ActionRejected` whose code is `denied` or
   * `denied_by_user` leaves the arguments [ArgumentGrade.VALID] and records the denial as effect.
   *
   * [decodeReasons] are the adapter's own decode rejections, oldest first (`LlamaDiagnostics`
   * supplies them); they are joined by order onto the responses core repaired away for a
   * decode-level reason.
   */
  public fun grade(
    events: List<GradeEvent>,
    predicateNames: List<String>,
    failedPredicates: List<String>,
    status: String?,
    terminal: String?,
    decodeReasons: List<String> = emptyList(),
  ): AttemptGrades {
    // Which reading this trace asks for. The adapter's markers are recorded by one caller only;
    // where they are present they are the finer record of what the model produced, and core's own
    // boundaries would double-count against them.
    val hostMarked = events.any {
      it is GradeEvent.ResponseCompleted || it is GradeEvent.ResponseFailed
    }

    val responses = mutableListOf<ResponseGrade>()
    var open: Open? = null
    var window = mutableListOf<GradeEvent>()
    var turnOpen = false
    var turnAnswered = false
    // Core asked for a regeneration and has not received it. A repair is a response core asked the
    // model for, so until the next response arrives the turn still owes one, even though the
    // envelope that was repaired away has already been graded (R-208).
    var repairPending = false
    var unansweredTurns = 0
    val decodes = ArrayDeque(decodeReasons)

    // The turn still owes a response: it produced none at all, or the last thing that happened in
    // it was core asking for a repair nobody answered.
    fun owing() = turnOpen && (!turnAnswered || repairPending)

    fun close() {
      val completed = open ?: return
      responses += completed(responses.size, completed, window, predicateNames, decodes)
      open = null
      window = mutableListOf()
    }

    fun answer(value: Open) {
      close()
      open = value
      turnAnswered = true
    }

    fun unevaluated(reason: String) {
      close()
      responses +=
        ResponseGrade(
          index = responses.size,
          envelope = EnvelopeGrade.NOT_EVALUATED,
          envelopeReason = reason,
          arguments = ArgumentGrade.NA,
        )
      turnAnswered = true
    }

    for (event in events) {
      when (event) {
        is GradeEvent.TurnStarted -> {
          close()
          if (owing()) unansweredTurns++
          turnOpen = true
          turnAnswered = false
          repairPending = false
        }
        is GradeEvent.ResponseCompleted ->
          if (hostMarked) {
            answer(Open(event.actions, finishReason = event.finishReason))
            repairPending = false
          }
        is GradeEvent.ResponseFailed ->
          if (hostMarked) {
            unevaluated(event.code)
            repairPending = false
          }
        is GradeEvent.AssistantMessage ->
          if (!hostMarked) {
            answer(Open(event.actions))
            repairPending = false
          }
        is GradeEvent.RunFailed ->
          // A run that failed after its turn had already produced a response ends the attempt; it
          // is not a further response the model was asked for — unless the response the turn last
          // produced was a repair request, whose regeneration is what the engine failed to deliver.
          if (!hostMarked && owing()) {
            unevaluated(event.code)
            repairPending = false
          }
        is GradeEvent.RepairRequested -> {
          if (hostMarked) window += event
          else answer(Open(actions = 0, repairReason = event.reason))
          repairPending = true
        }
        else -> window += event
      }
    }
    close()
    if (owing()) unansweredTurns++
    // A turn that produced no response at all — the run was cancelled or the budget ran out — is
    // graded, honestly, as a response nobody ever asked the model to be right about. It is tracked
    // per turn rather than counted against the responses, because a turn that held two responses
    // used to hide a turn that held none.
    repeat(unansweredTurns) {
      responses +=
        ResponseGrade(
          index = responses.size,
          envelope = EnvelopeGrade.NOT_EVALUATED,
          envelopeReason = "the run ended before this turn produced a complete output",
          arguments = ArgumentGrade.NA,
        )
    }

    return AttemptGrades(
      responses = responses,
      envelopeCounts = counts(responses.map { it.envelope.name }),
      argumentCounts = counts(responses.map { it.arguments.name }),
      invalidThenRepaired = invalidThenRepaired(responses),
      final = FinalGrade(terminal = terminal, status = status, failedPredicates = failedPredicates),
    )
  }

  /**
   * One response that has begun but whose window is still open.
   *
   * [finishReason] is set only under the adapter-marker reading; [repairReason] only under core's,
   * where a repaired response has no assistant message and therefore no actions of its own.
   */
  private data class Open(
    val actions: Int,
    val finishReason: FinishReason? = null,
    val repairReason: String? = null,
  )

  /**
   * True when an invalid response was followed by another response the model actually produced: a
   * repair that was asked for and never answered (the budget ran out, the run was cancelled) is not
   * a repair that happened.
   */
  private fun invalidThenRepaired(responses: List<ResponseGrade>): Boolean =
    responses.withIndex().any { (index, response) ->
      response.envelope == EnvelopeGrade.INVALID &&
        responses.drop(index + 1).any { it.envelope != EnvelopeGrade.NOT_EVALUATED }
    }

  private fun counts(values: List<String>): Map<String, Int> =
    values.groupingBy { it }.eachCount().toList().sortedBy { it.first }.toMap()

  private fun completed(
    index: Int,
    response: Open,
    window: List<GradeEvent>,
    predicateNames: List<String>,
    decodes: ArrayDeque<String>,
  ): ResponseGrade {
    val repair = window.filterIsInstance<GradeEvent.RepairRequested>().firstOrNull()
    val truncatedOrErrored =
      response.finishReason == FinishReason.ERROR || response.finishReason == FinishReason.LENGTH
    // Core repairs a batch of actions and a duplicate action id as well as an ERROR or LENGTH
    // finish: a repair request is core saying the envelope it received was not usable, whatever
    // the finish reason said.
    val envelope =
      if (response.repairReason != null || truncatedOrErrored || repair != null) {
        EnvelopeGrade.INVALID
      } else EnvelopeGrade.VALID
    val reason =
      when {
        envelope == EnvelopeGrade.VALID -> null
        response.repairReason != null -> response.repairReason
        repair != null -> repair.reason
        else -> "finish reason ${response.finishReason}, no repair requested"
      }
    val decodeReason =
      if (envelope == EnvelopeGrade.INVALID && reason in DECODE_LEVEL_REPAIRS) {
        decodes.removeFirstOrNull()
      } else null

    val rejections = window.filterIsInstance<GradeEvent.ActionRejected>()
    val schemaInvalid = rejections.filter { it.code == ErrorCodes.SCHEMA_INVALID }
    val arguments =
      when {
        // Core never validated the arguments of an envelope it repaired away: it emits
        // RepairRequested instead of the assistant message, before any action is prepared. There
        // is nothing to grade, under either reading of the trace.
        envelope == EnvelopeGrade.INVALID -> ArgumentGrade.NA
        response.actions == 0 -> ArgumentGrade.NA
        schemaInvalid.isNotEmpty() -> ArgumentGrade.SCHEMA_INVALID
        // A policy denial (ErrorCodes.DENIED, ErrorCodes.DENIED_BY_USER) says nothing about the
        // arguments: core validated them before the policy ever saw the action.
        else -> ArgumentGrade.VALID
      }

    val outcomes = window.mapNotNull { event ->
      when (event) {
        is GradeEvent.ActionRejected ->
          if (event.code == ErrorCodes.DENIED || event.code == ErrorCodes.DENIED_BY_USER) {
            "${event.toolName}: policy denied(${event.code})"
          } else "${event.toolName}: rejected(${event.code})"
        is GradeEvent.ActionCompleted -> "${event.toolName}: completed(${event.outcome})"
        is GradeEvent.ActionDeduplicated -> "${event.toolName}: deduplicated"
        else -> null
      }
    }
    val dispatched = window.any { it is GradeEvent.ActionCompleted }

    return ResponseGrade(
      index = index,
      envelope = envelope,
      envelopeReason = reason,
      decodeReason = decodeReason,
      arguments = arguments,
      argumentViolations = schemaInvalid.flatMap { violations(it.message) },
      effect =
        EffectGrade(
          policyOutcomes = outcomes,
          predicateRefs = if (dispatched) predicateNames else emptyList(),
        ),
    )
  }

  /** Core formats them as one message; a message in another shape is kept whole rather than cut. */
  private fun violations(message: String): List<String> =
    if (message.startsWith(VIOLATION_PREFIX)) {
      message.removePrefix(VIOLATION_PREFIX).split(", ").filter { it.isNotBlank() }
    } else listOf(message)
}

/**
 * Translates one attempt's `RunEvent`s — and, where a host also observes them, the adapter's own
 * `ModelEvent`s — into [GradeEvent]s.
 *
 * Core's events alone are a complete trace (R-207): [Grading.grade] takes its response boundaries
 * from them, so a host that cannot see the adapter's stream in the run's own order simply does not
 * call [record] and grades the same attempt identically. The desktop evaluation runner does see
 * both streams inline on the run's coroutine and records both.
 *
 * The list is thread-safe because a record is built after the attempt's scope has ended, and
 * because a host may observe the two streams from different dispatchers.
 *
 * The tool name of a completed action is learned from the validation or start event that precedes
 * it: `ActionCompleted` carries only the action key.
 */
@OptIn(ExperimentalAtomicApi::class)
public class GradingRecorder : EventSink {

  /** One immutable value, swapped by compare-and-set: no reader ever sees half of an update. */
  private data class State(
    val events: List<GradeEvent> = emptyList(),
    val toolNames: Map<String, String> = emptyMap(),
  )

  private val state = AtomicReference(State())

  private fun update(block: (State) -> State) {
    while (true) {
      val current = state.load()
      if (state.compareAndSet(current, block(current))) return
    }
  }

  public fun events(): List<GradeEvent> = state.load().events

  private fun append(event: GradeEvent) {
    update { it.copy(events = it.events + event) }
  }

  /** Called for every event of the adapter this attempt used. */
  public fun record(event: ModelEvent) {
    when (event) {
      is ModelEvent.Complete ->
        append(
          GradeEvent.ResponseCompleted(event.response.finishReason, event.response.actions.size)
        )
      is ModelEvent.Failed -> append(GradeEvent.ResponseFailed(event.failure.code))
      is ModelEvent.TextDelta -> Unit
    }
  }

  override suspend fun emit(event: RunEvent) {
    when (event) {
      is RunEvent.TurnStarted -> append(GradeEvent.TurnStarted)
      is RunEvent.AssistantMessage ->
        append(GradeEvent.AssistantMessage(event.message.actions.size))
      is RunEvent.RepairRequested -> append(GradeEvent.RepairRequested(event.reason))
      is RunEvent.RunFinished ->
        (event.result as? RunResult.Failed)?.let { append(GradeEvent.RunFailed(it.failure.code)) }
      is RunEvent.ActionValidated ->
        update {
          it.copy(toolNames = it.toolNames + (event.actionKey.value to event.action.toolName))
        }
      is RunEvent.ActionStarted ->
        update { it.copy(toolNames = it.toolNames + (event.actionKey.value to event.toolName)) }
      is RunEvent.ActionRejected ->
        append(GradeEvent.ActionRejected(event.toolName, event.code, event.message))
      is RunEvent.ActionDeduplicated ->
        append(GradeEvent.ActionDeduplicated(name(event.actionKey.value)))
      is RunEvent.ActionCompleted ->
        append(
          GradeEvent.ActionCompleted(
            name(event.actionKey.value),
            when (val outcome = event.outcome) {
              is ToolOutcome.Success -> "success"
              is ToolOutcome.Failure -> "failure(${outcome.code})"
            },
          )
        )
      else -> Unit
    }
  }

  private fun name(actionKey: String): String = state.load().toolNames[actionKey] ?: "unavailable"
}

/**
 * The one vocabulary for a run's terminal result in a record's `grades.final.terminal` (R-220).
 *
 * Every harness that writes a `DeviceAttempt` or a scenario report writes this form: a lower-case
 * label, with the detail that distinguishes one terminal of that kind from another in parentheses —
 * the budget limit for an exhausted run, the failure code for a failed one. It is the desktop
 * evaluation runner's own form, kept here because the device suites write the same field and the
 * point of R-207's shared grading is that the record kinds compare field for field.
 *
 * `null` is a run that produced no terminal event at all, which a cancelled generation never does.
 */
public object RunTerminal {

  public fun label(result: RunResult?): String? =
    when (result) {
      null -> null
      is RunResult.Completed -> "completed"
      is RunResult.AwaitingInput -> "awaiting_input"
      is RunResult.AwaitingConfirmation -> "awaiting_confirmation"
      is RunResult.Exhausted -> "exhausted(${result.limit})"
      is RunResult.Failed -> "failed(${result.failure.code})"
      is RunResult.RecoveryRequired -> "recovery_required"
      is RunResult.Busy -> "busy"
    }
}
