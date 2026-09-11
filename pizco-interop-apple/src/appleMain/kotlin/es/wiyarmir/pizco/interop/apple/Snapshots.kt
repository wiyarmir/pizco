package es.wiyarmir.pizco.interop.apple

/**
 * A write barrier the runtime could not resolve: the action was `Started` or `Uncertain` when its
 * run ended. [status] is core's durable status name (`started`, `uncertain`).
 */
public class UnresolvedAction(
  public val actionId: String,
  public val actionKey: String,
  public val toolName: String,
  public val toolVersion: Int,
  public val argumentsJson: String,
  public val idempotencyKey: String,
  public val status: String,
)

/** The outcome of the most recently archived run. [outcome] is core's `RunOutcome` enum name. */
public class RunSummaryRecord(
  public val runId: String,
  public val outcome: String,
  public val failureCode: String?,
  public val message: String?,
  public val usage: BudgetUsage,
  public val finishedAtEpochMillis: Long,
)

/**
 * The authoritative session state a host can read without subscribing to events.
 *
 * [stateJson] is the whole core `SessionState` in the canonical `PizcoJson` encoding — the escape
 * hatch for anything the flattened fields do not carry, and the value a Swift store round-trips.
 */
public class SessionSnapshot(
  public val sessionId: String,
  public val revision: Long,
  public val modelId: String,
  public val transcriptSize: Int,
  public val cumulativeUsage: BudgetUsage,
  public val pendingConfirmation: PendingConfirmation?,
  public val unresolvedActions: List<UnresolvedAction>,
  public val lastRun: RunSummaryRecord?,
  public val droppedMessages: Int,
  public val stateJson: String,
)
