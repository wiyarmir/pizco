package es.wiyarmir.pizco.budget

import es.wiyarmir.pizco.tool.BudgetSnapshot
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.serialization.Serializable

@Serializable
public data class Budgets(
  val maxTurns: Int = 8,
  val maxToolCalls: Int = 8,
  val maxRepairs: Int = 1,
  val wallDeadline: Duration = 60.seconds,
  val maxArgumentBytes: Int = 16_384,
  val maxToolResultBytes: Int = 16_384,
  val maxOutputTokens: Int? = null,
  /**
   * Upper bound on how long a best-effort cleanup persist (on cancellation/host failure) may run.
   */
  val cleanupDeadline: Duration = 5.seconds,
)

@Serializable
public data class BudgetUsage(
  val turns: Int = 0,
  val toolCalls: Int = 0,
  val repairs: Int = 0,
  val elapsedMillis: Long = 0,
)

@Serializable
public enum class BudgetLimit {
  TURNS,
  TOOL_CALLS,
  REPAIRS,
  WALL_DEADLINE,
}

public fun interface EpochClock {
  public fun nowMillis(): Long
}

/**
 * Monotonic elapsed tracking. Persisted elapsedMillis from a previous run segment is carried over
 * on resume.
 */
public class BudgetTracker(
  private val budgets: Budgets,
  initial: BudgetUsage,
  private val timeSource: TimeSource = TimeSource.Monotonic,
) {
  private val mark = timeSource.markNow()
  private val initialUsage = initial
  private var turns = initial.turns
  private var toolCalls = initial.toolCalls
  private var repairs = initial.repairs

  public val usage: BudgetUsage
    get() =
      BudgetUsage(
        turns = turns,
        toolCalls = toolCalls,
        repairs = repairs,
        elapsedMillis = initialUsage.elapsedMillis + mark.elapsedNow().inWholeMilliseconds,
      )

  private fun wallExceeded(): Boolean =
    usage.elapsedMillis >= budgets.wallDeadline.inWholeMilliseconds

  public fun exceeded(): BudgetLimit? =
    when {
      wallExceeded() -> BudgetLimit.WALL_DEADLINE
      turns >= budgets.maxTurns -> BudgetLimit.TURNS
      toolCalls >= budgets.maxToolCalls -> BudgetLimit.TOOL_CALLS
      repairs >= budgets.maxRepairs -> BudgetLimit.REPAIRS
      else -> null
    }

  public fun canStartTurn(): BudgetLimit? =
    when {
      wallExceeded() -> BudgetLimit.WALL_DEADLINE
      turns >= budgets.maxTurns -> BudgetLimit.TURNS
      else -> null
    }

  public fun canCallTool(): BudgetLimit? =
    when {
      wallExceeded() -> BudgetLimit.WALL_DEADLINE
      toolCalls >= budgets.maxToolCalls -> BudgetLimit.TOOL_CALLS
      else -> null
    }

  /** Wall time left before [Budgets.wallDeadline], clamped at zero. */
  public fun remainingWall(): Duration =
    (budgets.wallDeadline.inWholeMilliseconds - usage.elapsedMillis).coerceAtLeast(0).milliseconds

  public fun canRepair(): BudgetLimit? =
    when {
      wallExceeded() -> BudgetLimit.WALL_DEADLINE
      repairs >= budgets.maxRepairs -> BudgetLimit.REPAIRS
      else -> null
    }

  public fun recordTurn() {
    turns++
  }

  public fun recordToolCall() {
    toolCalls++
  }

  public fun recordRepair() {
    repairs++
  }

  public fun snapshot(): BudgetSnapshot {
    val remainingTurns = (budgets.maxTurns - turns).coerceAtLeast(0)
    val remainingToolCalls = (budgets.maxToolCalls - toolCalls).coerceAtLeast(0)
    return BudgetSnapshot(remainingTurns, remainingToolCalls, remainingWall())
  }
}
