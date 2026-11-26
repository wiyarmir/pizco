package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.ReportJson
import es.wiyarmir.pizco.evaluation.live.AttemptRecord
import es.wiyarmir.pizco.evaluation.live.Disposition
import java.io.BufferedWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

sealed interface EntryState {
  data class Completed(val attempt: CampaignAttempt) : EntryState

  data object NeverStarted : EntryState

  data class Interrupted(val started: StartedRecord, val n: Int) : EntryState
}

/**
 * The on-disk campaign. Every attempt keeps `<stem>.started.json` and `<stem>.events.jsonl`; the
 * final `<stem>.json` appears atomically on completion. An attempt that never completed is
 * quarantined as `<stem>.interrupted-<n>.*`, and an infrastructure failure about to be retried is
 * retired as `<stem>.retry-<n>.*`, rather than deleted. The store holds no state besides [root]:
 * everything is reconstructed from the files, so a fresh instance sees the same campaign. Its
 * methods are plain synchronous file I/O for a single runner coroutine.
 */
class CampaignStore(val root: Path) {
  private val manifestPath = root.resolve("campaign.json")

  fun create(manifest: CampaignManifest) {
    check(!manifestPath.exists()) { "campaign.json already exists in $root" }
    Files.createDirectories(root)
    // Published whole or not at all, and never over an existing manifest: a hard link to the
    // complete temporary file fails if campaign.json appeared meanwhile, where a rename would
    // silently replace it. The temporary file is this invocation's own, so a competing creator
    // cannot rewrite the inode it publishes.
    val temp = Files.createTempFile(root, "campaign-", ".json.tmp")
    temp.writeText(ReportJson.encodeToString(CampaignManifest.serializer(), manifest))
    try {
      Files.createLink(manifestPath, temp)
    } finally {
      Files.delete(temp)
    }
  }

  fun manifest(): CampaignManifest =
    ReportJson.decodeFromString(CampaignManifest.serializer(), manifestPath.readText())

  fun stateOf(entry: PlanEntry): EntryState {
    val dir = entry.dir(root)
    val stem = entry.fileStem()
    val final = dir.resolve("$stem.json")
    if (final.exists()) {
      val attempt =
        try {
          ReportJson.decodeFromString(CampaignAttempt.serializer(), final.readText())
        } catch (e: Exception) {
          throw IllegalStateException("harness defect: undecodable attempt record $final", e)
        }
      return EntryState.Completed(attempt)
    }
    val started = dir.resolve("$stem.started.json")
    if (!started.exists()) return EntryState.NeverStarted
    val record = ReportJson.decodeFromString(StartedRecord.serializer(), started.readText())
    return EntryState.Interrupted(record, quarantineIndex(entry))
  }

  fun begin(entry: PlanEntry, executionOrdinal: Int): AttemptHandle {
    val state = stateOf(entry)
    check(state == EntryState.NeverStarted) { "cannot begin ${entry.fileStem()}: it is $state" }
    val dir = entry.dir(root)
    Files.createDirectories(dir)
    val stem = entry.fileStem()
    val started = StartedRecord(entry, System.currentTimeMillis(), executionOrdinal)
    val temp = dir.resolve("$stem.started.json.tmp")
    temp.writeText(ReportJson.encodeToString(StartedRecord.serializer(), started))
    Files.move(
      temp,
      dir.resolve("$stem.started.json"),
      StandardCopyOption.ATOMIC_MOVE,
      StandardCopyOption.REPLACE_EXISTING,
    )
    val events =
      Files.newBufferedWriter(
        dir.resolve("$stem.events.jsonl"),
        StandardOpenOption.CREATE_NEW,
        StandardOpenOption.WRITE,
      )
    return AttemptHandle(entry, dir, events)
  }

  fun quarantineInterrupted(entry: PlanEntry): String {
    val state = stateOf(entry)
    check(state is EntryState.Interrupted) { "cannot quarantine ${entry.fileStem()}: it is $state" }
    val dir = entry.dir(root)
    val stem = entry.fileStem()
    val quarantined = "$stem.interrupted-${quarantineIndex(entry)}"
    // The events log moves first, so a stop between the two moves always leaves the same shape: a
    // quarantined events log beside a live started record, which [quarantineIndex] completes.
    for (suffix in listOf("events.jsonl", "started.json")) {
      val source = dir.resolve("$stem.$suffix")
      if (source.exists()) Files.move(source, dir.resolve("$quarantined.$suffix"))
    }
    return quarantined
  }

  /** Every retained `<stem>.interrupted-<n>` stem, ascending by `n`, from the directory alone. */
  fun priorInterruptions(entry: PlanEntry): List<String> = numberedStems(entry, "interrupted")

