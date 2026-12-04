package es.wiyarmir.pizco.interop.apple

import arrow.core.Either
import arrow.core.raise.catch
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.runtime.EventSink as CoreEventSink
import es.wiyarmir.pizco.runtime.RunEvent as CoreRunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session as CoreSession
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.coroutineContext
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.SelectClause1
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The session, its admission state, its operations and its event delivery (spec §2.1 and §2.3).
 *
 * Nothing here blocks: `open` and every `start*` are non-suspending, launch the operation's own
 * coroutine into the session scope, and hand back a handle that awaits an outcome or cancels the
 * coroutine. No coroutine type reaches an exported signature.
 */

/**
 * The cancellation cause `close()` attaches, and the only thing that distinguishes a handle the
 * session closed (`CLOSED`) from one the caller cancelled (`CANCELLED`). It is read by
 * [Operation.bind]'s completion handler, which runs whether or not the operation's body ever did.
 */
private class ClosedException : CancellationException("session closed")

/** `close()`'s cause survives as itself or as the cause of the coroutine's own cancellation. */
private fun Throwable?.isClose(): Boolean =
  this is ClosedException || this?.cause is ClosedException

/** How an operation's coroutine ended when its body did not produce an outcome itself. */
internal enum class OperationEnd {
  CLOSED,
  CANCELLED,
}

private enum class AdmissionState {
  OPEN,
  CLOSING,
  CLOSED,
}

/**
 * The part every operation handle shares: one [CompletableDeferred] outcome, the coroutine that
 * fills it, and the completion handler that fills it when the coroutine never got that far.
 *
 * The deferred's **first** completion wins, so a body that produced an outcome keeps it even if a
 * cancellation arrives in the same breath, and a cancellation is only ever reported for an
 * operation that produced nothing.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class Operation<T>(
  /** This operation's late-completion counter (R-86); the session binds the bridges to it. */
  val counter: LateCompletionCounter,
  private val terminal: (OperationEnd) -> T,
) {
  private val outcome = CompletableDeferred<T>()
  private val jobRef = AtomicReference<Job?>(null)

  /** Runs once when the coroutine ends, whatever ended it; a run closes its event channel here. */
  var onFinished: () -> Unit = {}

  private val previousBinding = AtomicReference<LateCompletionCounter?>(null)
  private val bound = AtomicBoolean(false)

  /**
   * Makes this operation's counter the one every bridge increments through, remembering the binding
   * it replaced (R-86).
   */
  fun bindCounter(session: LateCompletionCounter) {
    previousBinding.store(session.bindTo(counter))
    bound.store(true)
  }

  /**
   * Puts back the binding this operation replaced, so a completion arriving after it finished is
   * not counted on it. A later operation that bound in the meantime keeps its own binding.
   */
  fun restoreCounter(session: LateCompletionCounter) {
    if (bound.load()) session.unbind(counter, previousBinding.load())
  }

  /**
   * Registers the completion handler **outside** the body, so an operation cancelled before its
   * body ran still publishes an outcome.
   */
  fun bind(job: Job) {
    jobRef.store(job)
    job.invokeOnCompletion { cause ->
      when {
        outcome.isCompleted -> {}
        cause.isClose() -> outcome.complete(terminal(OperationEnd.CLOSED))
        cause is CancellationException -> outcome.complete(terminal(OperationEnd.CANCELLED))
        cause != null -> outcome.completeExceptionally(cause)
        // Unreachable: an admitted body completes the deferred before it returns. Completing it
        // anyway is what keeps a Swift `await` from hanging if that ever stops being true.
        else -> outcome.complete(terminal(OperationEnd.CANCELLED))
      }
      onFinished()
    }
  }

  fun complete(value: T): Boolean = outcome.complete(value)

  fun completeEnd(end: OperationEnd): Boolean = outcome.complete(terminal(end))

  /**
   * The outcome if it is already known, without suspending; null while it is not, and null when the
   * operation completed exceptionally. A released stream therefore ends silently after such a
   * failure, while [await] rethrows it (R-111).
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  fun completedOrNull(): T? =
    if (!outcome.isCompleted) null else runCatching { outcome.getCompleted() }.getOrNull()

  /** Selects on the outcome, for a caller that must also watch something else. */
  val onOutcome: SelectClause1<T>
    get() = outcome.onAwait

  fun cancel() {
    jobRef.load()?.cancel()
  }

  suspend fun await(): T = outcome.await()
}

