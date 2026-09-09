package es.wiyarmir.pizco.evaluation

/**
 * Collects driver-side contract breaches (a driver asked for a tool the scenario forbids, replied
 * with malformed arguments, ...). A non-empty list fails the scenario regardless of its predicates:
 * a run that only passed because the driver cheated is not a pass.
 */
class DriverViolations {
  private val recorded = mutableListOf<String>()

  val all: List<String>
    get() = recorded.toList()

  fun record(message: String) {
    recorded.add(message)
  }
}
