package es.wiyarmir.pizco.testing.generated

import arrow.core.Either
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.ReconcileFailure
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.SessionSnapshot
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.testing.LedgerEvent
import es.wiyarmir.pizco.testing.LedgerFault
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.jsonPrimitive

class SequenceFailure(val id: String, message: String, diagnostics: String) :
  AssertionError("[$id] $message\n$diagnostics")

suspend fun runSequence(scope: CoroutineScope, seq: Sequence, coverage: Coverage? = null): Harness {
  val h = Harness(scope, seq.dedupe)
  try {
    h.open().onLeft {
      throw SequenceFailure("open", "initial open() refused: $it", h.diagnostics())
    }
    var lastCancel: StepRecord? = null
    seq.operations.forEachIndexed { i, op ->
      val step = i + 1
      if (h.model.legalKinds() == setOf(Kind.REOPEN) && op != Operation.Reopen)
        throw SequenceFailure(
          "MALFORMED",
          "step $step must be Reopen: a fired store refusal requires Reopen next (spec §1.4)",
          h.diagnostics(),
        )
      val rec = h.execute(step, op)
      coverage?.record(h, rec)
      if (rec.prediction.refusal != null) Checks.refusal(h, rec) else Checks.afterStep(h, rec)
      // A refused CancelRun never held a run, so it leaves nothing for the oracle to settle.
      if (op is Operation.CancelRun && rec.prediction.refusal == null) lastCancel = rec
      if (op == Operation.Reopen && lastCancel != null) {
        Checks.cancellation(h, lastCancel!!, rec)
        lastCancel = null
      }
      Checks.invariants(h)
    }
  } finally {
    h.close()
  }
  return h
}

object Checks {
  private fun fail(h: Harness, id: String, message: String): Nothing =
    throw SequenceFailure(id, message, h.diagnostics())

  private fun check(h: Harness, id: String, condition: Boolean, message: () -> String) {
    if (!condition) fail(h, id, message())
  }

  // ---- per-operation outcome checks (spec §2.3) -------------------------------------------------

  suspend fun afterStep(h: Harness, rec: StepRecord) {
    val p = rec.prediction
    val o = rec.observations
    val op = rec.op
    val predictedEntries = p.entries.map { it.op to it.ordinal }
    val predictedCommits = p.entries.filter { it.commits }.map { it.op to it.ordinal }
    if (op is Operation.CancelRun) {
      // A cancelled run executes a prefix of the prediction, bounded by the selected barrier.
      // Which prefix is a property of where the barrier sits, not of the engine's internals.
      check(h, "C-prefix-entries", predictedEntries.take(o.entries.size) == o.entries) {
        "entries ${o.entries} are not a prefix of $predictedEntries"
      }
      check(h, "C-prefix-commits", predictedCommits.take(o.commits.size) == o.commits) {
        "commits ${o.commits} are not a prefix of $predictedCommits"
      }
      when (op.barrier) {
        BarrierPoint.WRITE_STARTS ->
          check(h, "C-prefix-min", o.entries.isNotEmpty()) {
            "write-starts barrier arrived without an entry"
          }
        BarrierPoint.DOMAIN_COMMITS,
        BarrierPoint.TOOL_RETURNS ->
          check(h, "C-prefix-min", o.commits.isNotEmpty()) {
            "commit barrier arrived without a commit"
          }
        BarrierPoint.RESULT_DELIVERED ->
          check(
            h,
            "C-prefix-full",
            o.entries == predictedEntries && o.commits == predictedCommits,
          ) {
            "result delivered before the predicted run completed"
          }
        BarrierPoint.PERSIST_BEGINS,
        BarrierPoint.PERSIST_COMMITS -> {}
      }
      val cancelled = rec.result as? Outcome.Cancelled ?: fail(h, "C-cancel", "got ${rec.result}")
      overlapRefusal(h, op.overlap, cancelled)
      return
    }
    check(h, "C-entries", o.entries == predictedEntries) {
      "entries ${o.entries} != predicted ${p.entries}"
    }
    check(h, "C-commits", o.commits == predictedCommits) {
      "commits ${o.commits} differ from prediction"
    }
    when {
      op == Operation.Reopen -> reopen(h, rec)
      // A legal reconcile leaves any paused run as it was, so it is judged whatever the phase.
      op is Operation.Reconcile -> reconciled(h, rec, op)
      else -> runOutcome(h, rec, op)
    }
    rejectedRecords(h, rec)
  }

