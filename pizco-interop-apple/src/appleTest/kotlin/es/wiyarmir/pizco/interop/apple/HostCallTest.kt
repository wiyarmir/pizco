package es.wiyarmir.pizco.interop.apple

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/** A token that only records how often it was cancelled. */
private class CountingToken : HostCancelToken {
  var cancellations: Int = 0
    private set

  override fun cancel() {
    cancellations++
  }
}

/**
 * The start / completion / cancel-token handshake (spec §2.4): exactly one of the completion and
 * the cancellation decides the call, cancellation reaches the token in either arrival order, and
 * every completion that arrives after the decision is counted rather than acted on.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HostCallTest {

  @Test
  fun aCompletionThatArrivesFirstDecidesTheCall() = runTest {
    val counter = LateCompletionCounter()
    val token = CountingToken()

    val value =
      hostCall<String>(counter) { resume ->
        resume(HostResult.Value("done"))
        token
      }

    assertEquals("done", value)
    assertEquals(0, counter.value)
    assertEquals(0, token.cancellations, "a decided call must not cancel its token")
  }

  @Test
  fun cancellationWinsAndCancelsTheTokenExactlyOnce() = runTest {
    val counter = LateCompletionCounter()
    val token = CountingToken()
    var caught: Throwable? = null

    val job = launch {
      try {
        hostCall<String>(counter) { token }
      } catch (e: CancellationException) {
        caught = e
        throw e
      }
    }
    runCurrent()
    job.cancelAndJoin()

    assertIs<CancellationException>(caught)
    assertEquals(1, token.cancellations)
    assertEquals(0, counter.value)
  }

  @Test
  fun aTokenHandedBackAfterTheCancellationIsCancelledOnArrival() = runTest {
    val counter = LateCompletionCounter()
    val token = CountingToken()
    var job: Job? = null

    job = launch {
      hostCall<String>(counter) {
        // The cancellation lands while `start` is still running, i.e. before the token exists.
        job!!.cancel()
        assertEquals(0, token.cancellations, "nothing can have seen this token yet")
        token
      }
    }
    runCurrent()
    job.join()

    assertEquals(1, token.cancellations)
  }

  @Test
  fun aCompletionAfterCancellationIsCountedAndIgnored() = runTest {
    val counter = LateCompletionCounter()
    val token = CountingToken()
    var late: ((HostResult<String>) -> Unit)? = null

    val job = launch {
      hostCall<String>(counter) { resume ->
        late = resume
        token
      }
    }
    runCurrent()
    job.cancelAndJoin()

    assertEquals(0, counter.value)
    val resume = late!!
    resume(HostResult.Value("committed anyway"))
    assertEquals(1, counter.value, "the completion that lost to the cancellation is counted")
    resume(HostResult.Value("and again"))
    assertEquals(2, counter.value)
    assertEquals(1, token.cancellations)
  }

  @Test
  fun aSecondCompletionAfterTheFirstIsCounted() = runTest {
    val counter = LateCompletionCounter()
    var second: ((HostResult<String>) -> Unit)? = null

    val value =
      hostCall<String>(counter) { resume ->
        resume(HostResult.Value("first"))
        second = resume
        null
      }
    assertEquals("first", value)
    assertEquals(0, counter.value)

    second!!(HostResult.Value("second"))

    assertEquals(1, counter.value)
  }

  @Test
  fun aHostDeclaredCancellationPropagatesAsCancellationException() = runTest {
    val counter = LateCompletionCounter()

    assertFailsWith<CancellationException> {
      hostCall<String>(counter) { resume ->
        resume(HostResult.Cancelled)
        null
      }
    }
    assertEquals(0, counter.value)
  }

  @Test
  fun aHostFailurePropagatesTheThrowable() = runTest {
    val counter = LateCompletionCounter()

    val failure =
      assertFailsWith<IllegalArgumentException> {
        hostCall<String>(counter) { resume ->
          resume(HostResult.Failure(IllegalArgumentException("bad output")))
          null
        }
      }

    assertEquals("bad output", failure.message)
  }

  @Test
  fun aNullTokenIsAcceptedAndCancellationStillPropagates() = runTest {
    val counter = LateCompletionCounter()
    var caught: Throwable? = null

    val job = launch {
      try {
        hostCall<String>(counter) { null }
      } catch (e: CancellationException) {
        caught = e
        throw e
      }
    }
    runCurrent()
    job.cancelAndJoin()

    assertIs<CancellationException>(caught)
  }
}