/** The handle of one [SessionHandle.open]. */
public class OpenHandle internal constructor() {
  internal val operation: Operation<OpenOutcome> =
    Operation(LateCompletionCounter()) { end ->
      OpenOutcome(
        kind =
          when (end) {
            OperationEnd.CLOSED -> OpenOutcomeKind.CLOSED
            OperationEnd.CANCELLED -> OpenOutcomeKind.CANCELLED
          },
        snapshot = null,
        error = null,
        lateCompletions = 0,
      )
    }

  public suspend fun await(): OpenOutcome = operation.await()

  /** Idempotent; an operation that already completed keeps its outcome. */
  public fun cancel() {
    operation.cancel()
  }
}

/** The handle of one [SessionHandle.startReconcile]. */
public class ReconcileHandle internal constructor() {
  internal val operation: Operation<ReconcileOutcome> =
    Operation(LateCompletionCounter()) { end ->
      ReconcileOutcome(
        kind =
          when (end) {
            OperationEnd.CLOSED -> ReconcileOutcomeKind.CLOSED
            OperationEnd.CANCELLED -> ReconcileOutcomeKind.CANCELLED
          },
        snapshot = null,
        error = null,
        message = null,
        lateCompletions = 0,
      )
    }

  public suspend fun await(): ReconcileOutcome = operation.await()

  /** Idempotent; an operation that already completed keeps its outcome. */
  public fun cancel() {
    operation.cancel()
  }
}

/**
 * The handle of one run (`startRun`, `startResume`, `startRecover`), and its event stream.
 *
 * The terminal outcome lives apart from the events: [await] returns it however many events were
 * consumed, and a full event buffer never delays completion or cancellation (spec §2.3).
 */
@OptIn(ExperimentalAtomicApi::class)
public class RunHandle internal constructor(internal val pull: Boolean) {
  internal val events: Channel<Event> = Channel(EVENT_BUFFER)
  private val drainJob = AtomicReference<Job?>(null)
  private val drainScope = AtomicReference<CoroutineScope?>(null)
  private val runIdRef = AtomicReference<String?>(null)
  private val detachedNote = AtomicReference<String?>(null)
  private val callbackFailure = AtomicReference<String?>(null)
  private val finishedDelivered = AtomicBoolean(false)
  /** Completed by [releaseEvents]; what frees a read parked on an outcome that is still to come. */
  private val released = CompletableDeferred<Unit>()
  private val counter = LateCompletionCounter()

  internal val operation: Operation<RunOutcome> =
    Operation(counter) { end ->
      RunOutcome(
        kind =
          when (end) {
            OperationEnd.CLOSED -> RunOutcomeKind.CLOSED
            OperationEnd.CANCELLED -> RunOutcomeKind.CANCELLED
          },
        runId = runIdRef.load(),
        text = null,
        question = null,
        pendingConfirmation = null,
        exhaustedLimit = null,
        failure = null,
        recovery = null,
        usage = null,
        hostCallbackFailure = callbackFailure.load(),
        sinkDetached = detachedNote.load(),
        lateCompletions = counter.value,
      )
    }

  /**
   * Core's id for this run, known as soon as core emits its first event; null until then, and null
   * for good on a run core never started (spec §2.2).
   */
  public val runId: String?
    get() = runIdRef.load()

  /** The terminal outcome. Returns whatever the run reached, including `CANCELLED`/`CLOSED`. */
  public suspend fun await(): RunOutcome = operation.await()

  /** Cancels the run. Idempotent; a run that already completed keeps its outcome. */
  public fun cancel() {
    operation.cancel()
  }

