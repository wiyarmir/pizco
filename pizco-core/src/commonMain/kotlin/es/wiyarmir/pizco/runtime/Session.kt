package es.wiyarmir.pizco.runtime

import arrow.core.Either
import arrow.core.raise.context.raise
import arrow.core.raise.either
import arrow.core.raise.recover as recoverError
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.IdGenerator
import es.wiyarmir.pizco.ImageLimits
import es.wiyarmir.pizco.ImageSource
import es.wiyarmir.pizco.RandomIdGenerator
import es.wiyarmir.pizco.RetryHint
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.policy.AllowAllPolicy
import es.wiyarmir.pizco.policy.ExecutionPolicy
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.ContextSelector
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.TailContextSelector
import es.wiyarmir.pizco.session.Versioned
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Real wall-clock default for [SessionConfig.epochClock]. `kotlin.time.Clock` is still
 * `@ExperimentalTime` on Kotlin 2.4.10, so the opt-in is localised to this one default rather than
 * spread across the module.
 */
@OptIn(ExperimentalTime::class)
private fun systemEpochClock(): EpochClock = EpochClock { Clock.System.now().toEpochMilliseconds() }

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
  val epochClock: EpochClock = systemEpochClock(),
  /**
   * Soft bound on [es.wiyarmir.pizco.session.SessionState.transcript]: unprotected transcript
   * groups are dropped oldest-first before every persist. Groups holding an unresolved assistant
   * tool call are never dropped, so the transcript may exceed this bound by protected content.
   */
  val maxTranscriptMessages: Int = 200,
  /**
   * Where image bytes are read from; null makes every image that passes validation fail with
   * `IMAGE_UNAVAILABLE`.
   */
  val imageSource: ImageSource? = null,
  /** Core's image limits, intersected with the adapter's `ModelCapabilities.imageInput`. */
  val imageLimits: ImageLimits = ImageLimits(),
) {
  init {
    require(maxTranscriptMessages >= 4) { "maxTranscriptMessages must be at least 4" }
  }
}

public data class SessionSnapshot(
  val sessionId: SessionId,
  val revision: Long,
  val state: SessionState,
)

public class Session(public val id: SessionId, private val config: SessionConfig) {
  private val runLock = Mutex()
  private val _snapshots = MutableStateFlow<SessionSnapshot?>(null)

  /**
   * The run id of the currently executing engine invocation, if any. Set by the engine as soon as
   * it knows the run id (before its first persist) and cleared once that invocation finishes; used
   * only to report an accurate id on [RunResult.Busy].
   */
  private var activeRunId: RunId? = null

  /**
   * Observable authoritative state; collecting never starts execution. Updated after every
   * successful store write. Emits null until first load/create.
   */
  public val snapshots: StateFlow<SessionSnapshot?>
    get() = _snapshots

