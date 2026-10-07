package es.wiyarmir.pizco.testing.generated

import arrow.core.Either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.IdGenerator
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.model.ModelIdentity
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.policy.ExecutionPolicy
import es.wiyarmir.pizco.policy.PolicyContext
import es.wiyarmir.pizco.policy.PolicyDecision
import es.wiyarmir.pizco.policy.ValidatedAction
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.ReconcileFailure
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.runtime.SessionSnapshot
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.testing.Barrier
import es.wiyarmir.pizco.testing.BarrierSink
import es.wiyarmir.pizco.testing.BarrierStore
import es.wiyarmir.pizco.testing.CountingStore
import es.wiyarmir.pizco.testing.ECHO_SCHEMA
import es.wiyarmir.pizco.testing.EchoInput
import es.wiyarmir.pizco.testing.EchoOutput
import es.wiyarmir.pizco.testing.LedgerEvent
import es.wiyarmir.pizco.testing.LedgerTool
import es.wiyarmir.pizco.testing.RecordingTool
import es.wiyarmir.pizco.testing.echoArgs
import es.wiyarmir.pizco.testing.ledgerArgs
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val WATCHDOG_SECONDS: Int = 10

sealed interface Outcome {
  data class Run(val result: RunResult) : Outcome

  data class Reconciled(val result: Either<ReconcileFailure, SessionSnapshot>) : Outcome

  data class Opened(val result: Either<StoreFailure, SessionSnapshot>) : Outcome

  /**
   * The overlap deltas are taken around the overlap call alone, while the held run is parked at its
   * barrier, so they are attributable to the overlap (spec §2.6 "plus" clauses).
   */
  data class Cancelled(
    val heldRunId: RunId?,
    val overlap: Outcome?,
    val overlapEntries: Int = 0,
    val overlapCommits: Int = 0,
    val overlapPersists: Int = 0,
  ) : Outcome
}

data class StepRecord(
  val step: Int,
  val op: Operation,
  val prediction: Prediction,
  val result: Outcome,
  val observations: Observations,
  val snapshotAfter: SessionSnapshot?,
  /** Durable persist count before the operation ran, for the no-effect refusal check. */
  val persistCountBefore: Int,
)

/** Adapter whose programme the harness replaces before every run. */
private class ProgrammableAdapter : ModelAdapter {
  override val identity = ModelIdentity("generated")
  override val capabilities = ModelCapabilities(structuredActions = true, streaming = true)
  private var queue: ArrayDeque<ModelResponse?> = ArrayDeque()

  val remaining: Int
    get() = queue.size

  fun program(responses: List<ModelResponse?>) {
    queue = ArrayDeque(responses)
  }

  override fun generate(request: ModelRequest): Flow<ModelEvent> = flow {
    if (queue.isEmpty()) {
      emit(ModelEvent.Failed(ModelFailure("script_exhausted", "no programmed turn")))
      return@flow
    }
    val next = queue.removeFirst()
    if (next == null) emit(ModelEvent.Failed(ModelFailure("model_error", "scripted model error")))
    else emit(ModelEvent.Complete(next))
  }
}

/** Decides per action id; a repeated RequireConfirmation on resume is treated as allow by core. */
private class GeneratedPolicy : ExecutionPolicy {
  val decisions = HashMap<ActionId, PolicyDecision>()

  override suspend fun decide(action: ValidatedAction, context: PolicyContext): PolicyDecision =
    decisions[action.actionId] ?: PolicyDecision.Allow
}

class Harness(private val scope: CoroutineScope, dedupe: Boolean) {
  val model = ReferenceModel(dedupe)
  val ledger = LedgerTool()
  private val readProbe =
    RecordingTool(
      name = "read_probe",
      inputSerializer = EchoInput.serializer(),
      outputSerializer = EchoOutput.serializer(),
      inputSchema = ECHO_SCHEMA,
    ) { i, _ ->
      EchoOutput(i.text)
    }
  private val memory = InMemorySessionStore()
  val counting = CountingStore(memory)
  private val barrierStore = BarrierStore(counting)
  private val sink = BarrierSink()
  private val adapter = ProgrammableAdapter()
  private val policy = GeneratedPolicy()
  private val sessionId = SessionId("generated")
  private var ids = 0
  private var callIds = 0
  private val config =
    SessionConfig(
      adapter = adapter,
      tools =
        ToolRegistry.build {
          add(ledger)
          add(readProbe)
        },
      instructions = "generated sequence",
      policy = policy,
      store = barrierStore,
      deduplicateWrites = dedupe,
      idGenerator = IdGenerator { "id-${ids++}" },
      timeSource =
        requireNotNull(scope.coroutineContext[TestCoroutineScheduler]) {
            "Harness runs inside runTest"
          }
          .timeSource,
      epochClock = EpochClock { 1_700_000_000_000L },
    )
  private var session = Session(sessionId, config)
  private val _trace = mutableListOf<StepRecord>()
  private var armed: Barrier? = null
  private var job: Job? = null

