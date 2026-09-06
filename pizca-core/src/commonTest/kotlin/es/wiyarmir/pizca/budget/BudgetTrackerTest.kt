package es.wiyarmir.pizca.budget

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.TestTimeSource

@OptIn(ExperimentalTime::class)
class BudgetTrackerTest {
    @Test
    fun defaultBudgetsAllowStartingATurn() {
        val tracker = BudgetTracker(Budgets(), BudgetUsage(), TestTimeSource())

        assertNull(tracker.canStartTurn())
    }

    @Test
    fun exceedingMaxTurnsIsReported() {
        val tracker = BudgetTracker(Budgets(), BudgetUsage(), TestTimeSource())

        repeat(8) { tracker.recordTurn() }

        assertEquals(BudgetLimit.TURNS, tracker.canStartTurn())
        assertEquals(BudgetLimit.TURNS, tracker.exceeded())
    }

    @Test
    fun exceedingWallDeadlineIsReported() {
        val timeSource = TestTimeSource()
        val tracker = BudgetTracker(Budgets(), BudgetUsage(), timeSource)

        timeSource += 61.seconds

        assertEquals(BudgetLimit.WALL_DEADLINE, tracker.canStartTurn())
        assertEquals(BudgetLimit.WALL_DEADLINE, tracker.exceeded())
    }

    @Test
    fun carriesOverElapsedMillisFromAPreviousRunSegment() {
        val timeSource = TestTimeSource()
        val tracker = BudgetTracker(Budgets(), BudgetUsage(elapsedMillis = 59_000), timeSource)

        timeSource += 2.seconds

        assertEquals(BudgetLimit.WALL_DEADLINE, tracker.exceeded())
    }
}
