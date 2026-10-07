package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.testing.LedgerFault

enum class Phase {
  IDLE,
  AWAITING_CONFIRMATION,
  RECOVERY_REQUIRED,
  HELD,
}

enum class Kind {
  SEND,
  APPROVE,
  REJECT,
  RECOVER,
  RECONCILE,
  CANCEL_RUN,
  REOPEN,
}

enum class Authorization {
  PENDING,
  APPROVED,
  REJECTED,
  SUPERSEDED,
}

enum class AttemptStatus {
  IN_FLIGHT,
  COMMITTED,
  NOT_COMMITTED,
  REFUSED,
  UNRESOLVED,
  REUSED,
}

/**
 * One predicted or recorded attempt at executing an `op`. [step] is the step that authorised it.
 */
data class Attempt(
  val op: String,
  val ordinal: Int,
  val step: Int,
  var status: AttemptStatus,
  var refusedCode: String? = null,
  /** The step whose captured key identifies this attempt's record (confirmation or recovery). */
  var keyStep: Int? = null,
  /** Whether a domain commit was observed (or, in a simulation, predicted) for this attempt. */
  var committed: Boolean = false,
  /** For an approved write, the confirmation step whose authorization permitted it. */
  val authorizedBy: Int? = null,
  /**
   * Whether a handler entry was observed (or, in a simulation, predicted). Ordinals count entries
   * only, matching the ledger, whatever status a later settlement gives the attempt.
   */
  var entered: Boolean = false,
)

enum class Refusal {
  INVALID_RESUME,
  BUSY,
  RECONCILE_BUSY,
  RECONCILE_NOT_FOUND,
  RECONCILE_NOT_UNRESOLVED,
}

data class PredictedEntry(val op: String, val ordinal: Int, val commits: Boolean, val fault: Fault)

/**
 * What one Write turn of the active script is predicted to do, keyed by its absolute turn index.
 */
sealed interface TurnOutcome {
  data class Entry(val entry: PredictedEntry) : TurnOutcome

  data object Reused : TurnOutcome

  data class Refused(val code: String) : TurnOutcome

  data object Confirm : TurnOutcome
}

/**
 * What the model expects an operation to do, computed before it runs from the model state and the
 * operation's conditions. [storeRefusalFires] is true when the executed path reaches a successful
 * return of a `StoreRefusal` write. [turnOutcomes] is keyed by absolute index into the active
 * script, so the harness can program exactly the turns from [startIndex] onward and schedule faults
 * for exactly the entries predicted; turns after a pause are absent.
 */
data class Prediction(
  val refusal: Refusal? = null,
  val entries: List<PredictedEntry> = emptyList(),
  val reused: List<String> = emptyList(),
  val refusedCodes: List<String> = emptyList(),
  val phaseAfter: Phase,
  /** The entry (if any) whose ledger fault fires and pauses the run. */
  val pausesOn: PredictedEntry? = null,
  val storeRefusalFires: Boolean = false,
  /** A new confirmation or recovery binding will be captured at this step. */
  val captures: Boolean = false,
  val turnOutcomes: Map<Int, TurnOutcome> = emptyMap(),
  /** First script index the harness must program for this operation (0 for a new run). */
  val startIndex: Int = 0,
  /** Script index the run pauses at, when [phaseAfter] is a paused phase. */
  val pauseIndex: Int? = null,
)

/** Fixture observations the harness collected while one operation ran. */
data class Observations(
  val entries: List<Pair<String, Int>>,
  val commits: List<Pair<String, Int>>,
  val returns: List<Pair<String, Int>>,
  val ledgerFaultsFired: List<Pair<String, Int>>,
  val storeRefusalsFired: Int,
  val persistAcks: Int,
) {
  companion object {
    /**
     * Observations exactly as a prediction expects them; used by the interpreter and unit tests.
     */
    fun of(p: Prediction): Observations =
      Observations(
        entries = p.entries.map { it.op to it.ordinal },
        commits = p.entries.filter { it.commits }.map { it.op to it.ordinal },
        returns =
          p.entries
            .filter { it.fault == Fault.NoFault || it.fault == Fault.StoreRefusal }
            .map { it.op to it.ordinal },
        ledgerFaultsFired =
          p.entries.filter { it.fault is Fault.Ledger }.map { it.op to it.ordinal },
        storeRefusalsFired = if (p.storeRefusalFires) 1 else 0,
        persistAcks = 0,
      )
  }
}

