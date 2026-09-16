package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.model.llama.AttemptGrades
import es.wiyarmir.pizco.model.llama.GradeEvent
import es.wiyarmir.pizco.model.llama.Grading
import kotlinx.serialization.Serializable

/**
 * Design §6.2's grading, as a string bridge for Swift (R-202).
 *
 * There is **one** grading algorithm — `pizco-model-llama`'s [Grading] — and this is how an Apple
 * host reaches it. The iOS device subset records the very same [GradeEvent] sequence the JVM and
 * Android suites record, encodes it as the trace below, and gets back the same [AttemptGrades] the
 * desktop evaluation runner writes into its own records. A device record and an evaluation record
 * therefore say the same thing about the same events, and neither infers a response's envelope from
 * the run's final outcome.
 *
 * Only JSON and primitives cross, as everywhere else on this boundary, and nothing throws: a Kotlin
 * exception out of a function that is not `@Throws` terminates the Swift process, so a trace this
 * bridge cannot read is the value `{"invalid": <reason>}`.
 */
public object LlamaGradingBridge {

  /** The trace format this bridge reads. Bumped when the event vocabulary changes shape. */
  public const val FORMAT: Int = 2

  /**
   * Grades one attempt from its event trace.
   *
   * [traceJson] is `{"format":2,"events":[…],"predicateNames":[…],"failedPredicates":[…],
   * "status":…,"terminal":…,"decodeReasons":[…]}`, where each event is one `GradeEvent` under the
   * `type` discriminator the rest of this boundary uses: `turn_started`, `assistant_message`
   * (`actions`), `repair_requested` (`reason`), `run_failed` (`code`), `action_rejected`
   * (`toolName`, `code`, `message`), `action_completed` (`toolName`, `outcome`) and
   * `action_deduplicated` (`toolName`). An Apple host records **core's events alone** (R-207), so
   * the adapter-side markers `response_completed` and `response_failed` are read but never sent.
   *
   * Returns `{"grades": <AttemptGrades>}` or `{"invalid": <reason>}`.
   */
  public fun grade(traceJson: String): String {
    val trace =
      try {
        PizcoJson.decodeFromString(GradeTrace.serializer(), traceJson)
      } catch (failure: Throwable) {
        return answer(
          GradeAnswer(
            invalid =
              "the grading trace is not readable: " +
                (failure.message ?: failure::class.simpleName.orEmpty())
          )
        )
      }
    if (trace.format != FORMAT) {
      return answer(
        GradeAnswer(invalid = "the grading trace is format ${trace.format}, not $FORMAT")
      )
    }
    return answer(
      GradeAnswer(
        grades =
          Grading.grade(
            events = trace.events,
            predicateNames = trace.predicateNames,
            failedPredicates = trace.failedPredicates,
            status = trace.status,
            terminal = trace.terminal,
            decodeReasons = trace.decodeReasons,
          )
      )
    )
  }

  private fun answer(value: GradeAnswer): String =
    PizcoJson.encodeToString(GradeAnswer.serializer(), value)
}

/** One attempt's event trace, as the Apple binding hands it over. */
@Serializable
private data class GradeTrace(
  val format: Int,
  val events: List<GradeEvent> = emptyList(),
  val predicateNames: List<String> = emptyList(),
  val failedPredicates: List<String> = emptyList(),
  val status: String? = null,
  val terminal: String? = null,
  val decodeReasons: List<String> = emptyList(),
)

/** Exactly one member is ever set; `PizcoJson` writes neither nulls nor defaults. */
@Serializable
private data class GradeAnswer(val grades: AttemptGrades? = null, val invalid: String? = null)
