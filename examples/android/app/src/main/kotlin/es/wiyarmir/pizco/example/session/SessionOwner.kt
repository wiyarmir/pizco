package es.wiyarmir.pizco.example.session

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import arrow.core.raise.catch
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.example.config.AdapterFactory
import es.wiyarmir.pizco.example.config.BuildConfigValues
import es.wiyarmir.pizco.example.config.DefaultAdapterFactory
import es.wiyarmir.pizco.example.config.HttpConfig
import es.wiyarmir.pizco.example.domain.AddItemTool
import es.wiyarmir.pizco.example.domain.ListItemsTool
import es.wiyarmir.pizco.example.domain.ShoppingInstructions
import es.wiyarmir.pizco.example.domain.ShoppingList
import es.wiyarmir.pizco.example.domain.ShoppingPolicy
import es.wiyarmir.pizco.example.domain.ToolHooks
import es.wiyarmir.pizco.example.store.FileSessionStore
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.runtime.SessionSnapshot
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.tool.ToolRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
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
    val httpConfig: HttpConfig = HttpConfig(null, null, null),
    val adapterFactory: AdapterFactory = DefaultAdapterFactory,
    val sessionId: String = "default",
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Suspension points the cancellation tests gate on; the app runs with [ToolHooks.NONE]. */
    val toolHooks: ToolHooks = ToolHooks.NONE,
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
  val list: ShoppingList = ShoppingList()

  private val store: SessionStore = deps.storeFactory(deps.storeDir, deps.ioDispatcher)

  /**
   * The adapter and the resources it owns. Replaced only by [applySettings], which runs inside the
   * admission slot, so every read below sees one handle for the whole of an operation.
   */
  private val adapterHandle = AtomicReference(deps.adapterFactory.create(deps.httpConfig))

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

  private val control =
    MutableStateFlow(Control(adapterIdentity = adapterHandle.get().adapter.identity.id))

  private val activeOperation = AtomicReference<Job?>(null)

  private val adapterClosed = AtomicBoolean(false)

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
  private val initialOpen: Job = viewModelScope.launch { openSession(session) }

  fun send(text: String): OperationStart = admit { runOperation { session.send(text, events) } }

  fun resume(decision: ConfirmationDecision): OperationStart = admit {
    runOperation { session.resume(decision, events) }
  }

  fun recover(actionKey: ActionKey, resolution: RecoveryResolution): OperationStart = admit {
    runOperation { session.recover(actionKey, resolution, events) }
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
  fun applySettings(config: HttpConfig): OperationStart = admit {
    val fresh = deps.adapterFactory.create(config)
    // The handle this replaces is closed here; the one installed here is closed by onCleared.
    // A swap racing onCleared can close the same handle twice, which AdapterHandle documents as
    // harmless (HttpClient.close() is idempotent) — the alternative is a second mechanism over the
    // same state for a window a click cannot reach.
    adapterHandle.getAndSet(fresh).close()
    control.update { it.copy(adapterIdentity = fresh.adapter.identity.id) }
    replaceSession()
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

  /** The last events core emitted, oldest first, bounded to the collector's window. A test seam. */
  @VisibleForTesting internal fun recentEvents(): List<RunEvent> = events.collected.value.events

  public override fun onCleared() {
    control.update { it.copy(phase = Phase.Closed) }
    activeOperation.getAndSet(null)?.cancel()
    if (adapterClosed.compareAndSet(false, true)) adapterHandle.get().close()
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
    setPhase(Phase.Running(null))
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
    setPhase(phaseFor(result))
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
      return if (barrier != null) Phase.RecoveryRequired(barrier.key, barrier.toolName)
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
        Phase.RecoveryRequired(result.action.key, result.action.toolName)
      is RunResult.Busy -> Phase.Failed("busy", "another run owns the session")
    }

  private data class Control(
    val phase: Phase = Phase.Idle,
    val busyRefusals: Int = 0,
    val lastRefusal: String? = null,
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
        httpConfig = HttpConfig.resolve(prefs, BuildConfigValues.fromBuildConfig()),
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