class ReferenceModel(val dedupe: Boolean) {
  var phase: Phase = Phase.IDLE
    private set

  /** Step that produced the current confirmation / recovery binding. */
  var pausedAtStep: Int? = null
    private set

  val attempts: MutableList<Attempt> = mutableListOf()
  val authorizations: MutableMap<Int, Authorization> = mutableMapOf()
  private val keys: MutableMap<Int, ActionKey> = mutableMapOf()

  /** The active run's script and the index of the next turn to run (the cursor). */
  var activeScript: List<Turn> = emptyList()
    private set

  var cursor: Int = 0
    private set

  /** Index of the Write the active run is paused on, when paused. */
  var pausedIndex: Int? = null
    private set

  private var pendingReopen: Boolean = false

  fun bind(step: Int, key: ActionKey) {
    keys[step] = key
  }

  fun keyOf(binding: Binding): ActionKey? =
    when (binding) {
      is Binding.FromStep -> keys[binding.step]
      Binding.Unknown -> null
    }

  fun stepsWithBindings(): Set<Int> = keys.keys

  fun unresolvedSteps(): List<Int> =
    attempts
      .filter { it.status == AttemptStatus.UNRESOLVED && it.keyStep != null }
      .map { it.keyStep!! }

  fun legalKinds(): Set<Kind> =
    when {
      pendingReopen -> setOf(Kind.REOPEN)
      phase == Phase.HELD -> setOf(Kind.REOPEN)
      else -> Kind.entries.toSet()
    }

  fun markHeld() {
    phase = Phase.HELD
  }

  // ---- prediction ---------------------------------------------------------------------------

  fun predict(step: Int, op: Operation): Prediction =
    when {
      phase == Phase.HELD && op is Operation.Reconcile ->
        Prediction(refusal = Refusal.RECONCILE_BUSY, phaseAfter = phase)
      phase == Phase.HELD && op != Operation.Reopen ->
        Prediction(refusal = Refusal.BUSY, phaseAfter = phase)
      else ->
        when (op) {
          is Operation.Send -> predictRun(op.script.turns)
          is Operation.Approve -> predictDecision(op.confirmation, approve = true)
          is Operation.Reject -> predictDecision(op.confirmation, approve = false)
          is Operation.Recover -> predictRecover(op.recovery, op.resolution)
          is Operation.Reconcile -> predictReconcile(op.target)
          is Operation.CancelRun ->
            predictRun(op.script.turns).let {
              if (it.refusal == null) it.copy(phaseAfter = Phase.HELD) else it
            }
          Operation.Reopen ->
            Prediction(
              phaseAfter = if (pendingReopen) Phase.RECOVERY_REQUIRED else phase,
              captures = pendingReopen,
            )
        }
    }

  private fun predictRun(turns: List<Turn>): Prediction {
    if (phase != Phase.IDLE) return Prediction(refusal = Refusal.INVALID_RESUME, phaseAfter = phase)
    return walk(
      turns,
      startIndex = 0,
      simulated = attempts.map { it.copy() }.toMutableList(),
      acc = Acc(),
    )
  }

  /** Accumulates a prediction while walking; carried through continuations. */
  private class Acc {
    val entries = mutableListOf<PredictedEntry>()
    val reused = mutableListOf<String>()
    val refused = mutableListOf<String>()
    val turnOutcomes = mutableMapOf<Int, TurnOutcome>()
  }

  private fun Acc.done(
    phaseAfter: Phase,
    startIndex: Int,
    pauseIndex: Int? = null,
    pausesOn: PredictedEntry? = null,
    storeRefusal: Boolean = false,
    captures: Boolean = false,
  ) =
    Prediction(
      entries = entries.toList(),
      reused = reused.toList(),
      refusedCodes = refused.toList(),
      phaseAfter = phaseAfter,
      pausesOn = pausesOn,
      storeRefusalFires = storeRefusal,
      captures = captures,
      turnOutcomes = turnOutcomes.toMap(),
      startIndex = startIndex,
      pauseIndex = pauseIndex,
    )

