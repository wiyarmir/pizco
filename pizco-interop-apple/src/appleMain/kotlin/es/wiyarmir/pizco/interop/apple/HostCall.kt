package es.wiyarmir.pizco.interop.apple

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * The host's handle on a call that is still running (spec §2.4). Every host interface method that
 * may take time is start / completion / cancel token, never a bare `suspend` method Swift cannot
 * cancel: [cancel] is what the Kotlin side calls when its coroutine is cancelled.
 *
 * [cancel] is invoked at most once per call and may arrive on any thread. It is advisory: a host
 * that ignores it is bounded by core's own deadline, and a completion arriving after the
 * cancellation is counted (see [LateCompletionCounter]) and otherwise ignored.
 */
public interface HostCancelToken {
  public fun cancel()
}

/**
 * Counts completions that arrived after their call had already been decided — a Swift write that
 * commits after cancellation, or a completion invoked twice. Core recorded nothing for them; the
 * count is what the facade reports so a host can see that it happened (spec §2.4).
 *
 * **One counter per run (R-86).** The four bridges (tools, store, policy, host adapter) each own
 * one, created when the bridge is, and `Pizco.createSession` binds all four to the session's
 * counter, which the session handle in turn binds to a fresh counter before every operation. So an
 * increment made by any bridge lands on the counter of the operation that is running, and
 * `RunOutcome.lateCompletions` reports that operation's count. An unbound counter — a bridge used
 * without a session, as the bridge tests do — counts on itself.
 *
 * The chain is at most bridge → session → operation deep, and [bindTo] is the only thing that
 * changes it.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class LateCompletionCounter {
  private val count = AtomicInt(0)
  private val delegate = AtomicReference<LateCompletionCounter?>(null)

  fun increment() {
    val target = delegate.load()
    if (target != null) target.increment() else count.addAndFetch(1)
  }

  val value: Int
    get() = delegate.load()?.value ?: count.load()

  /**
   * Points every later increment (and every read) at [target], and returns the binding it replaced
   * so the caller can put it back. Passing null unbinds. Only the facade's own wiring calls this: a
   * bridge handed to a session is bound to it for the rest of its life, so a registry or adapter
   * shared by two sessions reports on the last one to bind it.
   */
  fun bindTo(target: LateCompletionCounter?): LateCompletionCounter? = delegate.exchange(target)

  /**
   * Puts [previous] back, but only while [current] is still the binding this counter carries: an
   * operation that started after this one has already taken over and its binding stands.
   */
  fun unbind(current: LateCompletionCounter, previous: LateCompletionCounter?) {
    delegate.compareAndSet(current, previous)
  }
}

/**
 * What a host completion callback carries back to [hostCall]. Never crosses the export boundary.
 */
internal sealed interface HostResult<out T> {
  class Value<T>(val value: T) : HostResult<T>

  /** The host declared the call cancelled; the caller sees a genuine [CancellationException]. */
  data object Cancelled : HostResult<Nothing>

  /** The host handed back something the bridge could not use (e.g. unparseable output JSON). */
  class Failure(val error: Throwable) : HostResult<Nothing>
}

/**
 * Bridges one start / completion / cancel-token host call into a cancellable suspend function.
 *
 * Exactly one of the completion and the coroutine's cancellation wins, decided by a single atomic
 * flag; every later completion is counted on [counter] and dropped. Cancellation cancels the token,
 * including when the token is only handed back after the cancellation happened. `T` is fine here
 * because this function is `internal`: nothing generic reaches the generated header.
 *
 * [onUndelivered] receives a value the caller will never see: one that arrived late, or one whose
 * resumption a cancellation overtook before the coroutine ran again. A value that owns something
 * (an opened image reader) releases it there; the default drops it.
 */
@OptIn(ExperimentalAtomicApi::class)
internal suspend fun <T> hostCall(
  counter: LateCompletionCounter,
  onUndelivered: (T) -> Unit = {},
  start: (resume: (HostResult<T>) -> Unit) -> HostCancelToken?,
): T = suspendCancellableCoroutine { continuation ->
  val decided = AtomicBoolean(false)
  val slot = CancelTokenSlot()

  continuation.invokeOnCancellation {
    // Cancellation counts as a decision: a completion racing in after it is late, not the winner.
    decided.compareAndSet(false, true)
    slot.cancel()
  }

  val resume: (HostResult<T>) -> Unit = { result ->
    if (!decided.compareAndSet(false, true)) {
      counter.increment()
      if (result is HostResult.Value) onUndelivered(result.value)
    } else {
      when (result) {
        is HostResult.Value ->
          continuation.resume(result.value) { _, value, _ -> onUndelivered(value) }
        is HostResult.Cancelled ->
          continuation.resumeWithException(CancellationException("host call cancelled"))
        is HostResult.Failure -> continuation.resumeWithException(result.error)
      }
    }
  }

  slot.install(start(resume))
}

/**
 * Holds the token between `start` returning it and the coroutine being cancelled, in either order,
 * and guarantees [HostCancelToken.cancel] runs at most once.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class CancelTokenSlot {
  private val cancelRequested = AtomicBoolean(false)
  private val token = AtomicReference<HostCancelToken?>(null)

  fun install(value: HostCancelToken?) {
    if (value == null) return
    token.store(value)
    // Re-read after the store: a cancellation that ran before the store saw no token, so this
    // side must cancel it on arrival.
    if (cancelRequested.load()) token.exchange(null)?.cancel()
  }

  fun cancel() {
    cancelRequested.store(true)
    token.exchange(null)?.cancel()
  }
}
