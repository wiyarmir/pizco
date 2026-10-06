package es.wiyarmir.pizco.example.session

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import arrow.core.raise.catch
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.example.config.AdapterConfig
import es.wiyarmir.pizco.example.config.AdapterFactory
import es.wiyarmir.pizco.example.config.AdapterHandle
import es.wiyarmir.pizco.example.config.BuildConfigValues
import es.wiyarmir.pizco.example.config.DefaultAdapterFactory
import es.wiyarmir.pizco.example.config.NoModelAdapter
import es.wiyarmir.pizco.example.domain.AddItemTool
import es.wiyarmir.pizco.example.domain.CorruptRepository
import es.wiyarmir.pizco.example.domain.ListItemsTool
import es.wiyarmir.pizco.example.domain.ShoppingInstructions
import es.wiyarmir.pizco.example.domain.ShoppingList
import es.wiyarmir.pizco.example.domain.ShoppingPolicy
import es.wiyarmir.pizco.example.domain.ToolHooks
import es.wiyarmir.pizco.example.store.FileSessionStore
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.runtime.SessionSnapshot
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.tool.ToolRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** The app's two tools: the default [SessionOwner.Deps.toolsFactory]. */
fun shoppingTools(list: ShoppingList, hooks: ToolHooks): ToolRegistry = ToolRegistry.build {
  add(AddItemTool(list, hooks))
  add(ListItemsTool(list))
}

/** What an operation call did, returned synchronously — it is never the operation's result. */
sealed interface OperationStart {
  data object Started : OperationStart

  data class Refused(val reason: RefusalReason) : OperationStart
}

enum class RefusalReason {
  /** Another operation holds the admission slot; core was not touched. */
  Busy,
  /** The owner was cleared. */
  Closed,
  /** The call is invalid on its face and was rejected before core saw it. */
  InvalidArgument,
}

/**
 * Owns everything the app needs to run one [Session], in this order of creation: the
 * [ShoppingList], the [SessionStore], the adapter handle (and, for HTTP, its `HttpClient`), the
 * [ToolRegistry], the [ShoppingPolicy], and the [Session] itself. The [Session] is replaced by
 * [recreateSession], and the adapter handle together with the [Session] over it by [applySettings];
 * everything else lives as long as the ViewModel, which survives activity recreation.
 *
 * ## One admission slot, one mechanism
 *
 * [send], [resume], [recover], [reconcile], [recreateSession] and [applySettings] all compete for a
 * single [activeOperation] slot; a call that finds it occupied is refused with
 * [RefusalReason.Busy], counts into [SessionUiState.busyRefusals] and never reaches core.
 *
 * The slot is an [AtomicReference] manipulated only by compare-and-set, not a coroutine `Mutex`.
 * That is a deliberate choice of *one* mechanism that serves every context the slot is touched
 * from, three of which cannot suspend: the job's own `invokeOnCompletion` handler, [onCleared], and
 * a Compose click handler that needs the admission decision synchronously. A `Mutex` would serve
 * only the suspending ones and would need a second coroutine — and therefore a window in which the
 * slot is stale — for the other three. Claiming the slot is `compareAndSet(null, job)`, releasing
 * it is `compareAndSet(job, null)`; a job never observes another job's slot and no state but the
 * slot itself is protected by it.
 */
class SessionOwner(private val deps: Deps) : ViewModel() {