  /**
   * The next event, or null when there are none left.
   *
   * Buffered events first, in core order; then, once the channel is closed and the outcome is
   * known, one synthesised [EventKind.RUN_FINISHED] carrying it; then null forever. On a push run
   * (one started with an [EventSink]) only the `RUN_FINISHED` is returned: the events went to the
   * sink.
   *
   * A read parked here when [releaseEvents] lands ends promptly: it yields the `RUN_FINISHED` if
   * the outcome was already known at that moment, and null otherwise (R-111). The run is untouched
   * either way; [await] remains the way to obtain its outcome.
   */
  public suspend fun nextEvent(): Event? {
    if (pull) {
      val received = events.receiveCatching().getOrNull()
      if (received != null) return received
    }
    // The outcome is awaited *before* the flag is claimed: a caller cancelled while waiting here
    // has delivered nothing, and the next call must still be able to deliver the terminal event.
    val outcome = awaitOutcomeOrRelease() ?: return null
    if (!finishedDelivered.compareAndSet(false, true)) return null
    return finishedEvent(outcome)
  }

  /**
   * The outcome, or null if the stream was released before it was known.
   *
   * The release branch reads the outcome rather than assuming it is absent: a release racing a
   * completion still hands the terminal event over, which is what keeps `RUN_FINISHED` deliverable
   * exactly once whichever of the two the `select` happened to pick.
   */
  private suspend fun awaitOutcomeOrRelease(): RunOutcome? =
    if (released.isCompleted) operation.completedOrNull()
    else
      select {
        operation.onOutcome { it }
        released.onJoin { operation.completedOrNull() }
      }

  /**
   * Stops event delivery and drops whatever is buffered, **without** cancelling the run: leaving
   * the stream is not cancelling (spec §2.3). [await] still returns the outcome.
   *
   * A [nextEvent] already parked on the outcome returns as soon as this lands, with the synthesised
   * `RUN_FINISHED` if the outcome was known by then and null otherwise (R-111).
   */
  public fun releaseEvents() {
    closeEvents()
    released.complete(Unit)
  }

  /** Closes the stream and drops the buffer; the producer's next send is refused, not cancelled. */
  internal fun closeEvents() {
    events.close()
    while (events.tryReceive().isSuccess) {
      // Drain: a released or detached stream keeps nothing.
    }
  }

  internal fun noteRunId(id: String?) {
    if (id != null) runIdRef.compareAndSet(null, id)
  }

  internal fun noteDetached(millis: Long) {
    detachedNote.compareAndSet(null, "consumer stalled for $millis ms")
  }

  internal fun noteDrainStalled(millis: Long) {
    detachedNote.compareAndSet(null, "consumer stalled during drain for $millis ms")
  }

  /** True once this run's stream was detached from a stalled consumer. */
  internal val detached: Boolean
    get() = detachedNote.load() != null

  /**
   * Ends event delivery for good.
   *
   * A **pull** stream keeps what it already buffered: the consumer that never came back may still
   * read it after `await()`. A **push** stream drops it and stops its drain at once - the sink has
   * been declared stalled, so feeding it the rest of the buffer is exactly what the detach is
   * supposed to stop, and the run must not wait on it to publish its outcome.
   */
  internal fun detachStream() {
    if (pull) {
      events.close()
    } else {
      closeEvents()
      cancelDrain()
    }
  }

  /**
   * The drain runs in a scope of its own, deliberately outside both the run's job and the session's
   * (spec §2.3): a host `onEvent` that blocks its thread cannot be cancelled by anyone, so neither
   * this run's completion nor `close()` may wait on it.
   */
  internal fun attachDrain(scope: CoroutineScope, job: Job) {
    drainScope.store(scope)
    drainJob.store(job)
  }

  private fun cancelDrain() {
    drainScope.load()?.cancel()
  }

  /**
   * Ends the stream and the drain, whatever ended the run. A cancelled or closed run keeps its
   * buffer for a pull consumer, exactly as a completed one does; a push run has no reader left.
   */
  internal fun detachDrainAndClose() {
    events.close()
    cancelDrain()
  }

  /**
   * Waits for the push drain to hand the buffered events to the sink after the run ended.
   *
   * The budget is [DRAIN_BUDGET_MILLIS], fixed and independent of the run's wall deadline: a run
   * that ended *because* its wall deadline elapsed has nothing left of it, and bounding the drain
   * by that would cut a perfectly healthy sink off mid-buffer and blame it for a stall of zero
   * milliseconds. A sink already detached by a mid-run stall is not drained at all — it has been
   * told the stream is over.
   *
   * A host `onEvent` that never returns blocks a thread, which nothing can cancel, so on expiry the
   * drain is abandoned and the terminal outcome is published without it, with the real elapsed time
   * in the note.
   */
  internal suspend fun awaitDrain() {
    val job = drainJob.load() ?: return
    if (detached) return
    val started = TimeSource.Monotonic.markNow()
    if (withTimeoutOrNull(DRAIN_BUDGET_MILLIS) { job.join() } == null) {
      noteDrainStalled(started.elapsedNow().inWholeMilliseconds)
      cancelDrain()
    }
  }

