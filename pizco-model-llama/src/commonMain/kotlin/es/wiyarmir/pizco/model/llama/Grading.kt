package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.RunEvent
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
   * A turn opened. Turns are **counted**, not used as response boundaries: a turn that produced no
   * response at all is the [EnvelopeGrade.NOT_EVALUATED] case, and counting is the only reading
   * that does not depend on this event reaching the recorder before the response it opened (the
   * Apple binding observes the two streams through different isolation domains).
   */
  @Serializable @SerialName("turn_started") public data object TurnStarted : GradeEvent

  /** One model response, terminal. [actions] is how many tool calls it proposed. */
  @Serializable
  @SerialName("response_completed")
  public data class ResponseCompleted(val finishReason: FinishReason, val actions: Int) : GradeEvent

  /** The adapter failed instead of completing: no response to grade, and the code says why. */
  @Serializable
  @SerialName("response_failed")
  public data class ResponseFailed(val code: String) : GradeEvent

  /**
   * Core asked for a regeneration, with its reason: the envelope it repaired away was not valid.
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
   * The three facts per response, and the attempt's explicit aggregation of them.
   *
   * A response window runs from one completion to the next: core's repair loop lives *inside* a
   * turn, so a turn can hold several responses, and the `RepairRequested` that followed a response
   * is part of that response's window rather than of the next one.
   *
   * [predicateNames] and [failedPredicates] are the attempt's own domain predicates: the first is
   * what a response that dispatched something points at, the second is stated once in [FinalGrade].
   * A policy outcome is never an argument grade — an `ActionRejected` whose code is `denied` or
   * `denied_by_user` leaves the arguments [ArgumentGrade.VALID] and records the denial as effect.
   */
  public fun grade(
    events: List<GradeEvent>,
    predicateNames: List<String>,
    failedPredicates: List<String>,
    status: String?,
    terminal: String?,
  ): AttemptGrades {
    val responses = mutableListOf<ResponseGrade>()
    var open: GradeEvent.ResponseCompleted? = null
    var window = mutableListOf<GradeEvent>()
    var turns = 0

    fun close() {
      val completed = open ?: return
      responses += completed(responses.size, completed, window, predicateNames)
      open = null
      window = mutableListOf()
    }

    for (event in events) {
      when (event) {
        is GradeEvent.TurnStarted -> turns++
        is GradeEvent.ResponseCompleted -> {
          close()
          open = event
        }
        is GradeEvent.ResponseFailed -> {
          close()
          responses +=
            ResponseGrade(
              index = responses.size,
              envelope = EnvelopeGrade.NOT_EVALUATED,
              envelopeReason = event.code,
              arguments = ArgumentGrade.NA,
            )
        }
        else -> window += event
      }
    }
    close()
    // A turn that produced no response at all — the run was cancelled or the budget ran out — is
    // graded, honestly, as a response nobody ever asked the model to be right about.
    repeat((turns - responses.size).coerceAtLeast(0)) {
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
    response: GradeEvent.ResponseCompleted,
    window: List<GradeEvent>,
    predicateNames: List<String>,
  ): ResponseGrade {
    val repair = window.filterIsInstance<GradeEvent.RepairRequested>().firstOrNull()
    val truncatedOrErrored =
      response.finishReason == FinishReason.ERROR || response.finishReason == FinishReason.LENGTH
    // Core repairs a batch of actions and a duplicate action id as well as an ERROR or LENGTH
    // finish: a repair request is core saying the envelope it received was not usable, whatever
    // the finish reason said.
    val envelope =
      if (truncatedOrErrored || repair != null) EnvelopeGrade.INVALID else EnvelopeGrade.VALID
    val reason =
      when {
        envelope == EnvelopeGrade.VALID -> null
        repair != null -> repair.reason
        else -> "finish reason ${response.finishReason}, no repair requested"
      }

    val rejections = window.filterIsInstance<GradeEvent.ActionRejected>()
    val schemaInvalid = rejections.filter { it.code == ErrorCodes.SCHEMA_INVALID }
    val arguments =
      when {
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
 * Translates one attempt's `RunEvent`s and the adapter's own `ModelEvent`s into [GradeEvent]s.
 *
 * Both streams are produced on the run's own coroutine wherever a host can arrange it — core calls
 * the sink inline and the adapter's flow is collected there — so one append-only list preserves
 * their real order. The list is thread-safe anyway, because a host may observe the two streams from
 * different dispatchers (the Apple facade drains events on its own actor), and because a record is
 * built after the attempt's scope has ended.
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
      is RunEvent.RepairRequested -> append(GradeEvent.RepairRequested(event.reason))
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