  /** Walks [turns] from [startIndex] against [simulated] attempts, which continuations share. */
  private fun walk(
    turns: List<Turn>,
    startIndex: Int,
    simulated: MutableList<Attempt>,
    acc: Acc,
  ): Prediction {
    for (i in startIndex until turns.size) {
      when (val turn = turns[i]) {
        Turn.Text,
        Turn.Ask,
        Turn.ModelError -> return acc.done(Phase.IDLE, startIndex)
        Turn.Read -> {}
        is Turn.Write -> {
          if (turn.policy == Policy.DENY) {
            acc.refused += "denied"
            acc.turnOutcomes[i] = TurnOutcome.Refused("denied")
            continue
          }
          if (turn.policy == Policy.CONFIRM) {
            acc.turnOutcomes[i] = TurnOutcome.Confirm
            return acc.done(
              Phase.AWAITING_CONFIRMATION,
              startIndex,
              pauseIndex = i,
              captures = true,
            )
          }
          val pause = execute(i, turn, simulated, acc)
          if (pause != null) return pause.copy(startIndex = startIndex)
        }
      }
    }
    error("script did not end with a terminal turn")
  }

  /**
   * Simulates executing an allowed or approved Write at script index [i]; a pausing Prediction or
   * null.
   */
  private fun execute(
    i: Int,
    turn: Turn.Write,
    simulated: MutableList<Attempt>,
    acc: Acc,
  ): Prediction? {
    val prior = simulated.filter { it.op == turn.op }
    if (prior.any { it.status == AttemptStatus.UNRESOLVED }) {
      acc.refused += "unresolved_write"
      acc.turnOutcomes[i] = TurnOutcome.Refused("unresolved_write")
      return null
    }
    if (dedupe && prior.any { it.status == AttemptStatus.COMMITTED }) {
      acc.reused += turn.op
      acc.turnOutcomes[i] = TurnOutcome.Reused
      return null
    }
    val ordinal = simulated.count { it.op == turn.op && it.entered }
    val fault = turn.fault
    val commits =
      fault == Fault.NoFault ||
        fault == Fault.StoreRefusal ||
        fault == Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)
    val entry = PredictedEntry(turn.op, ordinal, commits, fault)
    acc.entries += entry
    acc.turnOutcomes[i] = TurnOutcome.Entry(entry)
    val status =
      when (fault) {
        Fault.NoFault -> AttemptStatus.COMMITTED
        Fault.StoreRefusal -> AttemptStatus.UNRESOLVED
        is Fault.Ledger ->
          when (fault.fault) {
            LedgerFault.FAILURE_BEFORE_COMMIT -> AttemptStatus.NOT_COMMITTED
            LedgerFault.THROW_BEFORE_COMMIT,
            LedgerFault.THROW_AFTER_COMMIT -> AttemptStatus.UNRESOLVED
          }
      }
    simulated += Attempt(turn.op, ordinal, -1, status, committed = commits, entered = true)
    return when {
      fault is Fault.Ledger && fault.fault != LedgerFault.FAILURE_BEFORE_COMMIT ->
        acc.done(Phase.RECOVERY_REQUIRED, 0, pauseIndex = i, pausesOn = entry, captures = true)
      fault == Fault.StoreRefusal ->
        acc.done(Phase.RECOVERY_REQUIRED, 0, pauseIndex = i, pausesOn = entry, storeRefusal = true)
      else -> null
    }
  }

  private fun predictDecision(binding: Binding, approve: Boolean): Prediction {
    if (phase != Phase.AWAITING_CONFIRMATION)
      return Prediction(refusal = Refusal.INVALID_RESUME, phaseAfter = phase)
    if (binding !is Binding.FromStep || binding.step != pausedAtStep)
      return Prediction(refusal = Refusal.INVALID_RESUME, phaseAfter = phase)
    val i = pausedIndex!!
    val write = activeScript[i] as Turn.Write
    val simulated = attempts.map { it.copy() }.toMutableList()
    val acc = Acc()
    if (!approve) {
      acc.refused += "denied_by_user"
      acc.turnOutcomes[i] = TurnOutcome.Refused("denied_by_user")
      return walk(activeScript, i + 1, simulated, acc)
    }
    // The approved write executes against the state as it is now, then the remainder continues
    // with that write's simulated effect in place (Confirm(A) then Allow(A) deduplicates).
    val pause = execute(i, write, simulated, acc)
    if (pause != null) return pause.copy(startIndex = i + 1)
    return walk(activeScript, i + 1, simulated, acc)
  }

  private fun predictRecover(binding: Binding, resolution: Resolution): Prediction {
    if (phase != Phase.RECOVERY_REQUIRED)
      return Prediction(refusal = Refusal.INVALID_RESUME, phaseAfter = phase)
    if (binding !is Binding.FromStep || binding.step != pausedAtStep)
      return Prediction(refusal = Refusal.INVALID_RESUME, phaseAfter = phase)
    if (resolution == Resolution.ABORT) return Prediction(phaseAfter = Phase.IDLE)
    // Apply the resolution to the simulated copy before walking the remainder, so a later Write
    // of the same op in this run sees Committed/NotCommitted, not Unresolved.
    val simulated = attempts.map { it.copy() }.toMutableList()
    simulated
      .single { it.status == AttemptStatus.UNRESOLVED && it.keyStep == pausedAtStep }
      .status =
      if (resolution == Resolution.SUCCEEDED) AttemptStatus.COMMITTED
      else AttemptStatus.NOT_COMMITTED
    val i =
      pausedIndex
        ?: throw IllegalStateException(
          "Recover on a cancel-settled barrier is not supported by the reference model; " +
            "see roadmap 4.1 follow-ups"
        )
    return walk(activeScript, i + 1, simulated, Acc())
  }

  private fun predictReconcile(target: Binding): Prediction {
    if (target !is Binding.FromStep)
      return Prediction(refusal = Refusal.RECONCILE_NOT_FOUND, phaseAfter = phase)
    val unresolvedInCompleted =
      attempts.any { it.status == AttemptStatus.UNRESOLVED && it.keyStep == target.step } &&
        target.step != pausedAtStep
    if (unresolvedInCompleted) return Prediction(phaseAfter = phase)
    if (keys[target.step] == null)
      return Prediction(refusal = Refusal.RECONCILE_NOT_FOUND, phaseAfter = phase)
    return Prediction(refusal = Refusal.RECONCILE_NOT_UNRESOLVED, phaseAfter = phase)
  }

  /**
   * The ledger-consistent resolutions for the attempt bound at [step] (spec: no false resolutions).
   */
  fun truthfulResolutions(step: Int): List<Resolution> {
    val attempt =
      attempts.firstOrNull { it.status == AttemptStatus.UNRESOLVED && it.keyStep == step }
        ?: return listOf(Resolution.ABORT)
    return if (attempt.committed) listOf(Resolution.SUCCEEDED, Resolution.ABORT)
    else listOf(Resolution.DID_NOT_HAPPEN, Resolution.ABORT)
  }

  // ---- advancing ----------------------------------------------------------------------------

  fun advance(step: Int, op: Operation, p: Prediction, obs: Observations) {
    if (p.refusal != null) return
    when (op) {
      is Operation.Send -> {
        activeScript = op.script.turns
        record(step, p, obs)
        settle(step, p)
      }
      is Operation.CancelRun -> {
        activeScript = op.script.turns
        // Every predicted attempt of a cancelled run stays IN_FLIGHT, whatever the fixtures saw:
        // a Started record can be durable before the handler is entered, and only the
        // cancellation oracle (Checks.cancellation) may settle these from durable evidence.
        record(step, p, obs, cancelled = true)
        phase = Phase.HELD
      }
      is Operation.Approve -> {
        authorizations[pausedAtStep!!] = Authorization.APPROVED
        record(step, p, obs, authorizedBy = pausedAtStep)
        settle(step, p)
      }
      is Operation.Reject -> {
        authorizations[pausedAtStep!!] = Authorization.REJECTED
        record(step, p, obs)
        settle(step, p)
      }
      is Operation.Recover -> {
        val attempt = attempts.single {
          it.keyStep == pausedAtStep && it.status == AttemptStatus.UNRESOLVED
        }
        when (op.resolution) {
          Resolution.SUCCEEDED -> attempt.status = AttemptStatus.COMMITTED
          Resolution.DID_NOT_HAPPEN -> attempt.status = AttemptStatus.NOT_COMMITTED
          Resolution.ABORT -> {}
        }
        if (op.resolution == Resolution.ABORT) {
          phase = Phase.IDLE
          pausedAtStep = null
          pausedIndex = null
          cursor = activeScript.size
        } else {
          record(step, p, obs)
          settle(step, p)
        }
      }
      is Operation.Reconcile -> {
        val target = op.target as Binding.FromStep
        val attempt = attempts.single {
          it.keyStep == target.step && it.status == AttemptStatus.UNRESOLVED
        }
        attempt.status =
          if (op.resolution == Resolution.SUCCEEDED) AttemptStatus.COMMITTED
          else AttemptStatus.NOT_COMMITTED
      }
      Operation.Reopen -> {
        if (pendingReopen) {
          // Retarget the exact pending attempt (the one keyed to the refused run's step) to this
          // reopen step, which is where the harness binds the recovery key it read from the
          // reopened snapshot. pausedIndex is untouched, so predictRecover continues the script.
          val pending = attempts.single {
            it.status == AttemptStatus.UNRESOLVED && it.keyStep == pausedAtStep
          }
          pending.keyStep = step
          pausedAtStep = step
          pendingReopen = false
        }
        // A held run is settled by Checks.cancellation via settleAfterCancel, not here.
      }
    }
  }

  /** Moves phase, cursor and bindings according to the prediction's pause, or to idle. */
  private fun settle(step: Int, p: Prediction) {
    if (p.phaseAfter == Phase.IDLE || p.pauseIndex == null) {
      if (phase == Phase.AWAITING_CONFIRMATION)
        authorizations.getOrPut(pausedAtStep!!) { Authorization.SUPERSEDED }
      phase = Phase.IDLE
      pausedAtStep = null
      pausedIndex = null
      cursor = activeScript.size
      if (p.storeRefusalFires) pendingReopen = true
      return
    }
    pausedIndex = p.pauseIndex
    cursor = p.pauseIndex + 1
    pausedAtStep = step
    phase = p.phaseAfter
    if (p.phaseAfter == Phase.AWAITING_CONFIRMATION) authorizations[step] = Authorization.PENDING
    if (p.phaseAfter == Phase.RECOVERY_REQUIRED)
      attempts.last { it.op == p.pausesOn!!.op }.keyStep = step
    // A fired store refusal leaves the run durably paused in recovery with no key in hand yet:
    // phase, pausedAtStep, pausedIndex and the attempt's keyStep are all retained; only Reopen
    // is legal next, and it rebinds the pending attempt to the key the reopened snapshot shows.
    if (p.storeRefusalFires) pendingReopen = true
  }

  /**
   * Records attempts from the prediction, corrected by what the fixtures observed. [authorizedBy]
   * is the confirmation step for an approved write, so I2 can look its authorization up.
   */
  private fun record(
    step: Int,
    p: Prediction,
    obs: Observations,
    authorizedBy: Int? = null,
    cancelled: Boolean = false,
  ) {
    // Only the approved write's own entry carries [authorizedBy]; record runs before settle, so
    // pausedIndex is still the confirmation's index. A reused or refused approved write has none.
    val approved = pausedIndex?.let { (p.turnOutcomes[it] as? TurnOutcome.Entry)?.entry }
    p.entries.forEach { e ->
      val entered = (e.op to e.ordinal) in obs.entries
      val committed = (e.op to e.ordinal) in obs.commits
      val faulted = (e.op to e.ordinal) in obs.ledgerFaultsFired
      val status =
        when {
          cancelled -> AttemptStatus.IN_FLIGHT
          !entered -> AttemptStatus.REFUSED
          e.fault == Fault.StoreRefusal && obs.storeRefusalsFired > 0 -> AttemptStatus.UNRESOLVED
          e.fault is Fault.Ledger &&
            faulted &&
            e.fault.fault == LedgerFault.FAILURE_BEFORE_COMMIT -> AttemptStatus.NOT_COMMITTED
          e.fault is Fault.Ledger && faulted -> AttemptStatus.UNRESOLVED
          committed && (e.op to e.ordinal) in obs.returns -> AttemptStatus.COMMITTED
          else -> AttemptStatus.IN_FLIGHT
        }
      attempts +=
        Attempt(
          e.op,
          e.ordinal,
          step,
          status,
          committed = committed,
          entered = entered,
          authorizedBy = if (e == approved) authorizedBy else null,
        )
    }
    for (op in p.reused) attempts += Attempt(op, -1, step, AttemptStatus.REUSED)
    for (code in p.refusedCodes) attempts +=
      Attempt("?", -1, step, AttemptStatus.REFUSED, refusedCode = code)
  }

  /**
   * Called by the cancellation check after reopen, with the durable verdict per in-flight attempt.
   * The caller binds each UNRESOLVED attempt's record key and sets that attempt's `keyStep` itself.
   */
  fun settleAfterCancel(
    resolved: List<Pair<Attempt, AttemptStatus>>,
    phaseAfter: Phase,
    step: Int,
  ) {
    for ((attempt, status) in resolved) attempt.status = status
    phase = phaseAfter
    pausedAtStep = if (phaseAfter == Phase.RECOVERY_REQUIRED) step else null
    pausedIndex = null
    cursor = activeScript.size
  }
}
