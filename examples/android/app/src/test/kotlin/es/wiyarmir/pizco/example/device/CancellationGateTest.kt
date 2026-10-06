package es.wiyarmir.pizco.example.device

import es.wiyarmir.pizco.model.llama.AttemptGrades
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/**
 * The cancellation gate of R-205, over synthetic record matrices.
 *
 * The gate is what decides whether a device run demonstrated design §6.3's cancellation contract,
 * and it used to be reachable only through a phone and a model. It is a pure function over records,
 * so this suite feeds it the matrices that matter — all inconclusive, two conclusive and one not,
 * one conclusive, and an attempt that failed a single element of the contract — and asserts the
 * verdict each one deserves. It is the twin of the iOS `CancellationGateTests`.
 */
class CancellationGateTest {

  private val modes = listOf(AttemptMode.CONSTRAINED, AttemptMode.UNCONSTRAINED)

  private fun contract(
    started: Boolean = true,
    requested: Boolean = true,
    nativeExitedWithinBound: Boolean = true,
    noEventsAfterExit: Boolean = true,
    engineReusable: Boolean = true,
  ) =
    CancellationContract(
      started = started,
      requested = requested,
      nativeExitedWithinBound = nativeExitedWithinBound,
      boundMillis = 500,
      latencyMillis = 42,
      noEventsAfterExit = noEventsAfterExit,
      engineReusable = engineReusable,
      probeStop = "EOS",
      probeTokens = 4,
    )

  private fun record(
    mode: AttemptMode,
    repeat: Int,
    outcome: AttemptOutcome,
    cancellation: CancellationContract?,
  ) =
    DeviceAttempt(
      format = DeviceAttempt.FORMAT,
      scenario = "cancel-mid-generation",
      mode = mode,
      repeat = repeat,
      warmUp = repeat == 1,
      outcome = outcome,
      grades = AttemptGrades(),
      cancellation = cancellation,
      device = DeviceIdentity("model", "os", "backend", BuildConfiguration.DEBUG),
      thermalState = null,
      loadCloseCycles = null,
    )

  /** Three repeats per mode, each described by its outcome and its contract. */
  private fun matrix(
    attempts: List<Pair<AttemptOutcome, CancellationContract?>>
  ): List<DeviceAttempt> = modes.flatMap { mode ->
    attempts.mapIndexed { index, (outcome, contract) -> record(mode, index + 1, outcome, contract) }
  }

  @Test
  fun aRecordSetWithNoCancellationAttemptIsNotGated() {
    val records =
      listOf(record(AttemptMode.CONSTRAINED, 1, AttemptOutcome.PASSED, cancellation = null))

    assertEquals(emptyList(), CancellationGate.failures(records, modes))
  }

  @Test
  fun everyRepeatInconclusiveFailsTheGate() {
    val records = matrix(List(3) { AttemptOutcome.INCONCLUSIVE to contract() })

    val failures = CancellationGate.failures(records, modes)
    assertEquals(2, failures.size, "one failure per mode: $failures")
    assertTrue(
      failures.all { it.contains("held on 0 of 3") },
      "an inconclusive attempt is evidence neither way, so it counts for nothing: $failures",
    )
  }

  @Test
  fun twoConclusivePassingRepeatsAndOneInconclusiveClearTheGate() {
    val records =
      matrix(
        listOf(
          AttemptOutcome.CANCELLED to contract(),
          AttemptOutcome.CANCELLED to contract(),
          AttemptOutcome.INCONCLUSIVE to contract(),
        )
      )

    assertEquals(emptyList(), CancellationGate.failures(records, modes))
  }

  @Test
  fun oneConclusiveRepeatPerModeFailsTheGate() {
    val records =
      matrix(
        listOf(
          AttemptOutcome.CANCELLED to contract(),
          AttemptOutcome.INCONCLUSIVE to contract(),
          AttemptOutcome.INCONCLUSIVE to contract(),
        )
      )

    val failures = CancellationGate.failures(records, modes)
    assertEquals(2, failures.size, failures.toString())
    assertTrue(failures.all { it.contains("held on 1 of 3") }, failures.toString())
    assertTrue(failures.all { it.contains("requires 2") }, failures.toString())
  }

  @Test
  fun aConclusiveAttemptThatMissedOneContractElementDoesNotCount() {
    for (broken in
      listOf(
        contract(started = false),
        contract(requested = false),
        contract(nativeExitedWithinBound = false),
        contract(noEventsAfterExit = false),
        contract(engineReusable = false),
      )) {
      assertFalse(
        CancellationGate.holds(
          record(AttemptMode.CONSTRAINED, 1, AttemptOutcome.CANCELLED, broken)
        ),
        "the contract is graded element by element: $broken",
      )
      val records =
        matrix(
          listOf(
            AttemptOutcome.CANCELLED to contract(),
            AttemptOutcome.CANCELLED to broken,
            AttemptOutcome.CANCELLED to contract(started = false),
          )
        )
      val failures = CancellationGate.failures(records, modes)
      assertEquals(2, failures.size, "$broken: $failures")
      assertTrue(failures.all { it.contains("held on 1 of 3") }, "$broken: $failures")
    }
  }

  @Test
  fun aModeWithNoCancellationAttemptOfItsOwnIsNotGatedOnTheOthers() {
    val records =
      List(3) { index ->
        record(AttemptMode.CONSTRAINED, index + 1, AttemptOutcome.CANCELLED, contract())
      }

    assertEquals(emptyList(), CancellationGate.failures(records, modes))
  }
}