  /** Next `call-<n>` the harness would mint, the barrier armed now, and unplayed adapter turns. */
  internal val nextCallId: Int
    get() = callIds

  internal val isArmed: Boolean
    get() = armed != null

  internal val programmedTurnsLeft: Int
    get() = adapter.remaining

  /** Fault helpers waiting on a handler barrier; cancelled by [close] if never reached. */
  private val helpers = mutableListOf<Job>()

  /** Scripted action id per (step, op, ordinal) for every predicted entry; the §2.4 join key. */
  private val actionIds = HashMap<Triple<Int, String, Int>, ActionId>()

  /** Ledger fault slots (op, ordinal) scheduled per step; a cancel unschedules unfired ones. */
  private val scheduledFaults = HashMap<Int, MutableList<Pair<String, Int>>>()

  /** The held run's id as the fixture saw it at the barrier itself (persisted state or event). */
  private var observedHeldRunId: RunId? = null

  /** The action id the harness scripted for the Confirm write paused at [step]. */
  private val confirmActionIds = HashMap<Int, ActionId>()

  val trace: List<StepRecord>
    get() = _trace

  fun actionIdFor(step: Int, op: String, ordinal: Int): ActionId? =
    actionIds[Triple(step, op, ordinal)]

  fun snapshot(): SessionSnapshot? = session.snapshots.value

  /**
   * Opens the current session without recording a step: the spec §2.6 refusal baseline is taken
   * after a preceding `open()`, so the session's creating write is not charged to step 1.
   */
  suspend fun open(): Either<StoreFailure, SessionSnapshot> = session.open()

  suspend fun durableState(): SessionState? = counting.durable(sessionId)?.value

  suspend fun execute(step: Int, op: Operation): StepRecord {
    val prediction = model.predict(step, op)
    val eventsBefore = ledger.events.size
    val refusalsBefore = counting.refusals.size
    val acksBefore = counting.persistCount
    val result =
      when (op) {
        is Operation.Send -> Outcome.Run(runScript(step, op.script, prediction))
        is Operation.Approve ->
          Outcome.Run(decide(step, op.confirmation, prediction, approve = true))
        is Operation.Reject ->
          Outcome.Run(decide(step, op.confirmation, prediction, approve = false))
        is Operation.Recover -> Outcome.Run(recover(step, op.recovery, op.resolution, prediction))
        is Operation.Reconcile -> Outcome.Reconciled(reconcile(op.target, op.resolution))
        is Operation.CancelRun -> cancelRun(step, op, prediction)
        Operation.Reopen -> Outcome.Opened(reopen())
      }
    val obs = observe(eventsBefore, refusalsBefore, acksBefore)
    capture(step, prediction, result)
    val record = StepRecord(step, op, prediction, result, obs, snapshot(), acksBefore)
    _trace += record
    model.advance(step, op, prediction, obs)
    return record
  }

  // ---- programming a run --------------------------------------------------------------------