  data class Deps(
    val storeDir: File,
    /**
     * Which model to build at startup. The handle it produces is installed by [initialOpen], not by
     * the constructor, because building one may load a GGUF and [AdapterFactory.create] is
     * therefore `suspend`.
     */
    val adapterConfig: AdapterConfig = AdapterConfig.None,
    val adapterFactory: AdapterFactory = DefaultAdapterFactory,
    val sessionId: String = "default",
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /**
     * The budgets every run of this owner's session is bounded by. The app takes core's defaults,
     * whose `wallDeadline` of 60 s is a hosted model's figure; the device subset overrides it with
     * one measured on the device it runs on (R-214), because a deadline shorter than the device's
     * own end-to-end decides outcomes instead of bounding them.
     */
    val budgets: Budgets = Budgets(),
    /** Suspension points the cancellation tests gate on; the app runs with [ToolHooks.NONE]. */
    val toolHooks: ToolHooks = ToolHooks.NONE,
    /**
     * A second [EventSink] every operation's events are delivered to, inline and in order, right
     * after the owner's own collector. Null in the app.
     *
     * It exists for the device subset, which grades each model response from the real event
     * sequence and must see core's events interleaved with the adapter's own — both are produced on
     * the run's coroutine, so one sink observes their true order, which reading a bounded snapshot
     * afterwards cannot (R-203).
     */
    val extraSink: EventSink? = null,
    /**
     * How the owner builds its store. The default is the only one the app uses; a test supplies a
     * wrapper to observe or fail store calls, and the store is still created and owned here.
     */
    val storeFactory: (File, CoroutineDispatcher) -> SessionStore = ::FileSessionStore,
    /**
     * How the owner builds its tool registry. The default is the app's own two tools; a test
     * substitutes a tool whose outcome the app's tools cannot produce (an uncertain WRITE, for
     * instance), and the registry is still built and owned here.
     */
    val toolsFactory: (ShoppingList, ToolHooks) -> ToolRegistry = ::shoppingTools,
  )

  // Creation order: repository, store, adapter, tools, policy, session.
  /**
   * The durable repository. Constructed here and **loaded** by [initialOpen]: a ViewModel
   * constructor cannot suspend, and reading the document is file I/O that belongs on
   * [Deps.ioDispatcher]. Until that load succeeds the repository refuses to commit, so a corrupt
   * document is never written over.
   */
  val list: ShoppingList =
    ShoppingList(File(deps.storeDir, ShoppingList.DOCUMENT_PATH), deps.ioDispatcher)

  private val store: SessionStore = deps.storeFactory(deps.storeDir, deps.ioDispatcher)

  /**
   * The adapter and the resources it owns. Installed by [initialOpen] and replaced only by
   * [applySettings], both of which run before or inside the admission slot, so every read below
   * sees one handle for the whole of an operation. The value here until [initialOpen] installs the
   * configured one is [NoModelAdapter], whose close is a no-op.
   */
  private val adapterHandle = AtomicReference(AdapterHandle(NoModelAdapter) {})

  /**
   * Where the terminal close runs. [onCleared] cannot suspend and `viewModelScope` is already
   * cancelled by the time it is called, so releasing a native engine — which must wait for the
   * cancelled generation to leave — needs a scope of its own. It is never cancelled: its single job
   * is the close, and cancelling it would be cancelling exactly the work it exists for.
   */
  private val closeScope = CoroutineScope(SupervisorJob() + deps.ioDispatcher)

  private val tools = deps.toolsFactory(list, deps.toolHooks)

  private val policy = ShoppingPolicy()

  private val sessionId = SessionId(deps.sessionId)

  private val _session = MutableStateFlow(newSession())

  private val session: Session
    get() = _session.value

  @VisibleForTesting
  internal val sessionForTests: Session
    get() = _session.value

  private val events = EventCollector()

  /**
   * What core is actually handed: the owner's collector, and the host's extra sink behind it. A
   * sink is called inline on the run's coroutine, so the two see the same events in the same order.
   */
  private val sink: EventSink =
    deps.extraSink?.let { extra ->
      EventSink { event ->
        events.emit(event)
        extra.emit(event)
      }
    } ?: events

  private val control =
    MutableStateFlow(Control(adapterIdentity = adapterHandle.get().adapter.identity.id))

  private val activeOperation = AtomicReference<Job?>(null)

  private val adapterClosed = AtomicBoolean(false)

  /**
   * Whether [initialOpen] got as far as a loaded repository and an installed adapter. An admitted
   * operation that finds this false returns without touching core: the phase already says why.
   */
  private val ready = AtomicBoolean(false)

