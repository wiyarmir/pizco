package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.live.AttemptRecord
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.ModelUnderTest
import es.wiyarmir.pizco.examples.dinner.SearchContracts
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** How many times one entry's infrastructure failure is re-executed (M4.4 §1.7). */
const val MAX_INFRASTRUCTURE_RETRIES = 2

/**
 * Runs a campaign's stored plan, entry by entry, strictly one attempt at a time (one Metal context
 * in use at a time; the engines share the GPU).
 *
 * Every entry is in one of three states on disk (spec §4.1): completed entries are skipped, an
 * interrupted one is quarantined and re-executed with its own seed, and a never-started one is
 * executed, with the registry of its own contract (a legacy entry without one runs
 * [LEGACY_SEARCH_CONTRACT]). A completed entry whose final record is an infrastructure failure is
 * retired and re-executed with its own seed, at most [MAX_INFRASTRUCTURE_RETRIES] times (M4.4
 * §1.7); a harness defect is never retried. No execution, retries included, starts at or after the
 * manifest's deadline, nor once [startGuard] names a stop reason (the smoke mode's [SmokeBounds],
 * M4.4 §1.10); one already running finishes, bounded by its own wall budget. Progress is written
 * after every attempt, so a stop at any point leaves the counts on disk.
 *
 * The store is plain synchronous file I/O; every call to it runs on `Dispatchers.IO`. An attempt's
 * events reach its log through a channel drained by one writer on `Dispatchers.IO`, so the attempt
 * itself never blocks on the disk; the writer is not cancelled with the attempt, so a cancelled
 * attempt's log still holds every line it produced.
 */
