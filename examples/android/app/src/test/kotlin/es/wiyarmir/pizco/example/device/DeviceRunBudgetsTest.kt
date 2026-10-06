package es.wiyarmir.pizco.example.device

import es.wiyarmir.pizco.budget.BudgetLimit
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.example.config.AdapterHandle
import es.wiyarmir.pizco.example.session.OperationStart
import es.wiyarmir.pizco.example.session.SessionOwner
import es.wiyarmir.pizco.example.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.example.testing.ScriptedStep
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

/**
 * The device suite's budgets, and the plumbing that carries them to core (R-214).
 *
 * The first embedded Pixel run was bounded by `Budgets()`'s default 60 s deadline because the owner
 * had no way to be given another, and 13 of its 24 attempts ended `Exhausted(WALL_DEADLINE)` at
 * 60.0-60.1 s on a device whose longest run that ended on its own took 55.3 s. Two facts keep that
 * from recurring: the deadline the device suite runs under is longer than the figure measured on
 * the device, and a deadline handed to [SessionOwner] is the one core actually enforces.
 */
class DeviceRunBudgetsTest {

  private val mainDispatcher = StandardTestDispatcher()
  private lateinit var dir: File

  @BeforeTest
  fun setUp() {
    Dispatchers.setMain(mainDispatcher)
    dir = File.createTempFile("pizco-budgets", "").apply { delete() }.also { it.mkdirs() }
  }

  @AfterTest
  fun tearDown() {
    Dispatchers.resetMain()
    dir.deleteRecursively()
  }

  @Test
  fun theDeviceDeadlineIsLongerThanTheEndToEndMeasuredOnTheDevice() {
    assertTrue(
      DeviceRunBudgets.WALL_DEADLINE > DeviceRunBudgets.MEASURED_END_TO_END,
      "a deadline at or below the measured end-to-end decides outcomes instead of bounding them",
    )
    assertEquals(5.minutes, DeviceRunBudgets.budgets().wallDeadline)
  }

  /**
   * A deadline is a poor bound on a model that will not stop talking: with no token cap the adapter
   * forwards `0` to the shim, which caps nothing, and run3's reuse probes spent the whole five
   * minutes decoding into `n_ctx` on the prompt "Say ok." (R-225).
   */
  @Test
  fun everyDeviceGenerationIsBoundedInTokensAsWellAsInWallTime() {
    assertEquals(512, DeviceRunBudgets.budgets().maxOutputTokens)
    assertTrue(
      DeviceRunBudgets.MAX_OUTPUT_TOKENS > 31,
      "the bound must clear the largest complete generation any committed device record holds",
    )
  }

  @Test
  fun theHarnessWaitsLongerThanTheRunsOwnDeadline() {
    assertTrue(
      DeviceRunBudgets.ATTEMPT_BOUND > DeviceRunBudgets.WALL_DEADLINE,
      "a harness that gives up before core does turns a recorded outcome into a harness failure",
    )
  }

  @Test
  fun theBudgetsTheOwnerIsGivenAreTheOnesCoreEnforces() =
    runTest(mainDispatcher) {
      val adapter = ScriptedModelAdapter(listOf(ScriptedStep.Hang))
      val owner =
        SessionOwner(
          SessionOwner.Deps(
            storeDir = dir,
            adapterFactory = { AdapterHandle(adapter) {} },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            budgets = DeviceRunBudgets.budgets(),
          )
        )

      val startedAt = testScheduler.currentTime
      assertEquals(OperationStart.Started, owner.send("hang until the deadline"))
      owner.awaitIdle()
      advanceUntilIdle()
      val waited = testScheduler.currentTime - startedAt

      // The adapter never terminates, so the only thing that can end this run is the deadline the
      // owner was given — and the run ends at it rather than at core's own 60 s default.
      val finished =
        assertNotNull(
          owner.recentEvents().filterIsInstance<RunEvent.RunFinished>().lastOrNull(),
          "the run must finish: it was bounded by a deadline",
        )
      val exhausted = assertIs<RunResult.Exhausted>(finished.result)
      assertEquals(BudgetLimit.WALL_DEADLINE, exhausted.limit)
      assertEquals(1, adapter.requests.size, "the deadline fired on the turn the adapter hung on")
      // The deadline core waited on is the one the owner was given, not core's own default: the
      // scheduler's virtual clock advanced by the whole device deadline before the run ended.
      // (The wait is the device deadline less the few real milliseconds the run spent getting to
      // the
      // adapter, which is why this is a range and not an equality.)
      assertTrue(
        waited > Budgets().wallDeadline.inWholeMilliseconds &&
          waited <= DeviceRunBudgets.WALL_DEADLINE.inWholeMilliseconds,
        "core waited ${waited}ms; it was given ${DeviceRunBudgets.WALL_DEADLINE} and would have " +
          "waited ${Budgets().wallDeadline} on its own default",
      )
      owner.onCleared()
    }
}
