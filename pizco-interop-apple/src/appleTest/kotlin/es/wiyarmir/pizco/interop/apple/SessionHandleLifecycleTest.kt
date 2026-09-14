package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private val ONE = buildJsonObject { put("a", JsonPrimitive(1)) }

private suspend fun sleep(millis: Long) = withContext(Dispatchers.Default) { delay(millis) }

/**
 * `runTest`'s own `withTimeout` counts virtual time, which never advances while the session's
 * coroutines work on a real dispatcher; this one bounds real time.
 */
private suspend fun <T> withRealTimeout(millis: Long, block: suspend () -> T): T =
  withContext(Dispatchers.Default) { withTimeout(millis) { block() } }

/** A tool that starts, never completes and ignores its token, so the run cannot end by itself. */
private class HangingToolHandler : ToolHandler {
  val started: CompletableDeferred<Unit> = CompletableDeferred()

  override fun validate(inputJson: String): ValidationOutcome = ValidationOutcome(true, null)

  override fun operationKey(inputJson: String): String? = null

  override fun start(
    inputJson: String,
    context: ToolContext,
    completion: ToolCompletion,
  ): HostCancelToken? {
    started.complete(Unit)
    return null
  }
}

/** A tool that answers twice: the second completion is late and must be counted, not applied. */
private class DoubleCompletingToolHandler : ToolHandler {
  override fun validate(inputJson: String): ValidationOutcome = ValidationOutcome(true, null)

  override fun operationKey(inputJson: String): String? = null

  override fun start(
    inputJson: String,
    context: ToolContext,
    completion: ToolCompletion,
  ): HostCancelToken? {
    completion.succeed("""{"ok":true}""")
    completion.succeed("""{"ok":"again"}""")
    return null
  }
}