  /**
   * Programs the adapter with the script turns from [prediction].startIndex onward, scheduling a
   * fault only for turns the prediction says will enter the handler, and recording the scripted
   * action id of every predicted entry under (step, op, ordinal). [turns] is the full script; the
   * prediction's turnOutcomes are keyed by absolute index into it.
   */
  private fun program(step: Int, turns: List<Turn>, prediction: Prediction) {
    val responses = ArrayList<ModelResponse?>()
    // Nothing after a pausing turn is programmed now; the continuation programs it later. An
    // approved write that itself pauses has pauseIndex < startIndex, so nothing is programmed.
    val end = minOf(turns.size, prediction.pauseIndex?.plus(1) ?: turns.size)
    for (i in prediction.startIndex until end) {
      responses +=
        when (val turn = turns[i]) {
          Turn.Text -> ModelResponse("done", finishReason = FinishReason.STOP)
          Turn.Ask -> ModelResponse("which?", finishReason = FinishReason.ASK_USER)
          Turn.ModelError -> null
          Turn.Read -> call("read_probe", echoArgs("r"))
          is Turn.Write -> {
            val id = ActionId("call-${callIds++}")
            policy.decisions[id] =
              when (turn.policy) {
                Policy.ALLOW -> PolicyDecision.Allow
                Policy.DENY -> PolicyDecision.Deny("generated deny")
                Policy.CONFIRM -> PolicyDecision.RequireConfirmation("confirm ${turn.op}?")
              }
            when (val outcome = prediction.turnOutcomes[i]) {
              is TurnOutcome.Entry -> {
                actionIds[Triple(step, outcome.entry.op, outcome.entry.ordinal)] = id
                scheduleFault(step, turn, outcome.entry)
              }
              TurnOutcome.Confirm -> confirmActionIds[step] = id
              is TurnOutcome.Refused,
              TurnOutcome.Reused,
              null -> {}
            }
            ModelResponse(
              text = "",
              actions =
                listOf(ActionRequest(id, "ledger_write", ledgerArgs(turn.op, step * 100 + i))),
              finishReason = FinishReason.TOOL_CALLS,
            )
          }
        }
    }
    adapter.program(responses)
  }

  private fun scheduleFault(step: Int, turn: Turn.Write, entry: PredictedEntry) {
    when (val f = turn.fault) {
      Fault.NoFault -> {}
      is Fault.Ledger -> {
        ledger.schedule(entry.op, entry.ordinal, f.fault)
        scheduledFaults.getOrPut(step) { mutableListOf() } += entry.op to entry.ordinal
      }
      Fault.StoreRefusal -> {
        // Hold the handler at its return until the refusal is installed, then release it, so the
        // engine's post-return persist cannot race ahead of the refusal (spec §1.4).
        val returnBarrier = ledger.beforeReturn(entry.op, entry.ordinal)
        helpers += scope.launch {
          returnBarrier.arrived.await()
          counting.refuseNext("store-${entry.op}-${entry.ordinal}")
          returnBarrier.release()
        }
      }
    }
  }

  private fun call(tool: String, args: JsonObject): ModelResponse =
    ModelResponse(
      text = "",
      actions = listOf(ActionRequest(ActionId("call-${callIds++}"), tool, args)),
      finishReason = FinishReason.TOOL_CALLS,
    )

  private suspend fun runScript(step: Int, script: Script, prediction: Prediction): RunResult {
    if (prediction.refusal == null) program(step, script.turns, prediction)
    return session.send("step $step")
  }

  private suspend fun decide(
    step: Int,
    binding: Binding,
    prediction: Prediction,
    approve: Boolean,
  ): RunResult {
    val key = model.keyOf(binding) ?: ActionKey("none")
    if (prediction.refusal == null) {
      val pausedStep = (binding as Binding.FromStep).step
      val pausedIndex = model.pausedIndex!!
      if (approve) {
        // The approved write is already recorded in the run under the id scripted at the pause;
        // the prediction's outcome for its own index says whether it enters the handler.
        val approvedId = confirmActionIds.remove(pausedStep)
        when (val outcome = prediction.turnOutcomes[pausedIndex]) {
          is TurnOutcome.Entry -> {
            if (approvedId != null)
              actionIds[Triple(step, outcome.entry.op, outcome.entry.ordinal)] = approvedId
            scheduleFault(step, model.activeScript[pausedIndex] as Turn.Write, outcome.entry)
          }
          else -> {}
        }
      }
      program(step, model.activeScript, prediction)
    }
    val decision =
      if (approve) ConfirmationDecision.Approve(key) else ConfirmationDecision.Reject(key)
    return session.resume(decision)
  }

  private suspend fun recover(
    step: Int,
    binding: Binding,
    resolution: Resolution,
    prediction: Prediction,
  ): RunResult {
    val key = model.keyOf(binding) ?: ActionKey("none")
    val r =
      when (resolution) {
        Resolution.SUCCEEDED -> RecoveryResolution.Succeeded(JsonPrimitive("verified"))
        Resolution.DID_NOT_HAPPEN -> RecoveryResolution.DidNotHappen("verified absent")
        Resolution.ABORT -> RecoveryResolution.Abort
      }
    if (prediction.refusal == null && resolution != Resolution.ABORT)
      program(step, model.activeScript, prediction)
    return session.recover(key, r)
  }