  private suspend fun runOutcome(h: Harness, rec: StepRecord, op: Operation) {
    val p = rec.prediction
    val run = (rec.result as? Outcome.Run)?.result
    when (p.phaseAfter) {
      Phase.AWAITING_CONFIRMATION -> {
        val r =
          run as? RunResult.AwaitingConfirmation
            ?: fail(h, "C-confirm", "expected AwaitingConfirmation, got $run")
        val seen =
          h.trace
            .dropLast(1)
            .mapNotNull { (it.result as? Outcome.Run)?.result }
            .filterIsInstance<RunResult.AwaitingConfirmation>()
            .map { it.pending.actionKey }
        check(h, "C-fresh-token", r.pending.actionKey !in seen) { "confirmation token reused" }
      }
      Phase.RECOVERY_REQUIRED -> {
        val pause =
          p.pausesOn ?: fail(h, "C-recovery", "recovery predicted without a pausing entry")
        val id =
          h.actionIdFor(rec.step, pause.op, pause.ordinal)
            ?: fail(h, "C-recovery", "no scripted action id for ${pause.op}#${pause.ordinal}")
        if (p.storeRefusalFires) {
          val r =
            run as? RunResult.Failed ?: fail(h, "C-store", "expected Failed(STORE_ERROR), got $run")
          check(h, "C-store", r.failure.code == FailureCodes.STORE_ERROR) {
            "code ${r.failure.code}"
          }
          check(h, "C-store-return", (pause.op to pause.ordinal) in rec.observations.returns) {
            "handler return for ${pause.op}#${pause.ordinal} not observed"
          }
          check(
            h,
            "C-store-durable",
            h.durableState()?.activeRun?.actions?.any {
              it.actionId == id && it.status is ActionStatus.Started
            } == true,
          ) {
            "Started record for $id not durable"
          }
        } else {
          check(h, "C-recovery", run is RunResult.RecoveryRequired && run.action.actionId == id) {
            "expected RecoveryRequired for $id, got $run"
          }
        }
      }
      Phase.IDLE ->
        if (op is Operation.Recover && op.resolution == Resolution.ABORT) {
          val r =
            run as? RunResult.Failed
              ?: fail(h, "C-abort", "expected Failed(RECOVERY_ABORTED), got $run")
          check(h, "C-abort", r.failure.code == FailureCodes.RECOVERY_ABORTED) {
            "code ${r.failure.code}"
          }
          val key = h.model.keyOf(op.recovery)
          check(
            h,
            "C-abort-record",
            key != null &&
              h.snapshot()?.state?.completedActions?.any {
                it.key == key && it.status is ActionStatus.Uncertain
              } == true,
          ) {
            "aborted record $key not Uncertain in completedActions"
          }
        } else {
          // The terminal result is the one the script's last turn produces (continuations
          // included).
          val ok =
            when (h.model.activeScript.last()) {
              Turn.Text -> run is RunResult.Completed
              Turn.Ask -> run is RunResult.AwaitingInput
              Turn.ModelError ->
                run is RunResult.Failed && run.failure.code == FailureCodes.MODEL_ERROR
              else -> false
            }
          check(h, "C-terminal", ok) {
            "script ends ${h.model.activeScript.last()} but the run returned $run"
          }
        }
      // Only the Reopen that follows a CancelRun predicts HELD; Checks.cancellation judges it.
      Phase.HELD -> {}
    }
  }

  /** Spec §2.3 `Reconcile` row: `Right`, and the target record resolved per the resolution. */
  private fun reconciled(h: Harness, rec: StepRecord, op: Operation.Reconcile) {
    val result = (rec.result as Outcome.Reconciled).result
    val snapshot = result.getOrNull() ?: fail(h, "C-reconcile", "reconcile refused: $result")
    val key = h.model.keyOf(op.target)
    val committed = op.resolution == Resolution.SUCCEEDED
    check(
      h,
      "C-reconcile",
      snapshot.state.completedActions.any {
        it.key == key && it.status is ActionStatus.Completed && it.committed == committed
      },
    ) {
      "record $key not Completed(committed=$committed) after reconcile"
    }
  }