  @OptIn(ExperimentalCoroutinesApi::class)
  val state: StateFlow<SessionUiState> =
    combine(
        list.snapshots,
        _session.flatMapLatest { it.snapshots },
        events.collected,
        control,
      ) { listSnapshot, sessionSnapshot, collected, control ->
        SessionUiState(
          streamedText = collected.streamedText,
          terminalText = collected.terminalText,
          items = listSnapshot.items,
          ledgerSize = listSnapshot.ledger.size,
          // The run id is only known once core emits RunStarted, which is after admission set the
          // phase; filling it in here keeps the two facts in one place instead of racing them.
          phase =
            if (control.phase is Phase.Running) Phase.Running(collected.runId) else control.phase,
          revision = sessionSnapshot?.revision,
          lastRun =
            sessionSnapshot?.state?.lastRun?.let {
              RunSummaryView(it.runId, it.outcome, it.failureCode, it.message)
            },
          busyRefusals = control.busyRefusals,
          lastRefusal = control.lastRefusal,
          lastResultCode = control.lastResultCode,
          adapterIdentity = control.adapterIdentity,
        )
      }
      .stateIn(viewModelScope, SharingStarted.Eagerly, SessionUiState())

  /**
   * The first [Session.open], started at construction so the screen has a revision to draw before
   * anything is sent.
   *
   * It is deliberately **not** admitted into the slot — admitting it would refuse the app's very
   * first `send` with [RefusalReason.Busy] — but every admitted operation joins it before touching
   * core. Core's run lock is held for the whole of `open()`, and a `send` that races it is not
   * merely delayed: it comes back `RunResult.Busy`, which the user sees as "another run owns the
   * session" on a freshly launched app (R-119). Joining is the ordering the slot cannot express,
   * and it is one-way: the job completes once and every later operation passes straight through.
   */
  private val initialOpen: Job = viewModelScope.launch {
    catch({
      list.load()
      installAdapter(deps.adapterConfig)
    }) { failure ->
      val code = if (failure is CorruptRepository) "repository_corrupt" else "adapter_error"
      setPhase(Phase.Failed(code, failure.message ?: "$failure"))
      return@launch
    }
    ready.set(true)
    replaceSession()
  }

  fun send(text: String): OperationStart = admit { runOperation { session.send(text, sink) } }

  fun resume(decision: ConfirmationDecision): OperationStart = admit {
    runOperation { session.resume(decision, sink) }
  }

  fun recover(actionKey: ActionKey, resolution: RecoveryResolution): OperationStart = admit {
    runOperation { session.recover(actionKey, resolution, sink) }
  }

  /**
   * Core's `reconcile` rejects [RecoveryResolution.Abort] with an `IllegalArgumentException` —
   * there is nothing to abort out of when no run is active — so the owner guards it: the call is
   * refused before core is touched. Like every other refusal it leaves [Phase] alone and is
   * reported through [SessionUiState.lastRefusal]; an operation may be running, and a refused call
   * is not that operation's outcome.
   */
  fun reconcile(actionKey: ActionKey, resolution: RecoveryResolution): OperationStart {
    if (resolution is RecoveryResolution.Abort) {
      refuse(
        RefusalReason.InvalidArgument,
        "invalid_argument: reconcile does not accept Abort; use recover(actionKey, Abort) to " +
          "abandon an active recovery",
      )
      return OperationStart.Refused(RefusalReason.InvalidArgument)
    }
    return admit {
      // Clears the previous operation's streamed text and run id, so Phase.Running below cannot
      // report the run id of the run before this one.
      events.startOperation()
      setPhase(Phase.Running(null))
      session
        .reconcile(actionKey, resolution)
        .fold(
          { failure -> setPhase(Phase.Failed("reconcile_failed", "$failure")) },
          { setPhase(Phase.Idle) },
        )
    }
  }

  /**
   * Replaces only the [Session] — same id, same store, same adapter, same repository, same policy
   * and registry — and opens it. Refused while an operation holds the slot.
   */
  fun recreateSession(): OperationStart = admit { replaceSession() }

