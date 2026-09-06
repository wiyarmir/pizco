package es.wiyarmir.pizca.runtime

import es.wiyarmir.pizca.IdGenerator
import es.wiyarmir.pizca.RandomIdGenerator
import es.wiyarmir.pizca.RunId
import es.wiyarmir.pizca.SessionId
import es.wiyarmir.pizca.budget.Budgets
import es.wiyarmir.pizca.budget.EpochClock
import es.wiyarmir.pizca.model.ModelAdapter
import es.wiyarmir.pizca.policy.AllowAllPolicy
import es.wiyarmir.pizca.policy.ExecutionPolicy
import es.wiyarmir.pizca.session.ContextSelector
import es.wiyarmir.pizca.session.InMemorySessionStore
import es.wiyarmir.pizca.session.SessionState
import es.wiyarmir.pizca.session.SessionStore
import es.wiyarmir.pizca.session.StoreFailure
import es.wiyarmir.pizca.session.TailContextSelector
import es.wiyarmir.pizca.tool.ToolRegistry
import arrow.core.Either
import arrow.core.raise.either
import kotlin.time.TimeSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

public data class SessionConfig(
    val adapter: ModelAdapter,
    val tools: ToolRegistry,
    val instructions: String,
    val policy: ExecutionPolicy = AllowAllPolicy,
    val store: SessionStore = InMemorySessionStore(),
    val contextSelector: ContextSelector = TailContextSelector(),
    val budgets: Budgets = Budgets(),
    val deduplicateWrites: Boolean = true,
    val idGenerator: IdGenerator = RandomIdGenerator(),
    val timeSource: TimeSource = TimeSource.Monotonic,
    // hosts should inject a real one when confirmation TTLs are used
    val epochClock: EpochClock = EpochClock { 0L },
)

public data class SessionSnapshot(val sessionId: SessionId, val revision: Long, val state: SessionState)

public class Session(public val id: SessionId, private val config: SessionConfig) {
    private val runLock = Mutex()
    private val _snapshots = MutableStateFlow<SessionSnapshot?>(null)

    /** The run id of the currently executing engine invocation, if any. Set by the engine as
     * soon as it knows the run id (before its first persist) and cleared once that invocation
     * finishes; used only to report an accurate id on [RunResult.Busy]. */
    private var activeRunId: RunId? = null

    /** Observable authoritative state; collecting never starts execution. Updated after every successful store write. Emits null until first load/create. */
    public val snapshots: StateFlow<SessionSnapshot?> get() = _snapshots

    /**
     * Loads existing state (or creates) and normalises an interrupted run; never starts
     * execution; if a run is active it returns the live snapshot without modifying state.
     */
    public suspend fun open(): Either<StoreFailure, SessionSnapshot> = either {
        if (!runLock.tryLock()) {
            return@either _snapshots.value ?: run {
                val loaded = config.store.load(id) ?: loadOrCreateSessionState(config.store, id, config.adapter.identity.id)
                SessionSnapshot(id, loaded.revision, loaded.value)
            }
        }
        try {
            val loaded = loadNormalisedSessionState(config.store, id, config.adapter.identity.id)
            val snapshot = SessionSnapshot(id, loaded.revision, loaded.value)
            _snapshots.value = snapshot
            snapshot
        } finally {
            runLock.unlock()
        }
    }

    /**
     * Appends a user message and runs the loop until a terminal or paused outcome.
     *
     * An unexpected non-fatal `Throwable` thrown by a host-supplied callback (`ExecutionPolicy`,
     * `ContextSelector`, `EventSink`, ...) is caught (via Arrow's `catch`) and reported as
     * `RunResult.Failed(FailureCodes.HOST_ERROR, ...)` rather than propagating. If the run had
     * already reached `AwaitingConfirmation`/`RecoveryRequired` (durably persisted) before the
     * callback threw, that pause is preserved untouched - `resume()`/`recover()` still work - only
     * a still-active run is folded out of `activeRun`. Per Arrow's non-fatal semantics (R-25),
     * `CancellationException`, `InterruptedException`, `LinkageError`, and JVM `VirtualMachineError`s
     * (`OutOfMemoryError`, `StackOverflowError`, ...) - and, on the JVM, `ThreadDeath` - are never
     * caught here and propagate unchanged; they are not expected to be handled by hosts.
     */
    public suspend fun send(text: String, events: EventSink? = null): RunResult =
        withRunLock { onAssigned -> TurnEngine(id, config, _snapshots, onAssigned).send(text, events) }

    public suspend fun resume(decision: ConfirmationDecision, events: EventSink? = null): RunResult =
        withRunLock { onAssigned -> TurnEngine(id, config, _snapshots, onAssigned).resume(decision, events) }

    public suspend fun recover(resolution: RecoveryResolution, events: EventSink? = null): RunResult =
        withRunLock { onAssigned -> TurnEngine(id, config, _snapshots, onAssigned).recover(resolution, events) }

    private suspend fun withRunLock(block: suspend ((RunId) -> Unit) -> RunResult): RunResult {
        if (!runLock.tryLock()) {
            val fallback = _snapshots.value?.state?.activeRun?.runId
            return RunResult.Busy(activeRunId ?: fallback ?: RunId(""))
        }
        try {
            return block { rid -> activeRunId = rid }
        } finally {
            activeRunId = null
            runLock.unlock()
        }
    }
}