  internal fun noteCallbackFailure(failure: Throwable) {
    callbackFailure.compareAndSet(
      null,
      "${failure::class.simpleName ?: "exception"}: ${failure.message ?: "no message"}",
    )
  }

  /** Attaches what only the bridge knows to the outcome core produced. */
  internal fun withBridge(outcome: RunOutcome): RunOutcome =
    outcome
      .withBridge(
        lateCompletions = counter.value,
        sinkDetached = detachedNote.load(),
        hostCallbackFailure = callbackFailure.load(),
      )
      .also { noteRunId(it.runId) }
}

/**
 * A Swift-owned session (spec §2.1). Create it with `Pizco.createSession`; close it with [close].
 *
 * Admission is `OPEN → CLOSING → CLOSED` behind one coroutine [Mutex]. `open` and every `start*`
 * are non-suspending: they launch the operation's coroutine into the session scope, and *that*
 * coroutine takes the guard, decides admission, releases it and only then calls core. The guard is
 * never held across a core call, a host call or a join, so nothing a host does can stall admission.
 *
 * The session owns its scope (`SupervisorJob` + a dispatcher) and every operation and subscription
 * is a child of it. Adapters and stores are caller-owned: a session never closes them.
 */
@OptIn(ExperimentalAtomicApi::class)
public class SessionHandle
internal constructor(
  private val session: CoreSession,
  /** The session-level counter every bridge is bound to; rebound per operation (R-86). */
  private val counters: LateCompletionCounter,
  private val wallDeadlineMillis: Long,
  private val dispatcher: CoroutineDispatcher,
) {
  internal constructor(
    session: CoreSession,
    counters: LateCompletionCounter,
    wallDeadlineMillis: Long,
  ) : this(session, counters, wallDeadlineMillis, Dispatchers.Default)

  private val job = SupervisorJob()
  private val scope = CoroutineScope(job + dispatcher)
  private val admission = Mutex()
  /** Guarded by [admission]; read nowhere else. */
  private var state = AdmissionState.OPEN

  public val id: String
    get() = session.id.value

  /**
   * Loads or creates the durable state and normalises an interrupted run; starts no execution.
   *
   * It takes core's run lock, which does not queue, so a `start*` overlapping it is answered
   * [RunOutcomeKind.BUSY] rather than made to wait (R-119, R-145).
   */
  public fun open(): OpenHandle {
    val handle = OpenHandle()
    // The completion path that publishes the outcome is also where the counter binding goes back.
    handle.operation.onFinished = { handle.operation.restoreCounter(counters) }
    val job = scope.launch {
      if (!admit()) {
        handle.operation.completeEnd(OperationEnd.CLOSED)
        return@launch
      }
      handle.operation.bindCounter(counters)
      val late = handle.operation.counter
      val outcome =
        catch({
          when (val result = session.open()) {
            is Either.Right ->
              OpenOutcome(OpenOutcomeKind.OPENED, result.value.toFacade(), null, late.value)
            is Either.Left ->
              result.value.toStoreError().let {
                OpenOutcome(it.toOpenOutcomeKind(), null, it, late.value)
              }
          }
        }) { failure ->
          OpenOutcome(
            OpenOutcomeKind.STORE_ERROR,
            null,
            StoreError(StoreErrorKind.IO, failure.describe(), null),
            late.value,
          )
        }
      handle.operation.complete(outcome)
    }
    handle.operation.bind(job)
    return handle
  }

  public fun startRun(text: String, sink: EventSink?): RunHandle =
    startRun(sink) { events -> session.send(text, events) }

  /**
   * A run whose user message is ordered [parts]: text and images. Empty [parts], or an image part
   * core would refuse, is `FAILED(invalid_argument)` without reaching core. An image the adapter
   * does not take, one over a limit, or one the image source cannot serve exactly as declared fails
   * the run before any store access, with `unsupported_input`, `image_limit_exceeded`,
   * `image_unavailable` or `image_digest_mismatch`.
   */
  public fun startRun(parts: List<HostUserPart>, sink: EventSink?): RunHandle =
    when (val core = parts.toCore()) {
      is Either.Left -> startRun(sink, core.value) { error("refused before core") }
      is Either.Right -> startRun(sink) { events -> session.send(core.value, events) }
    }

  public fun startResume(decision: ConfirmationDecision, sink: EventSink?): RunHandle =
    startRun(sink) { events -> session.resume(decision.toCore(), events) }

  /**
   * A [resolution] missing the field its kind owes never reaches core: the run is refused as
   * `FAILED(invalid_argument)`, which is the run vocabulary's equivalent of
   * `INVALID_ARGUMENT` - [RunOutcomeKind] has no such kind, and adding one would change the
   * exported enum's shape.
   */
  public fun startRecover(
    actionKey: String,
    resolution: RecoveryResolution,
    sink: EventSink?,
  ): RunHandle =
    startRun(sink, resolution.invalidReason()) { events ->
      session.recover(ActionKey(actionKey), resolution.toCore(), events)
    }

  /**
   * Resolves a write barrier left by a run that already finished. [RecoveryResolutionKind.ABORT] is
   * not a resolution here and is refused as [ReconcileOutcomeKind.INVALID_ARGUMENT] without calling
   * core, which would otherwise `require`.
   */
  public fun startReconcile(actionKey: String, resolution: RecoveryResolution): ReconcileHandle {
    val handle = ReconcileHandle()
    handle.operation.onFinished = { handle.operation.restoreCounter(counters) }
    val job = scope.launch {
      if (!admit()) {
        handle.operation.completeEnd(OperationEnd.CLOSED)
        return@launch
      }
      val invalid =
        if (resolution.kind == RecoveryResolutionKind.ABORT) {
          "reconcile does not accept RecoveryResolution.ABORT"
        } else {
          resolution.invalidReason()
        }
      if (invalid != null) {
        handle.operation.complete(
          ReconcileOutcome(ReconcileOutcomeKind.INVALID_ARGUMENT, null, null, invalid, 0)
        )
        return@launch
      }
      handle.operation.bindCounter(counters)
      val late = handle.operation.counter
      val outcome =
        catch({
          when (val result = session.reconcile(ActionKey(actionKey), resolution.toCore())) {
            is Either.Right ->
              ReconcileOutcome(
                ReconcileOutcomeKind.RECONCILED,
                result.value.toFacade(),
                null,
                null,
                late.value,
              )
            is Either.Left -> result.value.toReconcileOutcome().withLate(late.value)
          }
        }) { failure ->
          ReconcileOutcome(
            ReconcileOutcomeKind.STORE_ERROR,
            null,
            StoreError(StoreErrorKind.IO, failure.describe(), null),
            failure.describe(),
            late.value,
          )
        }
      handle.operation.complete(outcome)
    }
    handle.operation.bind(job)
    return handle
  }

  /**
   * The authoritative state as it stands, without subscribing. Non-suspending and guard-free: a
   * host callback may call it from inside an event delivery, including while `close()` runs.
   */
  public fun currentSnapshot(): SessionSnapshot? = session.snapshots.value?.toFacade()

  /**
   * Observes the authoritative state: the current value, then every change, conflated. An observer
   * that throws is detached after the first throw and still receives
   * [SnapshotObserver.onCompleted].
   *
   * A subscription is admitted exactly as an operation is (R-112): its coroutine takes the guard,
   * and one issued once the session is no longer `OPEN` collects nothing and is completed at once.
   * [SnapshotObserver.onCompleted] is called from a completion handler registered on the job
   * **outside** the body, so it runs whether the body ran or not, and exactly once.
   */
  public fun observeSnapshots(observer: SnapshotObserver): Subscription {
    val subscription = Subscription()
    val completed = AtomicBoolean(false)
    val job = scope.launch {
      if (!admit()) return@launch
      session.snapshots.collect { snapshot ->
        val delivered =
          catch({
            observer.onSnapshot(snapshot?.toFacade())
            true
          }) {
            false
          }
        // Detaching is cancelling this subscription and nothing else; the completion handler
        // still tells the observer it is over.
        if (!delivered) coroutineContext.cancel(null)
      }
    }
    job.invokeOnCompletion {
      if (completed.compareAndSet(false, true)) catch({ observer.onCompleted() }) {}
    }
    subscription.attach(job)
    return subscription
  }

  /**
   * Closes the session in three steps (spec §2.1): the guard is taken to switch to `CLOSING`,
   * released for the cancelling and joining, and taken again to switch to `CLOSED`. So a `start*`
   * racing this either won admission before step 1 and is cancelled and joined in step 2, or loses
   * it and reports `CLOSED`; nothing waits on the guard while a host call runs.
   *
   * The scope itself is **not** cancelled, deliberately: a `start*` issued after this returns still
   * launches its coroutine, still takes the guard, and still reports `CLOSED` — which is an outcome
   * the host can read, where a dead scope would silently launch nothing and leave `await()`
   * hanging.
   *
   * Adapters and stores are the caller's and are never closed here.
   */
  public suspend fun close() {
    val proceed = admission.withLock {
      if (state != AdmissionState.OPEN) false
      else {
        state = AdmissionState.CLOSING
        true
      }
    }
    if (!proceed) return
    withContext(NonCancellable) {
      // Looped: an operation launched between the snapshot and the join is still cancelled and
      // joined, so no child is left running when this returns.
      while (true) {
        val children = job.children.toList()
        if (children.isEmpty()) break
        children.forEach { it.cancel(ClosedException()) }
        children.forEach { it.join() }
      }
    }
    admission.withLock { state = AdmissionState.CLOSED }
  }

  /** Test hook: holds the admission guard for the duration of [block], contending every start. */
  internal suspend fun <T> withAdmissionHeld(block: suspend () -> T): T = admission.withLock {
    block()
  }

  /** Test hook: the admission state, read under the guard that protects it. */
  internal suspend fun admissionState(): String = admission.withLock { state.name }

  /** Test hook: operations and subscriptions still running. */
  internal val liveChildren: Int
    get() = job.children.count { it.isActive }

  private suspend fun admit(): Boolean = admission.withLock { state == AdmissionState.OPEN }

  private fun startRun(
    sink: EventSink?,
    invalid: String? = null,
    call: suspend (CoreEventSink) -> RunResult,
  ): RunHandle {
    val handle = RunHandle(pull = sink == null)
    // Runs on every path, including one that never reached the body: the stream always ends.
    handle.operation.onFinished = {
      handle.detachDrainAndClose()
      handle.operation.restoreCounter(counters)
    }
    val job = scope.launch {
      if (!admit()) {
        handle.operation.completeEnd(OperationEnd.CLOSED)
        return@launch
      }
      if (invalid != null) {
        // Refused before core, and named as such: `host_error` is for a host callback that threw.
        handle.operation.complete(invalidArgument(handle, invalid))
        return@launch
      }
      handle.operation.bindCounter(counters)
      val events = ChannelEventSink(handle, wallDeadlineMillis)
      // A scope of the drain's own, outside this run and outside the session: a host `onEvent`
      // that blocks its thread cannot be cancelled by anyone, and neither this run's completion nor
      // `close()` may wait on it. The handle cancels that scope on every terminal path.
      if (sink != null) {
        val drainScope = CoroutineScope(SupervisorJob() + dispatcher)
        handle.attachDrain(drainScope, drainScope.launch { drain(handle, sink) })
      }
      val result = catch({ call(events).toOutcome() }) { failure -> hostFailure(handle, failure) }
      // The outcome is published even if a close() lands right here: the deferred's first
      // completion wins, and waiting on the drain first - but only for what is left of the stall
      // budget - is what makes a throwing push sink's failure part of the outcome rather than a
      // race with it.
      withContext(NonCancellable) {
        handle.events.close()
        handle.awaitDrain()
        handle.operation.complete(handle.withBridge(result))
      }
    }
    handle.operation.bind(job)
    return handle
  }

  private fun invalidArgument(handle: RunHandle, message: String): RunOutcome =
    failedRun(handle, RunFailure("invalid_argument", message))

  private fun hostFailure(handle: RunHandle, failure: Throwable): RunOutcome =
    failedRun(handle, RunFailure("host_error", failure.describe()))

  private fun failedRun(handle: RunHandle, failure: RunFailure): RunOutcome =
    RunOutcome(
      kind = RunOutcomeKind.FAILED,
      runId = handle.runId,
      text = null,
      question = null,
      pendingConfirmation = null,
      exhaustedLimit = null,
      failure = failure,
      recovery = null,
      usage = null,
      hostCallbackFailure = null,
      sinkDetached = null,
      lateCompletions = 0,
    )
}