  private suspend fun reconcile(
    binding: Binding,
    resolution: Resolution,
  ): Either<ReconcileFailure, SessionSnapshot> {
    val key = model.keyOf(binding) ?: ActionKey("unknown")
    val r =
      if (resolution == Resolution.SUCCEEDED)
        RecoveryResolution.Succeeded(JsonPrimitive("verified"))
      else RecoveryResolution.DidNotHappen("verified absent")
    return session.reconcile(key, r)
  }

  private suspend fun reopen(): Either<StoreFailure, SessionSnapshot> {
    session = Session(sessionId, config)
    return session.open()
  }

  private suspend fun cancelRun(
    step: Int,
    op: Operation.CancelRun,
    prediction: Prediction,
  ): Outcome {
    // A refused run (not idle) reaches no barrier: issue it as a plain send, arm nothing.
    if (prediction.refusal != null) return Outcome.Run(session.send("step $step"))
    program(step, op.script.turns, prediction)
    val first = prediction.entries.firstOrNull()
    val barrier: Barrier =
      when (op.barrier) {
        BarrierPoint.WRITE_STARTS -> ledger.onEntry(first!!.op, first.ordinal)
        BarrierPoint.DOMAIN_COMMITS -> ledger.afterCommit(first!!.op, first.ordinal)
        BarrierPoint.TOOL_RETURNS -> ledger.beforeReturn(first!!.op, first.ordinal)
        BarrierPoint.PERSIST_BEGINS ->
          barrierStore.beforePersist(observingRunId(startedPredicate(step, first)))
        BarrierPoint.PERSIST_COMMITS ->
          barrierStore.afterPersist(observingRunId(startedPredicate(step, first)))
        BarrierPoint.RESULT_DELIVERED ->
          sink.beforeEvent { e ->
            (e is RunEvent.RunFinished).also { if (it) observedHeldRunId = e.runId }
          }
      }
    observedHeldRunId = null
    armed = barrier
    val child = scope.launch { session.send("step $step", events = sink) }
    job = child
    var heldRunId: RunId? = null
    var overlap: Outcome? = null
    var overlapEntries = 0
    var overlapCommits = 0
    var overlapPersists = 0
    try {
      withTimeoutOrNull(WATCHDOG_SECONDS.seconds) { barrier.arrived.await() }
        ?: throw AssertionError(
          "barrier ${op.barrier} did not arrive within ${WATCHDOG_SECONDS}s\n" +
            "prediction: $prediction\n${diagnostics()}"
        )
      heldRunId = heldRunIdAt(op.barrier, first)
      model.markHeld()
      val entriesBefore = ledger.entries.size
      val commitsBefore = ledger.commits.size
      val persistsBefore = counting.persistCount
      overlap =
        op.overlap?.let { o ->
          when (o) {
            is Operation.Send -> Outcome.Run(session.send("overlap"))
            is Operation.Approve ->
              Outcome.Run(
                session.resume(
                  ConfirmationDecision.Approve(model.keyOf(o.confirmation) ?: ActionKey("none"))
                )
              )
            is Operation.Reject ->
              Outcome.Run(
                session.resume(
                  ConfirmationDecision.Reject(model.keyOf(o.confirmation) ?: ActionKey("none"))
                )
              )
            is Operation.Recover ->
              Outcome.Run(
                session.recover(
                  model.keyOf(o.recovery) ?: ActionKey("none"),
                  RecoveryResolution.Abort,
                )
              )
            is Operation.Reconcile ->
              Outcome.Reconciled(
                session.reconcile(
                  model.keyOf(o.target) ?: ActionKey("unknown"),
                  RecoveryResolution.DidNotHappen("x"),
                )
              )
            else -> null
          }
        }
      overlapEntries = ledger.entries.size - entriesBefore
      overlapCommits = ledger.commits.size - commitsBefore
      overlapPersists = counting.persistCount - persistsBefore
    } finally {
      // Cancel, release, await termination (spec §1.1), on every path including a failure.
      child.cancel()
      barrier.release()
      armed = null
      withTimeout(WATCHDOG_SECONDS.seconds) { child.join() }
      job = null
      // A slot for an attempt the cancelled run never reached would fire on a later attempt that
      // reuses its (op, ordinal); unschedule every one that did not fire.
      scheduledFaults.remove(step)?.forEach { (o, ord) -> ledger.unschedule(o, ord) }
    }
    return Outcome.Cancelled(heldRunId, overlap, overlapEntries, overlapCommits, overlapPersists)
  }