  /**
   * Reconfigures the model: closes the adapter handle in use, builds a new one from the factory,
   * and rebuilds the [Session] over the same store, repository, registry and policy — the same
   * replacement [recreateSession] performs, over a different adapter.
   *
   * It is an ordinary operation, so it is refused with [RefusalReason.Busy] while a run holds the
   * slot: swapping the adapter under a run in flight would leave core talking to a closed client.
   * The settings sheet writes its preferences and then calls this; nothing is sent to the new
   * endpoint until the user starts a run.
   */
  fun applySettings(config: AdapterConfig): OperationStart = admit {
    catch({ installAdapter(config) }) { failure ->
      setPhase(Phase.Failed("adapter_error", failure.message ?: "$failure"))
      return@admit
    }
    replaceSession()
  }

  /**
   * Builds the adapter [config] names, closes the handle it replaces and publishes the new
   * identity. The handle this replaces is closed here; the one installed here is closed by
   * [onCleared].
   *
   * The displaced handle's close runs under [NonCancellable] because it is a *suspending* close —
   * releasing a `LlamaEngine` waits for the native loop to leave — and this swap is an ordinary
   * operation in the admission slot, which [onCleared] cancels. Without it the close would throw at
   * its first suspension point and the engine it was releasing would stay loaded for the life of
   * the process: a leak, not a double close. Only the displaced handle is protected; the swap
   * itself stays cancellable everywhere else.
   */
  private suspend fun installAdapter(config: AdapterConfig) {
    val fresh = deps.adapterFactory.create(config)
    val displaced = adapterHandle.getAndSet(fresh)
    withContext(NonCancellable) { displaced.close() }
    control.update { it.copy(adapterIdentity = fresh.adapter.identity.id) }
  }

  /**
   * Resolves an uncertain write from the app's own domain evidence, which is the ledger and nothing
   * else (R-133, design §4.1): the entry and the item commit in one document write, so an entry for
   * the barrier's operation key **is** the proof the effect happened, and its absence is the proof
   * it did not. A present entry resolves `Succeeded(entry.output)` carrying the tool's original
   * result; an absent one resolves `DidNotHappen`, after which the model's retry of the same
   * `request_id` executes exactly once.
   *
   * Refused with [RefusalReason.InvalidArgument] when the barrier names an action this app cannot
   * key — a tool other than `add_item`, or arguments with no `request_id` — because minting either
   * resolution then would be minting evidence.
   */
  fun recoverFromLedger(actionKey: ActionKey): OperationStart {
    val key = operationKeyOf(actionKey)
    if (key == null) {
      refuse(
        RefusalReason.InvalidArgument,
        "invalid_argument: $actionKey names no add_item request_id, so the ledger cannot answer " +
          "for it; resolve it explicitly instead",
      )
      return OperationStart.Refused(RefusalReason.InvalidArgument)
    }
    val entry = list.ledger.lastOrNull { it.operationKey == key }
    val resolution =
      if (entry != null) RecoveryResolution.Succeeded(entry.output)
      else RecoveryResolution.DidNotHappen("the ledger holds no entry for $key")
    return recover(actionKey, resolution)
  }

  /** The [AddItemTool][es.wiyarmir.pizco.example.domain.AddItemTool] operation key (R-128). */
  private fun operationKeyOf(actionKey: ActionKey): String? =
    session.snapshots.value
      ?.state
      ?.activeRun
      ?.actions
      ?.firstOrNull { it.key == actionKey }
      ?.let { operationKeyOf(it) }

  /**
   * The same key, read straight off a record the caller already holds. It is what
   * [Phase.RecoveryRequired] carries to the screen, so the barrier names the *operation* the ledger
   * answers for and not only the tool.
   */
  private fun operationKeyOf(record: ActionRecord): String? {
    if (record.toolName != "add_item") return null
    val requestId = record.arguments["request_id"]?.jsonPrimitive?.contentOrNull ?: return null
    return "add_item:$requestId"
  }

  private suspend fun replaceSession() {
    val fresh = newSession()
    _session.value = fresh
    openSession(fresh)
  }

  /** Cancels the operation in the slot and joins it. Never the [viewModelScope]. */
  suspend fun cancel() {
    activeOperation.get()?.cancelAndJoin()
  }