/**
 * Admission, cancellation and close (spec §2.1): the state machine, the races against `close()`,
 * the outcomes of operations that never reached core, and what `createSession` refuses.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionHandleLifecycleTest {

  @Test
  fun theStateMachineGoesOpenThenClosed() = runTest {
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter)

    assertEquals("OPEN", session.admissionState())
    assertEquals(RunOutcomeKind.COMPLETED, session.startRun("go", null).await().kind)

    session.close()

    assertEquals("CLOSED", session.admissionState())
    session.close() // idempotent
    assertEquals("CLOSED", session.admissionState())
  }

  @Test
  fun aStartLosingTheGuardToCloseReportsClosed() = runTest {
    val (adapter, scripted) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter)

    // The guard is contended deliberately: close() queues on it first, so when it is released the
    // run's admission reads CLOSING - which is the whole point of the guard.
    val run = session.withAdmissionHeld {
      val closing = async { session.close() }
      sleep(50)
      val run = session.startRun("go", null)
      sleep(50)
      run to closing
    }
    run.second.await()

    assertEquals(RunOutcomeKind.CLOSED, run.first.await().kind)
    assertEquals(0, scripted.requests.size, "core was never reached")
    assertEquals("CLOSED", session.admissionState())
  }

  @Test
  fun aStartWinningTheGuardIsCancelledAndJoinedByClose() = runTest {
    val (adapter, _) = scriptedAdapter(ScriptedStep.Hang)
    val session = handleOf(adapter)

    val pair = session.withAdmissionHeld {
      val run = session.startRun("go", null)
      sleep(50)
      val closing = async { session.close() }
      sleep(50)
      run to closing
    }
    pair.second.await()

    // The run was admitted before step 1, so close() cancelled and joined it: CLOSED, not
    // CANCELLED, because the cancellation carried close()'s own cause.
    assertEquals(RunOutcomeKind.CLOSED, pair.first.await().kind)
    assertEquals(0, session.liveChildren)
  }

  @Test
  fun aHundredUncontendedRacesLeaveNoLiveChild() = runTest {
    repeat(100) { iteration ->
      val (adapter, _) = scriptedAdapter(ScriptedStep.Hang)
      val session = handleOf(adapter, id = "race-$iteration")
      val run = session.startRun("go", null)
      val open = session.open()

      session.close()

      assertEquals(0, session.liveChildren, "iteration $iteration left a child running")
      val runKind = run.await().kind
      val openKind = open.await().kind
      // "Uncontended" is about the facade's admission guard, which no one holds here; core's own
      // run lock is still contended, because `open()` takes it and does not queue. So the run is
      // CLOSED - close() cancelled it before or inside core - unless the open reached core first,
      // and then core refuses the send as BUSY (R-119, R-145).
      assertTrue(
        runKind == RunOutcomeKind.CLOSED || runKind == RunOutcomeKind.BUSY,
        "iteration $iteration: run $runKind, open $openKind",
      )
      assertTrue(
        openKind == OpenOutcomeKind.CLOSED || openKind == OpenOutcomeKind.OPENED,
        "iteration $iteration: $openKind",
      )
    }
  }

  @Test
  fun anOpenInFlightIsCancelled() = runTest {
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter, store = HangingStoreHandler())

    val open = session.open()
    sleep(50)
    open.cancel()

    assertEquals(OpenOutcomeKind.CANCELLED, open.await().kind)
    session.close()
  }

  @Test
  fun aReconcileInFlightIsCancelled() = runTest {
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter, store = HangingStoreHandler())

    val reconcile =
      session.startReconcile(
        "k",
        RecoveryResolution(RecoveryResolutionKind.DID_NOT_HAPPEN, null, "nope"),
      )
    sleep(50)
    reconcile.cancel()

    assertEquals(ReconcileOutcomeKind.CANCELLED, reconcile.await().kind)
    session.close()
  }

  @Test
  fun reconcileRefusesAbortWithoutCallingCore() = runTest {
    val store = HangingStoreHandler()
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter, store = store)

    val outcome =
      session
        .startReconcile("k", RecoveryResolution(RecoveryResolutionKind.ABORT, null, null))
        .await()

    assertEquals(ReconcileOutcomeKind.INVALID_ARGUMENT, outcome.kind)
    assertContains(assertNotNull(outcome.message), "ABORT")
    assertEquals(0, store.loads, "core, and therefore the store, was never reached")
    session.close()
  }

  @Test
  fun aHandleCancelledBeforeItsBodyRanIsCancelledWithNoRunId() = runTest {
    val (adapter, scripted) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    // A dispatcher this test controls: nothing the session launches has run yet.
    val session = handleOf(adapter, dispatcher = StandardTestDispatcher(testScheduler))

    val run = session.startRun("go", null)
    run.cancel()
    runCurrent()
    val outcome = run.await()

    assertEquals(RunOutcomeKind.CANCELLED, outcome.kind)
    assertNull(outcome.runId, "core never assigned one")
    assertNull(run.runId)
    assertEquals(0, scripted.requests.size, "the adapter saw nothing")
    assertEquals(0, outcome.lateCompletions)
    // The outcome came from the completion handler registered outside the body, which never ran.
    assertEquals(EventKind.RUN_FINISHED, assertNotNull(run.nextEvent()).kind)
    assertNull(run.nextEvent())
    session.close()
  }

  @Test
  fun aCompletionRacingCancelKeepsTheCompletedOutcome() = runTest {
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter)

    val run = session.startRun("go", null)
    val outcome = run.await()
    run.cancel()

    assertEquals(RunOutcomeKind.COMPLETED, outcome.kind)
    assertEquals(RunOutcomeKind.COMPLETED, run.await().kind, "the first completion wins")
    session.close()
  }

  @Test
  fun everyOperationAfterCloseIsClosed() = runTest {
    val (adapter, scripted) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter)
    session.close()

    assertEquals(OpenOutcomeKind.CLOSED, session.open().await().kind)
    assertEquals(RunOutcomeKind.CLOSED, session.startRun("go", null).await().kind)
    assertEquals(
      RunOutcomeKind.CLOSED,
      session
        .startResume(ConfirmationDecision(ConfirmationDecisionKind.APPROVE, "k", null), null)
        .await()
        .kind,
    )
    assertEquals(
      RunOutcomeKind.CLOSED,
      session
        .startRecover(
          "k",
          RecoveryResolution(RecoveryResolutionKind.DID_NOT_HAPPEN, null, "no"),
          null,
        )
        .await()
        .kind,
    )
    assertEquals(
      ReconcileOutcomeKind.CLOSED,
      session
        .startReconcile("k", RecoveryResolution(RecoveryResolutionKind.DID_NOT_HAPPEN, null, "no"))
        .await()
        .kind,
    )
    assertEquals(0, scripted.requests.size)
  }

  @Test
  fun aPushSinkReadingTheSnapshotDuringCloseDoesNotDeadlock() = runTest {
    val tool = HangingToolHandler()
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.call("note", ONE, id = "a1"))
    val session = handleOf(adapter, registryOfBindings(toolBinding("note", ToolKind.WRITE, tool)))
    val snapshots = mutableListOf<SessionSnapshot?>()
    val sink =
      object : EventSink {
        override fun onEvent(event: Event) {
          snapshots += session.currentSnapshot()
        }
      }

    val run = session.startRun("go", sink)
    tool.started.await()

    // The guard is never held while joining, so a callback that reads the session cannot wedge it.
    withRealTimeout(20_000) { session.close() }

    assertEquals(RunOutcomeKind.CLOSED, run.await().kind)
    assertTrue(snapshots.isNotEmpty(), "the sink did run during the run")
    assertEquals(0, session.liveChildren)
  }

  @Test
  fun snapshotsAreObservedUntilTheSubscriptionOrTheSessionEnds() = runTest {
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter)
    val first = RecordingObserver()
    val second = RecordingObserver()

    val subscription = session.observeSnapshots(first)
    session.observeSnapshots(second)
    assertEquals(RunOutcomeKind.COMPLETED, session.startRun("go", null).await().kind)
    withRealTimeout(10_000) { while (first.snapshots.none { it != null }) sleep(5) }
    withRealTimeout(10_000) { while (second.snapshots.none { it != null }) sleep(5) }
    subscription.cancel()
    withRealTimeout(10_000) { while (first.completed == 0) sleep(5) }
    assertEquals(1, first.completed, "cancelling a subscription completes it")

    session.close()

    withRealTimeout(10_000) { while (second.completed == 0) sleep(5) }
    assertEquals(1, second.completed, "close() completes what is left")
    assertEquals(
      assertNotNull(session.currentSnapshot()).revision,
      assertNotNull(second.snapshots.filterNotNull().last()).revision,
    )
  }

  @Test
  fun aThrowingObserverIsDetachedAndStillCompleted() = runTest {
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter)
    val observer = RecordingObserver(throwOnFirst = true)

    session.observeSnapshots(observer)
    withRealTimeout(10_000) { while (observer.completed == 0) sleep(5) }
    assertEquals(RunOutcomeKind.COMPLETED, session.startRun("go", null).await().kind)
    sleep(50)

    assertEquals(1, observer.snapshots.size, "delivery stopped at the first throw")
    assertEquals(1, observer.completed)
    session.close()
  }

  @Test
  fun aSubscriptionAfterCloseIsCompletedOnceAndCollectsNothing() = runTest {
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    // A dispatcher this test controls: the subscription's coroutine runs only when told.
    val session = handleOf(adapter, dispatcher = StandardTestDispatcher(testScheduler))
    session.close()
    val observer = RecordingObserver()

    val subscription = session.observeSnapshots(observer)
    runCurrent()

    assertEquals(1, observer.completed, "a subscription that lost admission is completed once")
    assertTrue(observer.snapshots.isEmpty(), "and it collected nothing")
    assertEquals(0, session.liveChildren, "a refused subscription leaves no collector behind")
    subscription.cancel()
    runCurrent()
    assertEquals(1, observer.completed, "cancelling an ended subscription completes it no further")
    session.close()
  }

  @Test
  fun aSubscriptionCancelledBeforeItsBodyRanIsStillCompletedOnce() = runTest {
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter, dispatcher = StandardTestDispatcher(testScheduler))
    val observer = RecordingObserver()

    // Nothing the session launched has run yet, so `close()` cancels a body that never started.
    session.observeSnapshots(observer)
    session.close()
    runCurrent()

    assertEquals(1, observer.completed, "the completion handler runs whether the body did or not")
    assertTrue(observer.snapshots.isEmpty())
    assertEquals(0, session.liveChildren)
  }

  @Test
  fun lateCompletionsAreCountedOnTheRunThatCausedThem() = runTest {
    val (adapter, _) =
      scriptedAdapter(
        ScriptedModelAdapter.call("note", ONE, id = "a1"),
        ScriptedModelAdapter.text("first done"),
        ScriptedModelAdapter.text("second done"),
      )
    val session =
      handleOf(
        adapter,
        registryOfBindings(toolBinding("note", ToolKind.WRITE, DoubleCompletingToolHandler())),
      )

    val first = session.startRun("go", null).await()
    val second = session.startRun("again", null).await()

    assertEquals(RunOutcomeKind.COMPLETED, first.kind)
    assertEquals(1, first.lateCompletions, "the second succeed() was late")
    assertEquals(RunOutcomeKind.COMPLETED, second.kind)
    assertEquals(0, second.lateCompletions, "the count is per run, not cumulative")
    session.close()
  }

  @Test
  fun anOverlappingOpenGivesTheCounterBindingBack() = runTest {
    val tool = GatedToolHandler()
    val (adapter, _) =
      scriptedAdapter(
        ScriptedModelAdapter.call("note", ONE, id = "a1"),
        ScriptedModelAdapter.text("done"),
      )
    val session = handleOf(adapter, registryOfBindings(toolBinding("note", ToolKind.WRITE, tool)))

    val run = session.startRun("go", null)
    val completion = withRealTimeout(20_000) { tool.started.await() }
    // An `open()` in the middle of the run binds its own counter; when it finishes it must give the
    // run's binding back, or the run's own late completion would land on a finished open.
    val open = session.open()
    assertEquals(OpenOutcomeKind.OPENED, open.await().kind)

    completion.succeed("""{"ok":true}""")
    completion.succeed("""{"ok":"again"}""")
    val outcome = run.await()

    assertEquals(RunOutcomeKind.COMPLETED, outcome.kind)
    assertEquals(1, outcome.lateCompletions, "the late completion belongs to the run")
    assertEquals(0, open.await().lateCompletions, "and not to the open that overlapped it")
    session.close()
  }

  @Test
  fun recoverRefusesAResolutionMissingItsField() = runTest {
    val (adapter, scripted) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter)

    val outcome =
      session
        .startRecover("k", RecoveryResolution(RecoveryResolutionKind.SUCCEEDED, null, null), null)
        .await()

    assertEquals(RunOutcomeKind.FAILED, outcome.kind)
    val failure = assertNotNull(outcome.failure)
    assertEquals("invalid_argument", failure.code)
    assertContains(failure.message, "outputJson")
    assertEquals(0, scripted.requests.size, "core was never reached")
    session.close()
  }

  @Test
  fun reconcileRefusesAResolutionMissingItsField() = runTest {
    val store = HangingStoreHandler()
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val session = handleOf(adapter, store = store)

    val outcome =
      session
        .startReconcile("k", RecoveryResolution(RecoveryResolutionKind.DID_NOT_HAPPEN, null, null))
        .await()

    assertEquals(ReconcileOutcomeKind.INVALID_ARGUMENT, outcome.kind)
    assertContains(assertNotNull(outcome.message), "message")
    assertEquals(0, store.loads, "core, and therefore the store, was never reached")
    session.close()
  }

  @Test
  fun createSessionRefusesAToolTheAdapterReserves() = runTest {
    val http = Adapters.http("http://127.0.0.1:1", "m", null, null, null)
    val handle = assertNotNull(http.handle)
    val registry = registryOfBindings(toolBinding("ask_user", ToolKind.READ, EchoToolHandler()))

    val refused = Pizco.createSession("s1", sessionConfig(), handle, registry, null, null)

    assertNull(refused.handle)
    val error = assertNotNull(refused.error)
    assertEquals(CreateErrorKind.RESERVED_TOOL_NAME, error.kind)
    assertEquals("ask_user", error.toolName)
    handle.close()

    // The same registry with an adapter that reserves nothing is fine.
    val (host, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))
    val accepted = Pizco.createSession("s1", sessionConfig(), host, registry, null, null)
    assertNull(accepted.error)
    assertNotNull(accepted.handle).close()
  }

  @Test
  fun createSessionRefusesAConfigCoreWouldReject() {
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))

    val outcome =
      Pizco.createSession(
        null,
        sessionConfig(maxTranscriptMessages = 3),
        adapter,
        registryOfBindings(),
        null,
        null,
      )

    assertNull(outcome.handle)
    val error = assertNotNull(outcome.error)
    assertEquals(CreateErrorKind.INVALID_CONFIG, error.kind)
    assertContains(error.message, "maxTranscriptMessages")
    assertNull(error.toolName)
  }

  @Test
  fun createSessionGeneratesAnIdWhenGivenNone() {
    val (adapter, _) = scriptedAdapter(ScriptedModelAdapter.text("hi"))

    val outcome =
      Pizco.createSession(null, sessionConfig(), adapter, registryOfBindings(), null, null)

    assertTrue(assertNotNull(outcome.handle).id.isNotBlank())
  }
}