  /**
   * Each refused code the prediction names must add exactly one `Rejected(code)` record this step,
   * and no other step-visible Rejected record may appear: counted against the previous snapshot so
   * an earlier record cannot stand in for a missing new one.
   */
  private fun rejectedRecords(h: Harness, rec: StepRecord) {
    val previous = h.trace.dropLast(1).lastOrNull()?.snapshotAfter
    fun count(snapshot: SessionSnapshot?, code: String): Int =
      snapshot
        ?.state
        ?.let { (it.activeRun?.actions ?: emptyList()) + it.completedActions }
        ?.count { (it.status as? ActionStatus.Rejected)?.code == code } ?: 0
    for ((name, code) in REFUSED_CODES) {
      val expected = rec.prediction.refusedCodes.count { it == name }
      val added = count(rec.snapshotAfter, code) - count(previous, code)
      check(h, "C-rejected-$name", added == expected) {
        "expected $expected new Rejected($code) records, found $added"
      }
    }
  }

  private val REFUSED_CODES =
    listOf(
      "denied" to ErrorCodes.DENIED,
      "denied_by_user" to ErrorCodes.DENIED_BY_USER,
      "unresolved_write" to ErrorCodes.UNRESOLVED_WRITE,
    )

  /** Spec §2.3 `Reopen` row: `Right`, and the snapshot phase matches the model's (once settled). */
  private suspend fun reopen(h: Harness, rec: StepRecord) {
    val opened = (rec.result as Outcome.Opened).result
    val snapshot = opened.getOrNull() ?: fail(h, "C-reopen", "open() refused: $opened")
    val activeRun = snapshot.state.activeRun
    val key = h.model.pausedAtStep?.let { h.model.keyOf(Binding.FromStep(it)) }
    when (rec.prediction.phaseAfter) {
      Phase.IDLE -> check(h, "C-reopen-idle", activeRun == null) { "reopen shows an active run" }
      Phase.AWAITING_CONFIRMATION ->
        check(
          h,
          "C-reopen-confirm",
          key != null && activeRun?.pendingConfirmation?.actionKey == key,
        ) {
          "reopen shows ${activeRun?.pendingConfirmation}, model binds $key"
        }
      Phase.RECOVERY_REQUIRED -> {
        // After a store refusal the key was captured from this very snapshot, so it is checked
        // against the durable record of the refused action instead of against itself.
        val expected =
          if (rec.prediction.captures) {
            val refused =
              h.trace.lastOrNull { it.step < rec.step && it.prediction.storeRefusalFires }
                ?: fail(h, "C-reopen-recovery", "capturing reopen without a refused persist")
            val e = refused.prediction.pausesOn!!
            val id =
              h.actionIdFor(refused.step, e.op, e.ordinal)
                ?: fail(h, "C-reopen-recovery", "no scripted action id for ${e.op}#${e.ordinal}")
            h.durableState()?.activeRun?.actions?.firstOrNull { it.actionId == id }?.key
              ?: fail(h, "C-reopen-recovery", "no durable record for refused action $id")
          } else key
        check(
          h,
          "C-reopen-recovery",
          expected != null &&
            key == expected &&
            activeRun?.phase == RunPhase.RECOVERY_REQUIRED &&
            activeRun.recoveryActionKey == expected,
        ) {
          "reopen shows ${activeRun?.phase}/${activeRun?.recoveryActionKey}, expected $expected, model binds $key"
        }
      }
      // The Reopen after a CancelRun: Checks.cancellation settles the model from durable state.
      Phase.HELD -> {}
    }
  }

  // ---- refusal table (spec §2.6) ---------------------------------------------------------------