  /** Returns once the slot is empty. A test seam; the app never waits for an operation. */
  @VisibleForTesting
  internal suspend fun awaitIdle() {
    while (true) {
      val job = activeOperation.get() ?: return
      job.join()
      activeOperation.compareAndSet(job, null)
    }
  }

  /**
   * What core emitted for the current operation, bounded to the collector's window. A test seam:
   * the JVM and instrumented suites read it through [recentEvents], and the debug test
   * configuration draws a count off it for the black-box death test, which cannot see events at all
   * from another process.
   */
  @VisibleForTesting
  internal val eventLog: StateFlow<EventCollector.Collected>
    get() = events.collected

  /** The last events core emitted, oldest first, bounded to the collector's window. A test seam. */
  @VisibleForTesting internal fun recentEvents(): List<RunEvent> = eventLog.value.events

  /**
   * Cancels the operation in the slot and releases the adapter.
   *
   * The release is `suspend` — a `LlamaEngine` refuses to close while a generation is admitted —
   * and this method is not, so it runs on [closeScope] and *joins the cancelled operation first*:
   * the adapter's own cancellation path waits for the native loop to leave under `NonCancellable`,
   * so by the time that join returns the engine is free to close.
   *
   * The handle is read **after** that join, not before it. An `applySettings` racing this method
   * can have installed a new handle in the window between the cancellation and the close; reading
   * the reference beforehand would close the handle that swap already closed and leave the engine
   * it installed loaded for the life of the process. Reading afterwards closes whatever is actually
   * installed, and `adapterClosed` keeps that to once.
   *
   * That the *other* half holds — the swap closes the handle it replaced even though this method
   * has just cancelled it — is [installAdapter]'s `NonCancellable`, not the join: the join waits
   * for the cancelled operation, and a close that abandoned itself on cancellation would have left
   * nothing to wait for. With both, every handle the factory produced is closed exactly once.
   */
  public override fun onCleared() {
    control.update { it.copy(phase = Phase.Closed) }
    val running = activeOperation.getAndSet(null)
    running?.cancel()
    closeScope.launch {
      running?.join()
      if (adapterClosed.compareAndSet(false, true)) adapterHandle.get().close()
    }
    super.onCleared()
  }

  /**
   * [Phase.Closed] is terminal: a job cancelled by [onCleared] must not report itself back to
   * [Phase.Idle] on its way out and reopen admission.
   */
  private fun setPhase(phase: Phase) {
    control.update { if (it.phase is Phase.Closed) it else it.copy(phase = phase) }
  }

  /** Records a refusal. A refusal never touches [Phase]: see [SessionUiState.busyRefusals]. */
  private fun refuse(reason: RefusalReason, message: String) {
    control.update {
      it.copy(
        busyRefusals = if (reason == RefusalReason.Busy) it.busyRefusals + 1 else it.busyRefusals,
        lastRefusal = message,
      )
    }
  }

  private fun admit(body: suspend () -> Unit): OperationStart {
    // Best effort only: nothing orders this read against a concurrent onCleared, and it is not
    // what makes clearing safe. A job admitted in that window is cancelled with the scope, and the
    // slot's own compare-and-set is what keeps at most one operation alive either way.
    if (control.value.phase is Phase.Closed) {
      refuse(RefusalReason.Closed, "closed: the session owner was cleared")
      return OperationStart.Refused(RefusalReason.Closed)
    }
    val job =
      viewModelScope.launch(start = CoroutineStart.LAZY) {
        initialOpen.join()
        // The repository or the adapter failed to open; the phase already names the failure and
        // core was never opened, so there is nothing an operation could do but hide it.
        if (!ready.get()) return@launch
        body()
      }
    if (!activeOperation.compareAndSet(null, job)) {
      job.cancel()
      refuse(RefusalReason.Busy, "busy: another operation is already running")
      return OperationStart.Refused(RefusalReason.Busy)
    }
    job.invokeOnCompletion { activeOperation.compareAndSet(job, null) }
    job.start()
    return OperationStart.Started
  }