private fun Throwable.describe(): String =
  "${this::class.simpleName ?: "exception"}: ${message ?: "no message"}"

/**
 * Delivers a push run's events to its sink, one at a time, waiting for each call to return - so a
 * slow sink applies backpressure exactly as a slow puller does. The first throw detaches the sink:
 * the stream is closed and dropped, the run continues, and the outcome names the exception.
 */
private suspend fun drain(handle: RunHandle, sink: EventSink) {
  while (true) {
    val event = handle.events.receiveCatching().getOrNull() ?: return
    // A sink declared stalled is not fed the rest of the buffer, whatever is still in it.
    if (handle.detached) return
    val delivered =
      catch({
        sink.onEvent(event)
        true
      }) { failure ->
        handle.noteCallbackFailure(failure)
        false
      }
    if (!delivered) {
      handle.closeEvents()
      return
    }
  }
}

/**
 * How long a push sink is given, after the run ended, to take the events still in the buffer (spec
 * §2.3). Fixed rather than a slice of the wall deadline, because the commonest reason a run ends
 * with a full buffer is that the deadline is gone.
 */
internal const val DRAIN_BUDGET_MILLIS: Long = 2_000

/**
 * How long the facade waits for the consumer, out of what is left of the run's wall deadline.
 *
 * Not all of it, but **half**: core wraps this very `emit` in `withTimeoutOrNull(remainingWall)`
 * and turns *its* timeout into `Exhausted(WALL_DEADLINE)`, ending the run. The facade has to win
 * that race for a stalled consumer to be detached and the run to continue to its natural end, which
 * is what spec §2.3 asks; a margin measured in milliseconds does not survive a loaded machine (the
 * two timers were observed landing within 2 ms of each other), and half the remaining budget does.
 * Successive stalls halve what is left, which is the right shape: a consumer that keeps stalling
 * gets less and less patience, and the run keeps its own deadline.
 */