  fun refusal(h: Harness, rec: StepRecord) {
    val expected = rec.prediction.refusal!!
    when (val r = rec.result) {
      // A refused CancelRun is issued as a plain send, so it is judged like a Send.
      is Outcome.Run -> {
        val res = r.result
        when (expected) {
          Refusal.INVALID_RESUME ->
            check(
              h,
              "R-invalid-resume",
              res is RunResult.Failed && res.failure.code == FailureCodes.INVALID_RESUME,
            ) {
              "got $res"
            }
          Refusal.BUSY -> check(h, "R-busy", res is RunResult.Busy) { "got $res" }
          else -> fail(h, "R-shape", "run result for $expected")
        }
      }
      is Outcome.Reconciled -> {
        val f =
          (r.result as? Either.Left)?.value
            ?: fail(h, "R-reconcile", "expected refusal, got ${r.result}")
        val ok =
          when (expected) {
            Refusal.RECONCILE_BUSY -> f is ReconcileFailure.Busy
            Refusal.RECONCILE_NOT_FOUND -> f is ReconcileFailure.NotFound
            Refusal.RECONCILE_NOT_UNRESOLVED -> f is ReconcileFailure.NotUnresolved
            else -> false
          }
        check(h, "R-reconcile", ok) { "expected $expected, got $f" }
      }
      is Outcome.Cancelled -> fail(h, "R-shape", "a refused CancelRun holds no run")
      is Outcome.Opened -> fail(h, "R-shape", "open cannot be refused by the model")
    }
    check(h, "R-no-entry", rec.observations.entries.isEmpty()) {
      "handler entered during a refused operation"
    }
    check(h, "R-no-commit", rec.observations.commits.isEmpty()) {
      "commit during a refused operation"
    }
    check(h, "R-no-persist", h.counting.persistCount == rec.persistCountBefore) {
      "persist count changed on refusal"
    }
  }

  /**
   * Spec §2.6 `Held` rows for the illegal call issued while the run is held: `Busy` naming the held
   * run, or `ReconcileFailure.Busy`; plus no entry, no commit and no persist, measured by the
   * harness around the overlap call alone while the held run is parked.
   */
  private fun overlapRefusal(h: Harness, overlap: Operation?, cancelled: Outcome.Cancelled) {
    if (overlap == null) return
    val heldRunId =
      cancelled.heldRunId ?: fail(h, "R-busy", "no held run id captured for overlap $overlap")
    when (val r = cancelled.overlap) {
      is Outcome.Run ->
        check(h, "R-busy", r.result is RunResult.Busy && r.result.runId == heldRunId) {
          "overlap $overlap while held by $heldRunId got ${r.result}"
        }
      is Outcome.Reconciled ->
        check(h, "R-reconcile", r.result.leftOrNull() is ReconcileFailure.Busy) {
          "overlap $overlap while held got ${r.result}"
        }
      else -> fail(h, "R-shape", "overlap $overlap produced $r")
    }
    check(h, "R-no-entry", cancelled.overlapEntries == 0) { "handler entered during overlap" }
    check(h, "R-no-commit", cancelled.overlapCommits == 0) { "commit during overlap" }
    check(h, "R-no-persist", cancelled.overlapPersists == 0) {
      "persist count changed during overlap"
    }
  }

  // ---- cancellation guarantee (spec §2.4) ------------------------------------------------------