  private suspend fun runOperation(block: suspend () -> RunResult) {
    events.startOperation()
    publish(Phase.Running(null), lastResultCode = null)
    val result =
      try {
        // Arrow's catch is non-fatal only: CancellationException is never swallowed here, it
        // propagates to the outer catch and then out of the job, as a cancelled operation must.
        catch({ block() }) { e ->
          setPhase(Phase.Failed(FailureCodes.HOST_ERROR, e.message ?: "$e"))
          return
        }
      } catch (e: CancellationException) {
        // The cancelled operation has no RunResult, so the phase comes from the only authority
        // there is: core's own snapshot, which its NonCancellable cleanup has already published by
        // the time the cancellation reaches here. A cancelled WRITE checkpoints
        // RECOVERY_REQUIRED, and reporting Idle would hide the barrier from the screen — Resolve is
        // offered in Phase.RecoveryRequired alone. Deriving it never swallows the cancellation.
        setPhase(phaseFor(session.snapshots.value))
        throw e
      }
    publish(phaseAfter(result), lastResultCode = resultCodeOf(result))
  }

  /**
   * Writes a phase and the result code that goes with it as **one** [control] value (R-242). The
   * screen's `combine` collects [control] on `Main.immediate`, so every separate write is a state
   * it publishes: written apart, a refusal's `invalid_resume` was published beside the refused
   * operation's `Running` before the barrier phase followed it.
   */
  private fun publish(phase: Phase, lastResultCode: String?) {
    control.update {
      if (it.phase is Phase.Closed) it.copy(lastResultCode = lastResultCode)
      else it.copy(phase = phase, lastResultCode = lastResultCode)
    }
  }

  /**
   * The phase a terminal [RunResult] leaves behind.
   *
   * `invalid_resume` is the one result that does not describe a run at all: `TurnEngine.send`
   * returns it *before* generating when the active run is paused at a recovery barrier or a
   * confirmation, and it changes nothing in core. Mapping it to [Phase.Failed] would hide the pause
   * it names — with the barrier's Resolve button and the pending confirmation's buttons drawn for
   * those phases alone, the screen would strand the user behind a barrier core still holds. So the
   * phase comes from core's own snapshot, which is the authority on what the session is paused at,
   * and the code reaches the screen through [SessionUiState.lastResultCode] instead (design §5 step
   * 5).
   */
  private fun phaseAfter(result: RunResult): Phase =
    if (result is RunResult.Failed && result.failure.code == FailureCodes.INVALID_RESUME) {
      phaseFor(session.snapshots.value)
    } else {
      phaseFor(result)
    }

  /** What the screen shows as the last result core returned. */
  private fun resultCodeOf(result: RunResult): String =
    when (result) {
      is RunResult.Completed -> "completed"
      is RunResult.AwaitingInput -> "awaiting_input"
      is RunResult.AwaitingConfirmation -> "awaiting_confirmation"
      is RunResult.Exhausted -> "exhausted"
      is RunResult.Failed -> result.failure.code
      is RunResult.RecoveryRequired -> "recovery_required"
      is RunResult.Busy -> "busy"
    }

  /**
   * Opens [session] and reports the phase its state implies: a store that holds a paused run must
   * come back paused, not [Phase.Idle], both for the initial open and for every replacement.
   */
  private suspend fun openSession(session: Session) {
    session
      .open()
      .fold(
        { failure -> setPhase(Phase.Failed("store_error", "$failure")) },
        { snapshot -> setPhase(phaseFor(snapshot)) },
      )
  }

  private fun newSession(): Session =
    Session(
      sessionId,
      SessionConfig(
        adapter = adapterHandle.get().adapter,
        tools = tools,
        instructions = ShoppingInstructions.TEXT,
        policy = policy,
        store = store,
        budgets = deps.budgets,
      ),
    )