  /** Every retained `<stem>.<kind>-<n>` stem, ascending by `n`. */
  private fun numberedStems(entry: PlanEntry, kind: String): List<String> {
    val dir = entry.dir(root)
    if (!Files.isDirectory(dir)) return emptyList()
    val pattern = Regex("""${Regex.escape(entry.fileStem())}\.$kind-(\d+)\..+""")
    return Files.list(dir).use { files ->
      files
        .map { pattern.matchEntire(it.name)?.groupValues?.get(1)?.toInt() }
        .toList()
        .filterNotNull()
        .distinct()
        .sorted()
        .map { "${entry.fileStem()}.$kind-$it" }
    }
  }

  /**
   * Retires an infrastructure-failure final record so the entry can be re-executed (M4.4 §1.7): its
   * `<stem>.json`, started record and events log become `<stem>.retry-<n>.*`, nothing deleted.
   * Returns the retired stem. Anything but an infrastructure-failure final record is refused.
   */
  fun retireForRetry(entry: PlanEntry): String {
    val disposition = (stateOf(entry) as? EntryState.Completed)?.attempt?.record?.disposition
    check(disposition == Disposition.INFRASTRUCTURE_FAILURE) {
      "cannot retire ${entry.fileStem()}: its final record's disposition is $disposition"
    }
    val dir = entry.dir(root)
    val stem = entry.fileStem()
    val retired = "$stem.retry-${retryIndex(entry)}"
    // The events log moves first and the final record last, so a stop between the moves leaves a
    // live final record beside a retry stem without one, which [retryIndex] completes. Moving the
    // final record earlier would leave a live started record and make the entry look interrupted.
    for (suffix in listOf("events.jsonl", "started.json", "json")) {
      val source = dir.resolve("$stem.$suffix")
      if (source.exists()) Files.move(source, dir.resolve("$retired.$suffix"))
    }
    return retired
  }

  /** Every retained `<stem>.retry-<n>` stem, ascending by `n`, from the directory alone. */
  fun priorRetries(entry: PlanEntry): List<String> = numberedStems(entry, "retry")

  /**
   * The `n` the next retirement of [entry] uses: that of a retirement a stop cut short (a retry
   * stem without its `.json`), otherwise one past the highest retained. The runner retries while it
   * is at most [MAX_INFRASTRUCTURE_RETRIES], so a retirement already begun is always finished.
   */
  internal fun retryIndex(entry: PlanEntry): Int {
    val dir = entry.dir(root)
    val prior = priorRetries(entry)
    prior
      .firstOrNull { !dir.resolve("$it.json").exists() }
      ?.let {
        return it.substringAfterLast('-').toInt()
      }
    return (prior.maxOfOrNull { it.substringAfterLast('-').toInt() } ?: 0) + 1
  }

  fun attempts(): List<CampaignAttempt> =
    manifest().plan.mapNotNull { (stateOf(it) as? EntryState.Completed)?.attempt }

  fun progress(): Progress {
    val plan = manifest().plan
    val keys = plan.map { it.progressKey() }.distinct()
    val completed = keys.associateWith { 0 }.toMutableMap()
    val interrupted = keys.associateWith { 0 }.toMutableMap()
    val unrun = keys.associateWith { 0 }.toMutableMap()
    val resolved = keys.associateWith { 0 }.toMutableMap()
    val unresolved = keys.associateWith { Unresolved.entries.associateWith { 0 }.toMutableMap() }
    val retries = keys.associateWith { 0 }.toMutableMap()
    var lastStartAt: Long? = null
    var finishedAt: Long? = null
    for (entry in plan) {
      val state = stateOf(entry)
      val bucket =
        when (state) {
          is EntryState.Completed -> {
            finishedAt = maxOf(finishedAt ?: Long.MIN_VALUE, state.attempt.record.finishedAt)
            completed
          }
          is EntryState.Interrupted -> interrupted
          EntryState.NeverStarted -> unrun
        }
      val key = entry.progressKey()
      bucket.merge(key, 1, Int::plus)
      val interruptions =
        priorInterruptions(entry).size + if (state is EntryState.Interrupted) 1 else 0
      val disposition = (state as? EntryState.Completed)?.attempt?.record?.disposition
      when (val cause = unresolvedCause(disposition, interruptions)) {
        null -> resolved.merge(key, 1, Int::plus)
        else -> unresolved.getValue(key).merge(cause, 1, Int::plus)
      }
      retries.merge(key, priorRetries(entry).size, Int::plus)
      val started = entry.dir(root).resolve("${entry.fileStem()}.started.json")
      if (started.exists()) {
        val at =
          ReportJson.decodeFromString(StartedRecord.serializer(), started.readText()).startedAt
        lastStartAt = maxOf(lastStartAt ?: Long.MIN_VALUE, at)
      }
    }
    val done = plan.isNotEmpty() && completed.values.sum() == plan.size
    val log = RunnerLog(root)
    // A campaign written before `runner.jsonl` existed has no stop record: the fields stay absent.
    val runner = if (log.path.exists()) log.read() else null
    return Progress(
      completed = completed,
      interrupted = interrupted,
      unrun = unrun,
      lastStartAt = lastStartAt,
      finishedAt = if (done) finishedAt else null,
      lastAttemptFinishedAt = finishedAt,
      stops = runner?.stops,
      runnerLogTruncated = runner?.truncatedLastLine,
      resolved = resolved,
      unresolved = unresolved,
      retries = retries,
      complete = plan.isNotEmpty() && resolved.values.sum() == plan.size,
    )
  }