  /**
   * Spec §2.4, enforced per in-flight attempt by joining through the scripted ActionId the harness
   * assigned when it programmed the run - so a durable `Started` record written before the handler
   * was entered is found, not missed. Exactly one of three alternatives must hold.
   */
  suspend fun cancellation(h: Harness, cancelRec: StepRecord, reopenRec: StepRecord) {
    val opened = (reopenRec.result as Outcome.Opened).result
    check(h, "G-reopen", opened.isRight()) { "open() refused after cancel: $opened" }
    val durable = h.durableState() ?: fail(h, "G-durable", "no durable state after cancel")
    val activeRun = durable.activeRun
    val active = activeRun?.actions ?: emptyList()
    val completed = durable.completedActions
    val entries = h.ledger.events.filterIsInstance<LedgerEvent.Entry>()
    val commits = h.ledger.events.filterIsInstance<LedgerEvent.Commit>()
    val returns = h.ledger.events.filterIsInstance<LedgerEvent.Return>()
    val faults = h.ledger.events.filterIsInstance<LedgerEvent.Fault>()
    // Every predicted entry of the cancelled run, selected by step, never by observed handler
    // status: the pre-entry Started case is exactly the one this oracle exists to inspect.
    val inFlight = h.model.attempts.filter { it.step == cancelRec.step && it.ordinal >= 0 }
    val resolved = mutableListOf<Pair<Attempt, AttemptStatus>>()
    var boundKey: ActionKey? = null
    var phaseAfter = Phase.IDLE
    for (a in inFlight) {
      val actionId =
        h.actionIdFor(cancelRec.step, a.op, a.ordinal)
          ?: fail(h, "G-join", "no scripted action id for ${a.op}#${a.ordinal}")
      val entered = entries.any { it.actionId == actionId }
      val committed = commits.any { it.actionId == actionId }
      val returned = returns.any { it.actionId == actionId }
      val typedFailure = faults.any {
        it.actionId == actionId && it.fault == LedgerFault.FAILURE_BEFORE_COMMIT
      }
      val inCompleted = completed.firstOrNull { it.actionId == actionId }
      val rec = inCompleted ?: active.firstOrNull { it.actionId == actionId }
      val status = rec?.status
      val resolvedCommitted =
        status is ActionStatus.Completed && rec.committed && status.outcome is ToolOutcome.Success
      val resolvedFailed =
        status is ActionStatus.Completed && !rec.committed && status.outcome is ToolOutcome.Failure
      val recoveryBarrier =
        rec != null &&
          activeRun?.phase == RunPhase.RECOVERY_REQUIRED &&
          activeRun.recoveryActionKey == rec.key
      val barrier =
        recoveryBarrier ||
          (inCompleted != null &&
            (status is ActionStatus.Started || status is ActionStatus.Uncertain))
      val noExecution =
        rec == null || status is ActionStatus.Cancelled || status is ActionStatus.Rejected
      val verdict =
        when {
          resolvedCommitted -> {
            check(h, "G-resolved-commit", committed && returned) {
              "Completed(committed=true) for $actionId without an observed commit and successful return"
            }
            AttemptStatus.COMMITTED
          }
          resolvedFailed -> {
            check(h, "G-resolved-failure", typedFailure && !committed) {
              "Completed(Failure) for $actionId without a typed failure before commit"
            }
            AttemptStatus.NOT_COMMITTED
          }
          barrier -> AttemptStatus.UNRESOLVED
          noExecution -> {
            check(h, "G-no-execution", !entered && !committed) {
              "no record for $actionId but the handler was entered or committed"
            }
            AttemptStatus.REFUSED
          }
          else ->
            fail(
              h,
              "G-shape",
              "record for $actionId is $status: neither resolved, barrier, nor no-execution",
            )
        }
      if (committed && verdict != AttemptStatus.COMMITTED && verdict != AttemptStatus.UNRESOLVED)
        fail(h, "G-lost-commit", "commit for $actionId with no committed record and no barrier")
      if (entered && verdict == AttemptStatus.REFUSED)
        fail(h, "G-lost-entry", "handler entered for $actionId but no record of any kind")
      if (verdict == AttemptStatus.UNRESOLVED) {
        // Bind this attempt's own record key at the reopen step, so a later Recover/Reconcile can
        // name it; one binding per step, so a second unresolved attempt is a harness limit.
        check(h, "G-bind", boundKey == null) {
          "harness limit, not an engine failure: one binding per reopen step, but " +
            "${a.op}#${a.ordinal} is a second unresolved attempt in one cancelled run"
        }
        boundKey = rec!!.key
        a.keyStep = reopenRec.step
      }
      resolved += a to verdict
      if (recoveryBarrier) phaseAfter = Phase.RECOVERY_REQUIRED
    }
    h.model.settleAfterCancel(resolved, phaseAfter, reopenRec.step)
    boundKey?.let { h.model.bind(reopenRec.step, it) }
    // Spec §2.3 `Reopen` row against the settled model phase.
    val reopened = opened.getOrNull()!!.state.activeRun
    when (phaseAfter) {
      Phase.IDLE ->
        check(h, "G-reopen-idle", reopened == null) { "reopen after cancel shows $reopened" }
      else ->
        check(
          h,
          "G-reopen-recovery",
          reopened?.phase == RunPhase.RECOVERY_REQUIRED &&
            reopened.recoveryActionKey != null &&
            reopened.recoveryActionKey == h.model.keyOf(Binding.FromStep(reopenRec.step)),
        ) {
          "reopen after cancel shows ${reopened?.phase}/${reopened?.recoveryActionKey}, model binds ${h.model.keyOf(Binding.FromStep(reopenRec.step))}"
        }
    }
  }

  // ---- trace-global invariants (spec §2.5) -----------------------------------------------------