class CampaignRunner(
  val store: CampaignStore,
  val tasks: Map<String, Scenario>,
  val models: Map<Pair<ModelRole, LlamaMode>, ModelUnderTest>,
  val executor: AttemptExecutor,
  val now: () -> Long,
  val startGuard: () -> StopReason? = { null },
) {

  private val log = RunnerLog(store.root)

  /**
   * Appends this [invocation]'s `start` to `runner.jsonl` before reading the plan, and its `stop`
   * on exit: `complete` at the end of the plan, `deadline` when the deadline stopped it (at the
   * runner's own clock), the [startGuard]'s reason when it stopped it, `error` when an exception
   * leaves (rethrown). Every stop is followed by a rewrite of `progress.json`, so it never reports
   * a stopped invocation as killed. Cancellation writes no stop. An [invocation] already in the log
   * is refused before anything is written.
   */
  suspend fun run(invocation: String = UUID.randomUUID().toString()): Progress {
    io { log.start(invocation, now()) }
    val (reason, stoppedAt) =
      try {
        runPlan()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        try {
          io {
            log.stop(invocation, now(), StopReason.error)
            store.writeProgress()
          }
        } catch (suppressed: Exception) {
          e.addSuppressed(suppressed)
        }
        throw e
      }
    return io {
      log.stop(invocation, stoppedAt, reason)
      store.writeProgress()
      store.progress()
    }
  }

  /** Runs the plan until its end or the deadline; returns why it stopped and when. */
  private suspend fun runPlan(): Pair<StopReason, Long> {
    val manifest = io { store.manifest() }
    val deadline = manifest.deadlineEpochMillis
    val records = models.mapValues { (_, model) -> model.infoProbe().record }
    // The execution ordinal counts every execution of the campaign, interrupted and retired ones
    // included, so a resumed campaign continues the count instead of restarting it. A retirement a
    // stop cut short is not counted twice: its final record is still live.
    var ordinal = io {
      manifest.plan.sumOf { entry ->
        val completed = if (store.stateOf(entry) is EntryState.Completed) 1 else 0
        completed + store.priorInterruptions(entry).size + store.retryIndex(entry) - 1
      }
    }
    val warm = mutableSetOf<ModelRole>()

    for (entry in manifest.plan) {
      while (true) {
        val state = io { store.stateOf(entry) }
        if (state is EntryState.Completed && !retryDue(entry, state)) break
        if (deadline != null) {
          val at = now()
          if (at >= deadline) return StopReason.deadline to at
        }
        // Before any quarantine or retirement, as the deadline is: a blocked retry leaves its
        // infrastructure failure as the final record, so the entry stays unresolved, not unrun.
        io { startGuard() }
          ?.let { reason ->
            return reason to now()
          }
        when (state) {
          is EntryState.Interrupted -> io { store.quarantineInterrupted(entry) }
          is EntryState.Completed -> io { store.retireForRetry(entry) }
          EntryState.NeverStarted -> Unit
        }
        // Read after any quarantine or retirement, so it lists every retained interruption and
        // retry of this entry, including those a previous invocation set aside before it stopped.
        val replaces = io { store.priorInterruptions(entry) + store.priorRetries(entry) }
        val key = entry.model to entry.cell.grammar
        val model = checkNotNull(models[key]) { "no model for $key" }
        val task = checkNotNull(tasks[entry.taskId]) { "no task ${entry.taskId}" }
        val contract =
          checkNotNull(SearchContracts.byId(entry.contractId)) {
            "no search contract ${entry.contractId}"
          }
        val loadCondition = if (warm.add(entry.model)) "cold" else "warm"
        execute(entry, ordinal++, replaces) { onEvent ->
          executor
            .withOnEvent(onEvent)
            .execute(
              task = task,
              model = model,
              variant = entry.cell.tools.variant(),
              attemptIndex = entry.repeat - 1,
              seed = entry.seed,
              modelRecord = checkNotNull(records[key]),
              loadCondition = loadCondition,
              constrainedGeneration = entry.cell.grammar.label,
              contract = contract,
            )
        }
        io { store.writeProgress() }
      }
    }
    return StopReason.complete to now()
  }

  /**
   * An infrastructure failure is re-executed while fewer than [MAX_INFRASTRUCTURE_RETRIES] retries
   * are retained (a retirement a stop cut short is finished); every other final record is kept.
   */
  private suspend fun retryDue(entry: PlanEntry, state: EntryState.Completed): Boolean =
    state.attempt.record.disposition == Disposition.INFRASTRUCTURE_FAILURE &&
      io { store.retryIndex(entry) } <= MAX_INFRASTRUCTURE_RETRIES

  internal suspend fun execute(
    entry: PlanEntry,
    ordinal: Int,
    replaces: List<String>,
    attempt: suspend (onEvent: (String) -> Unit) -> AttemptRecord,
  ) = coroutineScope {
    val handle = io { store.begin(entry, ordinal) }
    val lines = Channel<String>(Channel.UNLIMITED)
    // The writer is deliberately outside this scope's job tree: cancelling the attempt must not
    // cancel it, or the lines still queued (or handed to it as the cancellation lands) are lost.
    // It ends when the channel closes and is drained, and its own failure surfaces from `await`.
    val writer = async(NonCancellable + Dispatchers.IO) { for (line in lines) handle.event(line) }
    try {
      val record =
        try {
          attempt { line -> lines.trySend(line) }
        } finally {
          // Every line the attempt produced is on disk before the record that seals it, and before
          // a cancelled attempt's files are left for quarantine.
          lines.close()
          withContext(NonCancellable) { writer.await() }
        }
      io { handle.complete(record, replaces) }
    } finally {
      // An attempt that did not complete leaves its started record and events on disk: that is
      // what makes it an interrupted entry on the next start. Only the file handle is released.
      withContext(NonCancellable + Dispatchers.IO) { handle.close() }
    }
  }

  private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
}

/**
 * Exit 0 when every plan entry has a final record, 3 when the run stopped at its deadline. A final
 * record is not a resolved entry: `Progress.complete` says whether every entry is resolved.
 */
internal fun campaignExitCode(progress: Progress): Int = if (progress.finishedAt != null) 0 else 3