private fun stallBound(remaining: Long): Long = remaining / 2

/**
 * The core `EventSink` of one run: it maps each core event and sends it into the run's bounded
 * channel, so a consumer that does not drain slows the run down instead of growing memory.
 *
 * The wait is bounded by what is left of the run's wall deadline. On timeout the sink is
 * **detached**: the stream is closed and dropped, later events are skipped, and the outcome carries
 * `sinkDetached`. `RunFinished` is never forwarded - the terminal outcome is not an event.
 */
private class ChannelEventSink(
  private val handle: RunHandle,
  private val wallDeadlineMillis: Long,
) : CoreEventSink {
  private val started = TimeSource.Monotonic.markNow()
  private var detached = false

  override suspend fun emit(event: CoreRunEvent) {
    if (detached) return
    val facade = event.toFacade() ?: return
    handle.noteRunId(facade.runId)
    val bound = remainingBound()
    if (bound <= 0L) {
      // The run's own deadline is gone, not the consumer's patience: core's deadline handling ends
      // the run, and calling that a consumer stall would blame the wrong side.
      detached = true
      handle.detachStream()
      return
    }
    val sent =
      withTimeoutOrNull(bound) {
        try {
          handle.events.send(facade)
          true
        } catch (_: ClosedSendChannelException) {
          // The consumer released the stream, or a push sink was detached: stop producing
          // events. The run itself is untouched.
          false
        }
      }
    when (sent) {
      null -> stall(bound)
      false -> detached = true
      else -> {}
    }
  }

  /** Detaches the stream: what that means for the buffer is [RunHandle.detachStream]'s call. */
  private fun stall(millis: Long) {
    detached = true
    handle.noteDetached(millis)
    handle.detachStream()
  }

  /** What is left of this run's stall budget; zero once the wall deadline is gone. */
  fun remainingBound(): Long =
    stallBound(wallDeadlineMillis - started.elapsedNow().inWholeMilliseconds).coerceAtLeast(0L)
}