  /**
   * The phase an authoritative [SessionSnapshot] implies, for the two moments that have no
   * [RunResult] to map: after an operation was cancelled, and after [Session.open] returned. A
   * paused run outranks a pending confirmation because core cannot hold both, and an unresolved
   * `Uncertain`/`Started` record is what the recovery barrier is named by.
   *
   * A `RECOVERY_REQUIRED` run with no such record is a state the app cannot act on — there is no
   * action key to offer Resolve for — so it is [Phase.Failed], never [Phase.Idle]: recreation is
   * then the only way out, and the screen says why instead of pretending the barrier is gone.
   */
  private fun phaseFor(snapshot: SessionSnapshot?): Phase {
    val run = snapshot?.state?.activeRun ?: return Phase.Idle
    if (run.phase == RunPhase.RECOVERY_REQUIRED) {
      val barrier =
        run.actions.firstOrNull { it.key == run.recoveryActionKey }
          ?: run.actions.lastOrNull {
            it.status is ActionStatus.Uncertain || it.status is ActionStatus.Started
          }
      return if (barrier != null)
        Phase.RecoveryRequired(barrier.key, barrier.toolName, operationKeyOf(barrier))
      else
        Phase.Failed(
          "recovery_state_mismatch",
          "the run is paused at a recovery barrier but names no unresolved action",
        )
    }
    val pending = run.pendingConfirmation ?: return Phase.Idle
    return Phase.AwaitingConfirmation(
      prompt = pending.prompt,
      actionKey = pending.actionKey,
      toolName = pending.toolName,
      quantity = pending.arguments["quantity"]?.jsonPrimitive?.intOrNull,
    )
  }

  private fun phaseFor(result: RunResult): Phase =
    when (result) {
      is RunResult.Completed -> Phase.Idle
      is RunResult.AwaitingInput -> Phase.AwaitingInput(result.question)
      is RunResult.AwaitingConfirmation ->
        Phase.AwaitingConfirmation(
          prompt = result.pending.prompt,
          actionKey = result.pending.actionKey,
          toolName = result.pending.toolName,
          quantity = result.pending.arguments["quantity"]?.jsonPrimitive?.intOrNull,
        )
      is RunResult.Exhausted -> Phase.Failed("exhausted", "the run hit its ${result.limit} budget")
      is RunResult.Failed -> Phase.Failed(result.failure.code, result.failure.message)
      is RunResult.RecoveryRequired ->
        Phase.RecoveryRequired(
          result.action.key,
          result.action.toolName,
          operationKeyOf(result.action),
        )
      is RunResult.Busy -> Phase.Failed("busy", "another run owns the session")
    }

  private data class Control(
    val phase: Phase = Phase.Idle,
    val busyRefusals: Int = 0,
    val lastRefusal: String? = null,
    val lastResultCode: String? = null,
    val adapterIdentity: String = "",
  )

  @VisibleForTesting
  internal val scopeIsActive: Boolean
    get() = viewModelScope.isActive

  /** The prefs file the settings sheet writes and [Factory] reads. */
  class Factory(context: Context) : ViewModelProvider.Factory {
    private val app = context.applicationContext

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
      SessionOwner(depsOverride?.invoke(app) ?: appDeps()) as T

    private fun appDeps(): Deps {
      val prefs = app.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
      return Deps(
        storeDir = app.filesDir,
        adapterConfig = AdapterConfig.resolve(prefs, BuildConfigValues.fromBuildConfig()),
      )
    }

    companion object {
      /**
       * What [MainActivity][es.wiyarmir.pizco.example.ui.MainActivity] builds its owner from, when
       * a test has said so. Null in the app, always.
       *
       * The activity-recreation and Compose items drive the *real* activity, which obtains its
       * owner from its own `ViewModelStore` — that retention is the thing under test, so the test
       * cannot hand the activity a factory of its own and must reach the deps through the factory
       * the activity already uses. It is set before `ActivityScenario.launch` and cleared in the
       * test's teardown; instrumentation runs one test at a time in one process, and `@Volatile` is
       * enough to publish it to the main thread the activity is created on.
       */
      @Volatile @VisibleForTesting internal var depsOverride: ((Context) -> Deps)? = null
    }
  }

  companion object {
    const val PREFERENCES: String = "pizco.settings"
  }
}
