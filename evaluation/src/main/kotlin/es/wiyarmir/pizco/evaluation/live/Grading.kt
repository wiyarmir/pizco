package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.evaluation.PredicateResult
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.RunEvent
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.Serializable

/**
 * Whether one model response carried a well-formed envelope (design §6.2).
 *
 * [NOT_EVALUATED] is the honest third value: the run was cancelled or failed before that response
 * existed, so the model was never asked to be right or wrong about it.
 */
@Serializable
enum class EnvelopeGrade {
  VALID,
  INVALID,
  NOT_EVALUATED,
}

/**
 * Whether the arguments inside a well-formed envelope validated. [NA]: the response called no tool.
 */
@Serializable
enum class ArgumentGrade {
  VALID,
  SCHEMA_INVALID,
  NA,
}

/**
 * What one response did to the world: the policy outcome of each action it proposed, and a pointer
 * into the attempt's own predicate results.
 *
 * [predicateRefs] is a list of names, never a copy of the verdicts: the verdicts live in
 * [AttemptRecord.predicates] and are the attempt's, not the response's. A response that dispatched
 * nothing points at nothing, so a rejected or repaired response never reads as having produced the
 * domain state the predicates graded.
 */
@Serializable
data class EffectGrade(
  val policyOutcomes: List<String> = emptyList(),
  val predicateRefs: List<String> = emptyList(),
)

/** The three independent facts of design §6.2 for one model response. */
@Serializable
data class ResponseGrade(
  val index: Int,
  val envelope: EnvelopeGrade,
  val envelopeReason: String? = null,
  val arguments: ArgumentGrade,
  val argumentViolations: List<String> = emptyList(),
  val effect: EffectGrade = EffectGrade(),
)

/** The attempt's domain outcome, stated once, apart from every per-response fact. */
@Serializable
data class FinalGrade(
  val terminal: String? = null,
  val status: AttemptStatus? = null,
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
data class AttemptGrades(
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
 */
sealed interface GradeEvent {

  /**
   * A turn opened. A turn that never completes a response is the [EnvelopeGrade.NOT_EVALUATED]
   * case.
   */
  data object TurnStarted : GradeEvent

  /** One model response, terminal. [actions] is how many tool calls it proposed. */
  data class ResponseCompleted(val finishReason: FinishReason, val actions: Int) : GradeEvent

  /** The adapter failed instead of completing: no response to grade, and the code says why. */
  data class ResponseFailed(val code: String) : GradeEvent

  /**
   * Core asked for a regeneration, with its reason: the envelope it repaired away was not valid.
   */
  data class RepairRequested(val reason: String) : GradeEvent

  data class ActionRejected(val toolName: String, val code: String, val message: String) :
    GradeEvent

  data class ActionCompleted(val toolName: String, val outcome: String) : GradeEvent

  data class ActionDeduplicated(val toolName: String) : GradeEvent
}

/** Grades one attempt's responses from its event sequence. */
object Grading {

  /** Core's own prefix on a schema rejection message; the violations follow it, comma-separated. */
  private const val VIOLATION_PREFIX = "schema violations: "

  /**
   * The three facts per response, and the attempt's explicit aggregation of them.
   *
   * A response window runs from one completion to the next: core's repair loop lives *inside* a
   * turn, so a turn can hold several responses, and the `RepairRequested` that followed a response
   * is part of that response's window rather than of the next one.
   */
  fun grade(
    events: List<GradeEvent>,
    predicates: List<PredicateResult>,
    status: AttemptStatus?,
    terminal: String?,
  ): AttemptGrades {
    val responses = mutableListOf<ResponseGrade>()
    var open: GradeEvent.ResponseCompleted? = null
    var window = mutableListOf<GradeEvent>()
    var turnOpen = false

    fun close() {
      val completed = open ?: return
      responses += completed(responses.size, completed, window, predicates)
      open = null
      window = mutableListOf()
    }

    for (event in events) {
      when (event) {
        is GradeEvent.TurnStarted -> {
          close()
          turnOpen = true
        }
        is GradeEvent.ResponseCompleted -> {
          close()
          open = event
          turnOpen = false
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
          turnOpen = false
        }
        else -> window += event
      }
    }
    close()
    if (turnOpen) {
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
      final =
        FinalGrade(
          terminal = terminal,
          status = status,
          failedPredicates = predicates.filterNot { it.passed }.map { it.name },
        ),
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
    values.groupingBy { it }.eachCount().toSortedMap().toMap()

  private fun completed(
    index: Int,
    response: GradeEvent.ResponseCompleted,
    window: List<GradeEvent>,
    predicates: List<PredicateResult>,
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
        else -> ArgumentGrade.VALID
      }

    val outcomes = window.mapNotNull { event ->
      when (event) {
        is GradeEvent.ActionRejected -> "${event.toolName}: rejected(${event.code})"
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
          predicateRefs = if (dispatched) predicates.map { it.name } else emptyList(),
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
 * Both streams are produced on the run's own coroutine — the sink is called inline by the engine
 * and the adapter's flow is collected there — so one append-only list preserves their real order.
 * It is thread-safe anyway, because the runner builds the record after the attempt's scope has
 * ended and an adapter is free to emit from a dispatcher of its own.
 *
 * The tool name of a completed action is learned from the validation or start event that precedes
 * it: `ActionCompleted` carries only the action key.
 */
class GradingRecorder : EventSink {

  private val events = CopyOnWriteArrayList<GradeEvent>()
  private val toolNames = ConcurrentHashMap<String, String>()

  fun events(): List<GradeEvent> = events.toList()

  /** Called for every event of the adapter this attempt used. */
  fun record(event: ModelEvent) {
    when (event) {
      is ModelEvent.Complete ->
        events +=
          GradeEvent.ResponseCompleted(event.response.finishReason, event.response.actions.size)
      is ModelEvent.Failed -> events += GradeEvent.ResponseFailed(event.failure.code)
      is ModelEvent.TextDelta -> Unit
    }
  }

  override suspend fun emit(event: RunEvent) {
    when (event) {
      is RunEvent.TurnStarted -> events += GradeEvent.TurnStarted
      is RunEvent.RepairRequested -> events += GradeEvent.RepairRequested(event.reason)
      is RunEvent.ActionValidated -> toolNames[event.actionKey.value] = event.action.toolName
      is RunEvent.ActionStarted -> toolNames[event.actionKey.value] = event.toolName
      is RunEvent.ActionRejected ->
        events += GradeEvent.ActionRejected(event.toolName, event.code, event.message)
      is RunEvent.ActionDeduplicated ->
        events += GradeEvent.ActionDeduplicated(name(event.actionKey.value))
      is RunEvent.ActionCompleted ->
        events +=
          GradeEvent.ActionCompleted(
            name(event.actionKey.value),
            when (val outcome = event.outcome) {
              is ToolOutcome.Success -> "success"
              is ToolOutcome.Failure -> "failure(${outcome.code})"
            },
          )
      else -> Unit
    }
  }

  private fun name(actionKey: String): String = toolNames[actionKey] ?: UNAVAILABLE
}