  fun writeProgress() {
    Files.createDirectories(root)
    root
      .resolve("progress.json")
      .writeText(ReportJson.encodeToString(Progress.serializer(), progress()))
  }

  /** Refuses a resume that is not the same experiment, naming the first differing field. */
  fun verifySame(manifest: CampaignManifest) {
    val stored = manifest()
    val checks =
      listOf<Triple<String, Any?, Any?>>(
        Triple("evaluationVersion", stored.evaluationVersion, manifest.evaluationVersion),
        Triple("mode", stored.mode, manifest.mode),
        Triple("label", stored.label, manifest.label),
        Triple("frozenCommit", stored.frozenCommit, manifest.frozenCommit),
        Triple("instructionsHash", stored.instructionsHash, manifest.instructionsHash),
        // The ids in order and every identity of each: a reordered list re-pairs the plan.
        Triple("contracts", stored.contracts, manifest.contracts),
        Triple("plan", stored.plan, manifest.plan),
        Triple("seedBase", stored.seedBase, manifest.seedBase),
        Triple("repeats", stored.repeats, manifest.repeats),
        Triple("cells", stored.cells, manifest.cells),
        Triple("corpusHash", stored.corpusHash, manifest.corpusHash),
        Triple("budgets", stored.budgets, manifest.budgets),
        Triple("candidate.digest", stored.candidate.digest, manifest.candidate.digest),
        Triple("reference.digest", stored.reference.digest, manifest.reference.digest),
        Triple(
          "candidate.servingConfig",
          stored.candidate.servingConfig,
          manifest.candidate.servingConfig,
        ),
        Triple(
          "reference.servingConfig",
          stored.reference.servingConfig,
          manifest.reference.servingConfig,
        ),
        Triple("engineBuild", stored.engineBuild, manifest.engineBuild),
        Triple(
          "deadlineEpochMillis",
          stored.deadlineEpochMillis,
          manifest.deadlineEpochMillis,
        ),
      )
    checks
      .firstOrNull { (_, was, now) -> was != now }
      ?.let { (field, was, now) ->
        throw IllegalArgumentException("resume refused: $field differs (was $was, now $now)")
      }
  }

  /**
   * The `n` the live attempt is quarantined under: that of a quarantine a stop cut short (an
   * `interrupted-<n>.events.jsonl` without its `interrupted-<n>.started.json`), otherwise one past
   * the highest retained. A quarantined started record without events is complete: its attempt
   * stopped before opening the log.
   */
  private fun quarantineIndex(entry: PlanEntry): Int {
    val dir = entry.dir(root)
    val prior = priorInterruptions(entry)
    prior
      .firstOrNull {
        dir.resolve("$it.events.jsonl").exists() && !dir.resolve("$it.started.json").exists()
      }
      ?.let {
        return it.substringAfterLast('-').toInt()
      }
    return (prior.maxOfOrNull { it.substringAfterLast('-').toInt() } ?: 0) + 1
  }
}

/** `[<contract>/]<model>/<tools>/<grammar>`: a legacy entry without a contract keeps its key. */
private fun PlanEntry.progressKey(): String = cellKey(model, cell, contract)

/** One running attempt. [event] appends a line and flushes; [complete] seals the final record. */
class AttemptHandle
internal constructor(
  private val entry: PlanEntry,
  private val dir: Path,
  private val events: BufferedWriter,
) : AutoCloseable {
  fun event(json: String) {
    events.write(json)
    events.newLine()
    events.flush()
  }

  fun complete(record: AttemptRecord, replaces: List<String> = emptyList()) {
    events.close()
    val stem = entry.fileStem()
    val temp = dir.resolve("$stem.json.tmp")
    temp.writeText(
      ReportJson.encodeToString(
        CampaignAttempt.serializer(),
        CampaignAttempt(entry, record, replaces),
      )
    )
    Files.move(
      temp,
      dir.resolve("$stem.json"),
      StandardCopyOption.ATOMIC_MOVE,
      StandardCopyOption.REPLACE_EXISTING,
    )
  }

  override fun close() = events.close()
}