  /**
   * Loads existing state (or creates) and normalises an interrupted run; never starts execution; if
   * a run is active it returns the live snapshot without modifying state.
   */
  public suspend fun open(): Either<StoreFailure, SessionSnapshot> = either {
    if (!runLock.tryLock()) {
      return@either _snapshots.value
        ?: run {
          val loaded =
            config.store.load(id)
              ?: loadOrCreateSessionState(config.store, id, config.adapter.identity.id)
          SessionSnapshot(id, loaded.revision, loaded.value)
        }
    }
    try {
      val loaded =
        withTimeoutOrNull(config.budgets.wallDeadline) {
          loadNormalisedSessionState(
            config.store,
            id,
            config.adapter.identity.id,
            config.epochClock,
            config.maxTranscriptMessages,
          )
        } ?: raise(StoreFailure.Io("store did not respond within the wall deadline"))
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
   * callback threw, that pause is preserved untouched - `resume()`/`recover()` still work - only a
   * still-active run is folded out of `activeRun`. Per Arrow's non-fatal semantics (R-25),
   * `CancellationException`, `InterruptedException`, `LinkageError`, and JVM `VirtualMachineError`s
   * (`OutOfMemoryError`, `StackOverflowError`, ...) - and, on the JVM, `ThreadDeath` - are never
   * caught here and propagate unchanged; they are not expected to be handled by hosts.
   */
  public suspend fun send(text: String, events: EventSink? = null): RunResult =
    send(listOf(UserPart.Text(text)), events)

  /**
   * Appends a user message of ordered [parts] and runs the loop, as [send] with text does.
   *
   * Before any store access, every image part is checked against the effective limits (core's
   * [SessionConfig.imageLimits] intersected with the adapter's image input) and read once from
   * [SessionConfig.imageSource] to verify its length and SHA-256. A rejection returns
   * [RunResult.Failed] with [FailureCodes.UNSUPPORTED_INPUT], [FailureCodes.IMAGE_LIMIT_EXCEEDED],
   * [FailureCodes.IMAGE_DIGEST_MISMATCH] or [FailureCodes.IMAGE_UNAVAILABLE] under a fresh run id
   * that is never persisted: no store load or write, no event, no model call. [parts] must not be
   * empty.
   *
   * Before every model request (the first and every repair, in every turn) the images in the
   * selected context are revalidated under the current limits, counted per occurrence against the
   * per-request limits and read again into the transient `ModelRequest.images`; a failure there
   * ends the run as [RunResult.Failed] with one of the same codes before that request, and keeps
   * the transcript as it is.
   */
  public suspend fun send(parts: List<UserPart>, events: EventSink? = null): RunResult =
    withRunLock { onAssigned ->
      TurnEngine(id, config, _snapshots, onAssigned).send(parts, events)
    }

  public suspend fun resume(decision: ConfirmationDecision, events: EventSink? = null): RunResult =
    withRunLock { onAssigned ->
      TurnEngine(id, config, _snapshots, onAssigned).resume(decision, events)
    }

  public suspend fun recover(
    actionKey: ActionKey,
    resolution: RecoveryResolution,
    events: EventSink? = null,
  ): RunResult = withRunLock { onAssigned ->
    TurnEngine(id, config, _snapshots, onAssigned).recover(actionKey, resolution, events)
  }

  /**
   * Resolves an unresolved WRITE replay barrier ([ActionStatus.Started]/[ActionStatus.Uncertain])
   * recorded in [SessionState.completedActions] - i.e. one left behind by a prior run that already
   * finished (crashed, was aborted, or exited before the run's own `recover()` could reach it) -
   * without touching the transcript or requiring an active run. [resolution] must be
   * [RecoveryResolution.Succeeded] or [RecoveryResolution.DidNotHappen]; [RecoveryResolution.Abort]
   * is not a valid resolution here (there is nothing to abort out of).
   *
   * Acquires the run lock (non-blocking: returns [ReconcileFailure.Busy] if another
   * send/resume/recover/reconcile call is in progress), so it never races [normaliseInterrupted] or
   * another `reconcile`.
   */
  public suspend fun reconcile(
    actionKey: ActionKey,
    resolution: RecoveryResolution,
  ): Either<ReconcileFailure, SessionSnapshot> {
    require(resolution !is RecoveryResolution.Abort) {
      "reconcile does not accept RecoveryResolution.Abort"
    }
    if (!runLock.tryLock()) return Either.Left(ReconcileFailure.Busy)
    try {
      return either {
        val loaded =
          withTimeoutOrNull<Versioned<SessionState>>(config.budgets.wallDeadline) {
            recoverError({
              loadNormalisedSessionState(
                config.store,
                id,
                config.adapter.identity.id,
                config.epochClock,
                config.maxTranscriptMessages,
              )
            }) { failure ->
              raise(ReconcileFailure.Store(failure))
            }
          }
            ?: raise(
              ReconcileFailure.Store(
                StoreFailure.Io("store did not respond within the wall deadline")
              )
            )
        val state = loaded.value
        val record =
          state.completedActions.firstOrNull { it.key == actionKey }
            ?: run {
              if (state.activeRun?.actions?.any { it.key == actionKey } == true) {
                raise(
                  ReconcileFailure.NotUnresolved(
                    "action ${actionKey.value} belongs to the currently active run; use resume() " +
                      "or recover()"
                  )
                )
              }
              raise(ReconcileFailure.NotFound)
            }
        if (
          record.kind != ToolKind.WRITE ||
            (record.status !is ActionStatus.Started && record.status !is ActionStatus.Uncertain)
        ) {
          raise(ReconcileFailure.NotUnresolved())
        }
        val committed = resolution is RecoveryResolution.Succeeded
        val newStatus =
          when (resolution) {
            is RecoveryResolution.Succeeded ->
              ActionStatus.Completed(ToolOutcome.Success(resolution.output))
            is RecoveryResolution.DidNotHappen ->
              ActionStatus.Completed(
                ToolOutcome.Failure(ErrorCodes.TOOL_ERROR, resolution.message, RetryHint.LATER)
              )
            RecoveryResolution.Abort -> error("unreachable: guarded by require above")
          }
        val updated = record.copy(status = newStatus, committed = committed)
        // Like every engine CAS, the state written here is the retained one (this path does not
        // touch the transcript itself, but a cap lowered since the last write must still apply).
        val newState =
          RunStateTransitions.retainTranscript(
            state.copy(
              completedActions =
                state.completedActions.map { if (it.key == actionKey) updated else it }
            ),
            config.maxTranscriptMessages,
          )
        val revision =
          withTimeoutOrNull<Long>(config.budgets.wallDeadline) {
            recoverError({ config.store.compareAndSet(id, loaded.revision, newState) }) { failure ->
              raise(ReconcileFailure.Store(failure))
            }
          }
            ?: raise(
              ReconcileFailure.Store(
                StoreFailure.Io("store did not respond within the wall deadline")
              )
            )
        val snapshot = SessionSnapshot(id, revision, newState)
        _snapshots.value = snapshot
        snapshot
      }
    } finally {
      runLock.unlock()
    }
  }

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