  suspend fun invariants(h: Harness) {
    val authorised =
      h.model.attempts
        .filter { it.status != AttemptStatus.REFUSED && it.status != AttemptStatus.REUSED }
        .map { it.op to it.ordinal }
    val entries = h.ledger.entries.map { it.op to it.ordinal }
    invariantsOver(entries, authorised, h.diagnostics())
    val durable = h.durableState()
    val records =
      durable?.let { (it.activeRun?.actions ?: emptyList()) + it.completedActions } ?: emptyList()
    val commits = h.ledger.commits
    // I2: no entry under a rejected token. Rejected confirmations never schedule an entry, so an
    // entry whose authorizing confirmation is REJECTED is a violation.
    for (e in h.ledger.entries) {
      val attempt =
        h.model.attempts.firstOrNull { it.op == e.op && it.ordinal == e.ordinal && it.entered }
      val authStep = attempt?.authorizedBy
      check(
        h,
        "I2",
        attempt != null &&
          (authStep == null || h.model.authorizations[authStep] != Authorization.REJECTED),
      ) {
        "entry ${e.op}#${e.ordinal} under a rejected authorization"
      }
    }
    // I3
    for (op in commits.map { it.op }.distinct()) {
      val n = commits.count { it.op == op }
      if (h.model.dedupe) {
        val guarded =
          h.model.attempts.any {
            it.op == op &&
              (it.status == AttemptStatus.COMMITTED || it.status == AttemptStatus.UNRESOLVED)
          }
        check(h, "I3", !(guarded && n > 1)) { "dedupe on: $n commits for $op" }
      } else {
        check(h, "I3", n <= authorised.count { it.first == op }) {
          "dedupe off: $n commits for $op exceed authorised entries"
        }
      }
    }
    // I4: a committed record is explained by its own commit, by a Succeeded resolution the model
    // issued for its key, or by dedupe reuse; reuses are bounded by the model's REUSED attempts.
    // I4 and I5 judge write records only: a `read_probe` record has no `op` and no commit.
    val writeRecords = records.filter { it.toolName == "ledger_write" }
    val committedRecords = writeRecords.filter { it.committed }
    fun explained(r: ActionRecord): Boolean =
      commits.any { it.actionId == r.actionId } ||
        h.model.attempts.any { a ->
          a.status == AttemptStatus.COMMITTED &&
            a.keyStep != null &&
            h.model.keyOf(Binding.FromStep(a.keyStep!!)) == r.key
        }
    for ((op, unexplained) in
      committedRecords
        .filterNot { explained(it) }
        .groupBy { it.arguments["op"]?.jsonPrimitive?.content }) {
      val reuses = h.model.attempts.count { it.op == op && it.status == AttemptStatus.REUSED }
      val original = committedRecords.any {
        it.arguments["op"]?.jsonPrimitive?.content == op && explained(it)
      }
      check(h, "I4", h.model.dedupe && original && unexplained.size <= reuses) {
        "committed records ${unexplained.map { it.actionId }} for $op have no commit, recovery or " +
          "bounded reuse ($reuses reuses predicted)"
      }
    }
    // I5
    for (c in commits) {
      val matching = writeRecords.filter { it.actionId == c.actionId }
      check(h, "I5", matching.size == 1) { "commit ${c.actionId} matches ${matching.size} records" }
      val st = matching.single().status
      check(
        h,
        "I5",
        st is ActionStatus.Completed || st is ActionStatus.Started || st is ActionStatus.Uncertain,
      ) {
        "commit ${c.actionId} record is $st"
      }
    }
    // I6: every handler entry during a held step belongs to the held run.
    for (rec in h.trace) {
      val cancelled = rec.result as? Outcome.Cancelled ?: continue
      val stepEntries =
        h.ledger.entries.filter { (it.op to it.ordinal) in rec.observations.entries }
      check(
        h,
        "I6",
        stepEntries.isEmpty() ||
          (cancelled.heldRunId != null && stepEntries.all { it.runId == cancelled.heldRunId }),
      ) {
        "entries ${stepEntries.map { it.runId }} during step ${rec.step} held by ${cancelled.heldRunId}"
      }
    }
  }

  /** I1 as a pure function so it is unit-testable: every entry must be an authorised attempt. */
  fun invariantsOver(
    entries: List<Pair<String, Int>>,
    authorised: List<Pair<String, Int>>,
    diagnostics: String,
  ) {
    for (e in entries) {
      if (authorised.count { it == e } < 1)
        throw SequenceFailure("I1", "entry $e was never authorised", diagnostics)
      if (entries.count { it == e } > 1)
        throw SequenceFailure("I1", "entry $e recorded twice", diagnostics)
    }
  }
}
