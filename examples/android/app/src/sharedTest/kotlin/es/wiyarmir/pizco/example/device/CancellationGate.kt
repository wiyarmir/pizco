package es.wiyarmir.pizco.example.device

/**
 * The harness gate for the cancellation scenario (R-205), apart from the machinery that runs it.
 *
 * At least [CONCLUSIVE_REQUIRED] of a mode's repeats must be **conclusive** and hold the whole
 * five-element contract of design §6.3. A generation that finished before the cancel took effect is
 * honest evidence of nothing, so it neither passes nor fails on its own; a mode in which most
 * repeats are inconclusive has not demonstrated the contract, and that is a harness failure rather
 * than a quiet pass.
 *
 * It is a pure function over the records the suite has already written, which is what lets it be
 * unit-tested over synthetic record matrices without a phone, a model or an emulator.
 */
object CancellationGate {

  /** How many of the repeats **per mode** must be conclusive and hold the whole contract. */
  const val CONCLUSIVE_REQUIRED: Int = 2

  /** Every element of design §6.3's cancellation contract, and nothing else. */
  fun holds(record: DeviceAttempt): Boolean {
    val contract = record.cancellation ?: return false
    return contract.started &&
      contract.requested &&
      contract.nativeExitedWithinBound &&
      contract.noEventsAfterExit &&
      contract.engineReusable
  }

  /** The harness failures this record set produces, one per mode that did not clear the gate. */
  fun failures(
    records: List<DeviceAttempt>,
    modes: List<AttemptMode>,
    required: Int = CONCLUSIVE_REQUIRED,
  ): List<String> = buildList {
    val cancellation = records.filter { it.cancellation != null }
    if (cancellation.isEmpty()) return@buildList
    for (mode in modes) {
      val ofMode = cancellation.filter { it.mode == mode }
      if (ofMode.isEmpty()) continue
      val conclusive = ofMode.count { it.outcome != AttemptOutcome.INCONCLUSIVE && holds(it) }
      if (conclusive < required) {
        add(
          "the cancellation contract held on $conclusive of ${ofMode.size} ${mode.wireName} " +
            "repeats; the gate requires $required"
        )
      }
    }
  }
}