  /** Wraps a persist predicate so the held run's id is read from the state being persisted. */
  private fun observingRunId(predicate: (SessionState) -> Boolean): (SessionState) -> Boolean =
    { s ->
      predicate(s).also { if (it) observedHeldRunId = s.activeRun?.runId }
    }

  /**
   * The held run's id from the fixture observation at [barrier]: the persisted state, the targeted
   * ledger entry, or the `RunFinished` event. The published snapshot lags the first persist, so it
   * is only a cross-check: `activeRun` while the run is live; at RESULT_DELIVERED a run that ended
   * paused is still `activeRun`, and one that terminated is archived as `lastRun`.
   */
  private fun heldRunIdAt(barrier: BarrierPoint, first: PredictedEntry?): RunId {
    val observed =
      when (barrier) {
        BarrierPoint.WRITE_STARTS,
        BarrierPoint.DOMAIN_COMMITS,
        BarrierPoint.TOOL_RETURNS ->
          ledger.entries.lastOrNull { it.op == first!!.op && it.ordinal == first.ordinal }?.runId
        BarrierPoint.PERSIST_BEGINS,
        BarrierPoint.PERSIST_COMMITS,
        BarrierPoint.RESULT_DELIVERED -> observedHeldRunId
      } ?: throw AssertionError("no held run id observed at $barrier\n${diagnostics()}")
    val state = session.snapshots.value?.state
    val published =
      if (barrier == BarrierPoint.RESULT_DELIVERED)
        state?.let { it.activeRun?.runId ?: it.lastRun?.runId }
      else state?.activeRun?.runId
    if (published != null && published != observed)
      throw AssertionError(
        "held run id observed at $barrier is $observed but the snapshot shows $published\n" +
          diagnostics()
      )
    return observed
  }

  private fun startedPredicate(step: Int, first: PredictedEntry?): (SessionState) -> Boolean {
    if (first == null) return { _ -> true }
    val id =
      checkNotNull(actionIdFor(step, first.op, first.ordinal)) {
        "no scripted action id for step $step op ${first.op} ordinal ${first.ordinal}"
      }
    return { s ->
      s.activeRun?.actions?.any { it.actionId == id && it.status is ActionStatus.Started } == true
    }
  }

  // ---- observations and bindings --------------------------------------------------------------

  private fun observe(eventsBefore: Int, refusalsBefore: Int, acksBefore: Int): Observations {
    val events = ledger.events.drop(eventsBefore)
    return Observations(
      entries = events.filterIsInstance<LedgerEvent.Entry>().map { it.op to it.ordinal },
      commits = events.filterIsInstance<LedgerEvent.Commit>().map { it.op to it.ordinal },
      returns = events.filterIsInstance<LedgerEvent.Return>().map { it.op to it.ordinal },
      ledgerFaultsFired = events.filterIsInstance<LedgerEvent.Fault>().map { it.op to it.ordinal },
      storeRefusalsFired = counting.refusals.size - refusalsBefore,
      persistAcks = counting.persistCount - acksBefore,
    )
  }

  /** Binds an opaque key from a public result only when the model predicted a capture. */
  private fun capture(step: Int, prediction: Prediction, result: Outcome) {
    if (!prediction.captures) return
    when (result) {
      is Outcome.Run ->
        when (val r = result.result) {
          is RunResult.AwaitingConfirmation -> model.bind(step, r.pending.actionKey)
          is RunResult.RecoveryRequired -> model.bind(step, r.action.key)
          else -> {}
        }
      is Outcome.Opened ->
        result.result.getOrNull()?.state?.activeRun?.recoveryActionKey?.let { model.bind(step, it) }
      else -> {}
    }
  }

  suspend fun close() {
    armed?.release()
    armed = null
    job?.let {
      it.cancel()
      withTimeout(WATCHDOG_SECONDS.seconds) { it.join() }
    }
    job = null
    helpers.forEach { it.cancel() }
    helpers.forEach { withTimeout(WATCHDOG_SECONDS.seconds) { it.join() } }
    helpers.clear()
  }
}

fun Harness.diagnostics(): String = buildString {
  appendLine("operations:")
  trace.forEach { appendLine("  ${it.step}. ${it.op} -> ${it.result}") }
  appendLine("ledger:")
  ledger.events.forEach { appendLine("  $it") }
  appendLine("store: acks=${counting.persistCount} refusals=${counting.refusals}")
  appendLine("model: phase=${model.phase} attempts=${model.attempts} auth=${model.authorizations}")
}
