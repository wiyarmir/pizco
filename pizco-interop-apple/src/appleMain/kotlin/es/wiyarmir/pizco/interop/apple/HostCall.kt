package es.wiyarmir.pizco.interop.apple

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.resume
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
 */
@OptIn(ExperimentalAtomicApi::class)
internal class LateCompletionCounter {
  private val count = AtomicInt(0)

  fun increment() {
    count.addAndFetch(1)
  }

  val value: Int
    get() = count.load()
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
 */
@OptIn(ExperimentalAtomicApi::class)
internal suspend fun <T> hostCall(
  counter: LateCompletionCounter,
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
    } else {
      when (result) {
        is HostResult.Value -> continuation.resume(result.value)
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
