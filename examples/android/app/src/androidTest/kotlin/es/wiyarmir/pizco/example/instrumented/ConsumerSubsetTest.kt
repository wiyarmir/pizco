package es.wiyarmir.pizco.example.instrumented

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.Either
import arrow.core.raise.either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.example.domain.AddItemOutput
import es.wiyarmir.pizco.example.domain.Item
import es.wiyarmir.pizco.example.session.OperationStart
import es.wiyarmir.pizco.example.session.Phase
import es.wiyarmir.pizco.example.session.RefusalReason
import es.wiyarmir.pizco.example.store.FileSessionStore
import es.wiyarmir.pizco.example.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.example.testing.StoredSessions
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.RunOutcome
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.StoreFailure
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/** Every action the persisted state knows about, whether the run is still active or archived. */
private fun SessionState.allActions(): List<ActionRecord> =
  completedActions + (activeRun?.actions ?: emptyList())

private fun List<RunEvent>.textDeltas(): List<String> =
  filterIsInstance<RunEvent.TextDelta>().map { it.text }

/**
 * Items 1-11 of the consumer subset (spec §4), on the API 34 AOSP arm64-v8a managed device, against
 * Pizco resolved from the evidence Maven repository. Items 12 and 13 need a real `Activity` and
 * live in [ActivityConsumerTest]; item 14 is the env-gated [LiveSubsetTest].
 *
 * Every assertion is a domain effect: the repository and its ledger, the state the app's own store
 * wrote to disk, core's `RunResult`/`RunEvent` vocabulary, and the idempotency key core handed the
 * tool. Streamed text is asserted only where the item is *about* streaming (item 4).
 */
@RunWith(AndroidJUnit4::class)
class ConsumerSubsetTest {

  // -- 1. Host tool round trip ------------------------------------------------------------------

  @Test
  fun item1_hostToolRoundTrip() =
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls = listOf(ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1")),
          ),
          ScriptedModelAdapter.respond("added milk"),
        )
    ) {
      send("add two milks")

      assertEquals(listOf(Item("milk", 2)), items)
      val entry = ledger.single()
      assertEquals("add_item:req-1", entry.operationKey)
      assertEquals(1, entry.sequence)
      // The handler saw core's own idempotency key: "<tool>@<version>:<operationKey>".
      assertEquals(
        listOf("add_item@1:add_item:req-1"),
        executions.map { it.idempotencyKey },
      )

      val finished = runFinishedEvents().single()
      val result = assertIs<RunResult.Completed>(finished.result)
      assertEquals("added milk", result.text)
      // Idle can still be the initial UI value: combine publishes the run summary later.
      val settled =
        awaitState("the completed run summary") {
          it.phase is Phase.Idle && it.lastRun?.runId == result.runId
        }
      assertEquals(RunOutcome.COMPLETED, settled.lastRun?.outcome)
    }

  // -- 2. Business validation -------------------------------------------------------------------

  @Test
  fun item2_blankNameIsRejectedAsBusinessValidationAndTheRepairExecutesOnce() =
    withFixture(
      steps =
        listOf(
          // "   " passes the schema's minLength = 1 and fails Tool.validate, which is the point:
          // the rejection is business validation, not a wire-level schema violation.
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(ScriptedModelAdapter.addItem("   ", 2, requestId = "req-1", actionId = "a-1")),
          ),
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 2, requestId = "req-2", actionId = "a-2")
              ),
          ),
          ScriptedModelAdapter.respond("added milk"),
        )
    ) {
      send("add something")

      val rejection = events().filterIsInstance<RunEvent.ActionRejected>().single()
      assertEquals("invalid_arguments", rejection.code)
      assertEquals("add_item", rejection.toolName)
      assertEquals("name must not be blank", rejection.message)

      // One execution, and it is the repaired call.
      assertEquals(listOf("add_item@1:add_item:req-2"), executions.map { it.idempotencyKey })
      assertEquals(listOf(Item("milk", 2)), items)
      assertEquals("add_item:req-2", ledger.single().operationKey)
      assertIs<RunResult.Completed>(runFinishedEvents().single().result)
    }

  // -- 3a. Operation key: a retry deduplicates ----------------------------------------------------

  @Test
  fun item3a_aRetryWithTheSameRequestIdDeduplicates() =
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1", actionId = "a-1")
              ),
          ),
          // The same intended addition, retried: same request_id, different action id, arguments
          // in a different order — the operation key, not the argument JSON, is what matches.
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem(
                  "milk",
                  2,
                  requestId = "req-1",
                  actionId = "a-2",
                  argumentOrder = listOf("request_id", "quantity", "name"),
                )
              ),
          ),
          ScriptedModelAdapter.respond("already added"),
        )
    ) {
      send("add two milks, and retry")

      assertEquals(1, executions.size, "the retry must not execute again")
      assertEquals(listOf(Item("milk", 2)), items)
      assertEquals(1, ledger.size)
      val deduplicated = events().filterIsInstance<RunEvent.ActionDeduplicated>().single()
      assertEquals(ActionId("a-2"), deduplicated.actionId)
      assertEquals(ActionId("a-1"), deduplicated.originalActionId)
    }

  // -- 3b. Operation key: an intentional repeat executes ------------------------------------------

  @Test
  fun item3b_anIntentionalRepeatWithANewRequestIdExecutesAgain() =
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1", actionId = "a-1")
              ),
          ),
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 2, requestId = "req-2", actionId = "a-2")
              ),
          ),
          ScriptedModelAdapter.respond("added both"),
        )
    ) {
      send("add two milks twice, on purpose")

      assertEquals(2, executions.size)
      assertEquals(listOf(Item("milk", 2), Item("milk", 2)), items)
      assertEquals(listOf("add_item:req-1", "add_item:req-2"), ledger.map { it.operationKey })
      assertTrue(
        events().none { it is RunEvent.ActionDeduplicated },
        "two request ids are two operations, never a duplicate",
      )
    }

  // -- 4. Streamed deltas -------------------------------------------------------------------------

  @Test
  fun item4_deltasArriveInOrderAndRunFinishedIsLast() =
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "hello world",
            deltas = listOf("hel", "lo ", "world"),
          )
        )
    ) {
      send("say hello")

      // events() is the collector's bounded window (the last 200 events). This run emits well
      // under twenty, so "the deltas, in order" and "RunFinished is last" are assertions about the
      // whole run and not about what happened to survive the window.
      assertEquals(listOf("hel", "lo ", "world"), events().textDeltas())
      val last = events().last()
      val finished = assertIs<RunEvent.RunFinished>(last)
      val result = assertIs<RunResult.Completed>(finished.result)
      assertEquals("hello world", result.text)
      // The collector accumulated the same text the run finished with.
      assertEquals(
        "hello world",
        awaitState("streamed text") { it.streamedText == "hello world" }.streamedText,
      )
    }

  // -- 5. Cancellation of a WRITE, after the commit -----------------------------------------------

  @Test
  fun item5_writeCancelledAfterTheCommitLeavesARecoverableBarrier() {
    val after = Gate()
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls = listOf(ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1")),
          ),
          // Consumed by recover(Succeeded), which resumes generation without re-executing.
          ScriptedModelAdapter.respond("added milk"),
          ScriptedModelAdapter.respond("anything else?"),
        ),
      after = after,
    ) {
      begin { owner.send("add two milks") }
      after.awaitReached()
      owner.cancel()
      awaitIdle()
      // The gate is spent: nothing else may block on it during this test's teardown.
      after.releaseAll()

      // (i) The caller's operation was cancelled and produced no result: core emitted no
      // RunFinished, so `send` returned nothing to the owner and no run was archived.
      assertTrue(runFinishedEvents().isEmpty(), "a cancelled run finishes with no result")
      // Sampling `state.value` here is safe where R-138's was not: the published state can only
      // lag the store, and a lagging state cannot invent a `lastRun` the run never archived.
      assertNull(owner.state.value.lastRun, "a cancelled WRITE pauses, it does not archive")

      // (ii) The persisted state holds the unresolved write.
      val state = requireStoredState()
      val run = assertNotNull(state.activeRun)
      assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
      val actionKey = assertNotNull(run.recoveryActionKey)
      val record = state.allActions().single { it.key == actionKey }
      assertEquals(ActionStatus.Uncertain("cancelled during execution"), record.status)

      // (iv, first half) The repository is the evidence the host resolves with: the write did
      // commit, exactly once.
      assertEquals(listOf(Item("milk", 2)), items)
      assertEquals(1, ledger.size)
      assertEquals(1, executions.size)

      // (iii) A subsequent send is refused by core itself, and the tool is not touched again.
      // The refusal is a *result*, not a state: core returns Failed(invalid_resume) before it
      // generates anything and leaves the paused run exactly as it was, so the app reports the code
      // through lastResultCode and keeps showing the barrier the user still has to resolve (R-178).
      perform { owner.send("add two more milks") }
      val refusedSend =
        awaitState("invalid_resume") { it.lastResultCode == FailureCodes.INVALID_RESUME }
      assertIs<Phase.RecoveryRequired>(
        refusedSend.phase,
        "the refusal changed nothing in core, so the barrier must still be offered",
      )
      assertEquals(actionKey, (refusedSend.phase as Phase.RecoveryRequired).actionKey)
      assertEquals(1, executions.size, "the handler must not run again behind the barrier")
      assertTrue(runFinishedEvents().isEmpty())

      // (iv) recover(Succeeded) records the supplied success and resumes generation; core does not
      // re-execute the tool, so the counts stay at one.
      val output =
        PizcoJson.encodeToJsonElement(
          AddItemOutput.serializer(),
          AddItemOutput(accepted = Item("milk", 2), total = 1),
        )
      perform { owner.recover(actionKey, RecoveryResolution.Succeeded(output)) }
      assertIs<RunResult.Completed>(runFinishedEvents().single().result)
      assertEquals(listOf(Item("milk", 2)), items)
      assertEquals(1, ledger.size)
      assertEquals(1, executions.size)

      // The ViewModel scope survived the whole exchange: a later operation is still admitted.
      assertTrue(owner.scopeIsActive)
      send("thanks")
      assertEquals(2, runFinishedEvents().size)
    }
  }

  // -- 5b. Cancellation of a WRITE, before the commit ---------------------------------------------

  @Test
  fun item5b_writeCancelledBeforeTheCommitIsResolvedWithDidNotHappen() {
    val before = Gate()
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1", actionId = "a-1")
              ),
          ),
          // Consumed by recover(DidNotHappen), which records a failure and lets the model continue.
          ScriptedModelAdapter.respond("I could not add it"),
          // The retry: the same intended addition, which must now execute.
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1", actionId = "a-2")
              ),
          ),
          ScriptedModelAdapter.respond("added milk"),
        ),
      before = before,
    ) {
      begin { owner.send("add two milks") }
      before.awaitReached()
      owner.cancel()
      awaitIdle()
      before.releaseAll()

      // (i) — the `state.value` sample is safe for the same reason as item 5's: a state that lags
      // the store cannot invent a `lastRun`.
      assertTrue(runFinishedEvents().isEmpty())
      assertNull(owner.state.value.lastRun)

      // (ii)
      val state = requireStoredState()
      val run = assertNotNull(state.activeRun)
      assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
      val actionKey = assertNotNull(run.recoveryActionKey)
      assertEquals(
        ActionStatus.Uncertain("cancelled during execution"),
        state.allActions().single { it.key == actionKey }.status,
      )

      // Nothing committed: the handler was entered once and suspended before touching anything.
      assertEquals(emptyList(), items)
      assertEquals(0, ledger.size)
      assertEquals(1, executions.size)

      // (iii) As in item 5: the refusal is core's result, and the barrier it names is untouched.
      perform { owner.send("add two more milks") }
      val refusedSend =
        awaitState("invalid_resume") { it.lastResultCode == FailureCodes.INVALID_RESUME }
      assertIs<Phase.RecoveryRequired>(refusedSend.phase)
      assertEquals(actionKey, (refusedSend.phase as Phase.RecoveryRequired).actionKey)
      assertEquals(1, executions.size)

      // DidNotHappen is the only honest resolution here: the host has domain evidence that nothing
      // committed. It clears the barrier and the retry then executes exactly once.
      perform {
        owner.recover(actionKey, RecoveryResolution.DidNotHappen("cancelled before commit"))
      }
      assertIs<RunResult.Completed>(runFinishedEvents().single().result)
      assertEquals(emptyList(), items)

      send("please try again")
      assertEquals(2, executions.size)
      assertEquals(listOf(Item("milk", 2)), items)
      assertEquals(listOf("add_item:req-1"), ledger.map { it.operationKey })
      assertEquals(2, runFinishedEvents().size)
    }
  }

  // -- 6. Cancellation of a READ
  // -------------------------------------------------------------------

  @Test
  fun item6_readCancelledLeavesNoBarrier() {
    val readGate = Gate()
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls = listOf(ScriptedModelAdapter.listItems()),
          ),
          ScriptedModelAdapter.respond("nothing on the list"),
        ),
      readGate = readGate,
    ) {
      begin { owner.send("what is on the list?") }
      readGate.awaitReached()
      owner.cancel()
      awaitIdle()
      readGate.releaseAll()

      // A READ has no side effect to be uncertain about: the run is archived as cancelled and no
      // barrier is left behind.
      val state = requireStoredState()
      assertNull(state.activeRun, "a cancelled READ leaves no active run")
      assertEquals(RunOutcome.CANCELLED, assertNotNull(state.lastRun).outcome)
      assertTrue(
        state.allActions().none { it.status is ActionStatus.Uncertain },
        "no unresolved-write barrier: ${state.allActions()}",
      )

      // The next send proceeds.
      send("never mind")
      val finished = runFinishedEvents().single()
      assertEquals("nothing on the list", assertIs<RunResult.Completed>(finished.result).text)
    }
  }

  // -- 7. Confirmation
  // ------------------------------------------------------------------------------

  @Test
  fun item7_confirmationRejectedThenApproved() =
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 20, requestId = "req-1", actionId = "a-1")
              ),
          ),
          ScriptedModelAdapter.respond("very well, not adding it"),
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 20, requestId = "req-2", actionId = "a-2")
              ),
          ),
          ScriptedModelAdapter.respond("added twenty milks"),
        )
    ) {
      // The policy requires confirmation above ten.
      send("add twenty milks")
      val pending =
        awaitPhase("awaiting confirmation") { it is Phase.AwaitingConfirmation }
          as Phase.AwaitingConfirmation
      assertEquals("add_item", pending.toolName)
      assertEquals(20, pending.quantity)

      perform { owner.resume(ConfirmationDecision.Reject(pending.actionKey, "not today")) }

      assertEquals(0, executions.size, "a rejected action never reaches the tool")
      assertEquals(emptyList(), items)
      val rejected =
        requireStoredState().allActions().singleOrNull { it.key == pending.actionKey }
          ?: fail("the rejected action is not in the persisted state")
      val status = assertIs<ActionStatus.Rejected>(rejected.status)
      assertEquals("denied_by_user", status.code)
      assertEquals("not today", status.message)

      // A fresh run, approved this time.
      send("add twenty milks after all")
      val second =
        awaitPhase("awaiting confirmation again") { it is Phase.AwaitingConfirmation }
          as Phase.AwaitingConfirmation
      perform { owner.resume(ConfirmationDecision.Approve(second.actionKey)) }

      assertEquals(1, executions.size)
      assertEquals(listOf(Item("milk", 20)), items)
      assertEquals(listOf("add_item:req-2"), ledger.map { it.operationKey })
    }

  // -- 8a. Uncertain write: an active pause survives session recreation -------------------------

  @Test
  fun item8a_anActivePauseSurvivesRecreationAndOnlyRecoverClearsIt() {
    val tools = UncertainOnceTools()
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1", actionId = "a-1")
              ),
          ),
          // Consumed by recover(DidNotHappen), which records the failure and lets the model on.
          ScriptedModelAdapter.respond("I could not confirm it"),
          // The retry, once the barrier is gone.
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1", actionId = "a-2")
              ),
          ),
          ScriptedModelAdapter.respond("added milk"),
        ),
      tools = tools,
    ) {
      send("add two milks")

      val paused =
        awaitPhase("recovery required") { it is Phase.RecoveryRequired } as Phase.RecoveryRequired
      assertEquals("add_item", paused.toolName)
      val actionKey = paused.actionKey
      assertEquals(1, tools.attempts, "core executed the tool once, and it came back Uncertain")
      assertEquals(emptyList(), items, "the raise happened before the app's tool was entered")

      // The pause is durable, and core's own normaliseInterrupted preserves it across a reopen:
      // a session recreated over the same store still finds RECOVERY_REQUIRED on disk.
      assertEquals(RunPhase.RECOVERY_REQUIRED, requireStoredState().activeRun?.phase)
      recreate()
      val afterRecreation = requireStoredState()
      assertEquals(RunPhase.RECOVERY_REQUIRED, afterRecreation.activeRun?.phase)
      assertEquals(actionKey, afterRecreation.activeRun?.recoveryActionKey)
      assertIs<ActionStatus.Uncertain>(
        afterRecreation.allActions().single { it.key == actionKey }.status
      )

      // reconcile() searches completedActions only; this key belongs to the *active* run, so core
      // refuses it and writes nothing. The app surfaces core's own vocabulary.
      val revisionBefore = storedRevision()
      perform { owner.reconcile(actionKey, RecoveryResolution.DidNotHappen("verified: nothing")) }
      val refused = awaitPhase("the reconcile failure") { it is Phase.Failed } as Phase.Failed
      assertEquals("reconcile_failed", refused.code)
      assertTrue(
        refused.message.contains("NotUnresolved"),
        "the app reports core's own ReconcileFailure: ${refused.message}",
      )
      assertEquals(revisionBefore, storedRevision(), "a refused reconcile writes nothing")
      assertEquals(afterRecreation, requireStoredState())

      // recover() is the call for an active pause, and it clears the barrier.
      perform { owner.recover(actionKey, RecoveryResolution.DidNotHappen("verified: nothing")) }
      // An uncertain WRITE pauses through core's ordinary finish(), so the pause itself was already
      // a RunFinished; the recovery is the second one, and it completes the run.
      val finishes = runFinishedEvents().map { it.result }
      assertEquals(2, finishes.size, "the pause and the recovery are two RunFinished events")
      assertIs<RunResult.RecoveryRequired>(finishes.first())
      assertIs<RunResult.Completed>(finishes.last())
      assertNull(requireStoredState().activeRun, "the barrier is gone")

      // The next send executes: two entries into the tool, one of which reached the app's own.
      send("please try again")
      assertEquals(2, tools.attempts)
      assertEquals(listOf(Item("milk", 2)), items)
      assertEquals(listOf("add_item:req-1"), ledger.map { it.operationKey })
      assertEquals(1, executions.size)
    }
  }

  // -- 8b. Uncertain write: historical reconciliation after an abort ----------------------------

  @Test
  fun item8b_anAbortedRecoveryLeavesAHistoricalBarrierThatReconcileClears() {
    val tools = UncertainOnceTools()
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1", actionId = "a-1")
              ),
          ),
          // The run between the abort and the reconciliation: the model tries the same operation
          // and core blocks it on the surviving barrier.
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1", actionId = "a-2")
              ),
          ),
          ScriptedModelAdapter.respond("I cannot add it yet"),
          // The retry, once the barrier is reconciled.
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1", actionId = "a-3")
              ),
          ),
          ScriptedModelAdapter.respond("added milk"),
        ),
      tools = tools,
    ) {
      send("add two milks")
      val actionKey =
        (awaitPhase("recovery required") { it is Phase.RecoveryRequired } as Phase.RecoveryRequired)
          .actionKey

      // Abort ends the run; the unresolved record is archived into completedActions, still
      // Uncertain, and that archived record is the barrier from here on.
      perform { owner.recover(actionKey, RecoveryResolution.Abort) }
      val aborted = awaitPhase("recovery aborted") { it is Phase.Failed } as Phase.Failed
      assertEquals(FailureCodes.RECOVERY_ABORTED, aborted.code)
      val afterAbort = requireStoredState()
      assertNull(afterAbort.activeRun, "the abort ended the run")
      assertEquals(RunOutcome.ABORTED, assertNotNull(afterAbort.lastRun).outcome)
      val archived = afterAbort.completedActions.single { it.key == actionKey }
      assertIs<ActionStatus.Uncertain>(archived.status)

      // A send between the abort and the reconciliation: the barrier survived it. Core rejects the
      // repeated operation with UNRESOLVED_WRITE rather than executing it. (The run itself starts
      // normally — the abort left no active run for send() to refuse.)
      send("add two milks again")
      val rejected = events().filterIsInstance<RunEvent.ActionRejected>().single()
      assertEquals(ErrorCodes.UNRESOLVED_WRITE, rejected.code)
      assertEquals("add_item", rejected.toolName)
      // The blocked call is a new action with a key of its own; what identifies it as the *same*
      // operation is the operation key both records share, and that is what the barrier is on.
      assertNotEquals(actionKey, rejected.actionKey)
      val blocked = requireStoredState().allActions().single { it.key == rejected.actionKey }
      assertEquals(
        archived.idempotencyKey,
        blocked.idempotencyKey,
        "the blocked call is the same operation as the barrier",
      )
      assertIs<ActionStatus.Uncertain>(
        requireStoredState().completedActions.single { it.key == actionKey }.status,
        "the barrier itself is untouched by the blocked attempt",
      )
      assertEquals(1, tools.attempts, "a blocked action never reaches the tool")
      assertEquals(emptyList(), items)

      recreate()

      perform { owner.reconcile(actionKey, RecoveryResolution.DidNotHappen("verified: nothing")) }
      assertEquals(Phase.Idle, awaitPhase("idle after the reconcile") { it is Phase.Idle })
      val reconciled = requireStoredState().completedActions.single { it.key == actionKey }
      assertIs<ActionStatus.Completed>(reconciled.status)
      assertFalse(reconciled.committed, "DidNotHappen resolves the record as not committed")

      // The next send executes: the barrier is gone.
      send("please try again")
      assertEquals(2, tools.attempts)
      assertEquals(listOf(Item("milk", 2)), items)
      assertEquals(listOf("add_item:req-1"), ledger.map { it.operationKey })
    }
  }

  // -- 8c. The ViewModel guards reconcile(Abort) ------------------------------------------------

  @Test
  fun item8c_reconcileWithAbortIsRefusedBeforeCoreIsTouched() {
    val tools = UncertainOnceTools()
    var store: FailingStore? = null
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls =
              listOf(
                ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1", actionId = "a-1")
              ),
          )
        ),
      tools = tools,
      store = { dir, io -> FailingStore(FileSessionStore(dir, io)).also { store = it } },
    ) {
      send("add two milks")
      val actionKey =
        (awaitPhase("recovery required") { it is Phase.RecoveryRequired } as Phase.RecoveryRequired)
          .actionKey
      val counting = assertNotNull(store)
      val loadsBefore = counting.loads
      val revisionBefore = storedRevision()

      // Core's reconcile() has require(resolution !is Abort): reaching it would throw, so the
      // owner refuses the call outright.
      val start = owner.reconcile(actionKey, RecoveryResolution.Abort)

      assertEquals(OperationStart.Refused(RefusalReason.InvalidArgument), start)
      assertEquals(loadsBefore, counting.loads, "core was never asked to load")
      assertEquals(revisionBefore, storedRevision())
      val refusal = awaitState("the refusal") { it.lastRefusal != null }
      assertTrue(
        refusal.lastRefusal!!.startsWith("invalid_argument:"),
        "the refusal names the reason: ${refusal.lastRefusal}",
      )
      // A refusal is not the paused run's outcome: the phase is untouched.
      assertIs<Phase.RecoveryRequired>(refusal.phase)
      assertEquals(0, refusal.busyRefusals, "an invalid argument is not a busy refusal")
    }
  }

  // -- 9. Store failures ------------------------------------------------------------------------

  @Test
  fun item9a_aConflictOnTheSecondWriteOfARunEndsItWithStoreConflict() {
    var store: FailingStore? = null
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls = listOf(ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1")),
          ),
          ScriptedModelAdapter.respond("added milk"),
        ),
      store = { dir, io -> FailingStore(FileSessionStore(dir, io)).also { store = it } },
    ) {
      // The owner's own open() writes the initial state; arming after it names a write of the run.
      awaitState("the session to be open") { it.revision != null }
      assertNotNull(store).failWrite(nth = 2, fault = FailingStore.Fault.CONFLICT)

      send("add two milks")

      val failed = awaitPhase("the store conflict") { it is Phase.Failed } as Phase.Failed
      assertEquals(FailureCodes.STORE_CONFLICT, failed.code)
      val result = assertIs<RunResult.Failed>(runFinishedEvents().single().result)
      assertEquals(FailureCodes.STORE_CONFLICT, result.failure.code)
    }
  }

  @Test
  fun item9b_anIoFailureOnAWriteOfARunEndsItWithStoreError() {
    var store: FailingStore? = null
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls = listOf(ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1")),
          ),
          ScriptedModelAdapter.respond("added milk"),
        ),
      store = { dir, io -> FailingStore(FileSessionStore(dir, io)).also { store = it } },
    ) {
      awaitState("the session to be open") { it.revision != null }
      assertNotNull(store).failWrite(nth = 2, fault = FailingStore.Fault.IO)

      send("add two milks")

      val failed = awaitPhase("the store error") { it is Phase.Failed } as Phase.Failed
      assertEquals(FailureCodes.STORE_ERROR, failed.code)
      val result = assertIs<RunResult.Failed>(runFinishedEvents().single().result)
      assertEquals(FailureCodes.STORE_ERROR, result.failure.code)
      assertEquals("injected store failure", result.failure.message)
    }
  }

  @Test
  fun item9c_aStateWrittenInAnotherFormatFailsTheOpenAndNoRunIsAttempted() =
    withFixture(steps = emptyList(), plant = { dir -> plantIncompatibleFormat(dir) }) {
      // The owner's first open() is the only thing that has run.
      val failed = awaitPhase("the open failure") { it is Phase.Failed } as Phase.Failed
      assertEquals("store_error", failed.code)
      assertTrue(
        failed.message.contains("IncompatibleFormat"),
        "the app reports core's own StoreFailure: ${failed.message}",
      )
      assertNull(owner.state.value.revision, "no snapshot was published")
      assertEquals(emptyList(), events(), "no run was attempted")
      assertEquals(0, executions.size)
    }

  @Test
  fun item9d_twoConcurrentCompareAndSetsOnTheRealStoreLeaveOneWinnerAndOneConflict() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val dir = File(context.cacheDir, "pizco-cas-${System.nanoTime()}").apply { mkdirs() }
    try {
      runBlocking {
        val store = FileSessionStore(dir)
        val id = SessionId(SESSION_ID)
        fun state(text: String) =
          SessionState(
            sessionId = id,
            modelId = "scripted",
            transcript = listOf(Message.User(text)),
          )
        val seeded = either<StoreFailure, Long> { store.compareAndSet(id, null, state("first")) }
        assertEquals(Either.Right(1L), seeded)

        // Two coroutines on the default dispatcher, both writing against revision 1. The store's
        // Mutex spans the whole read/compare/write transaction, so exactly one can win whatever
        // the interleaving is.
        val outcomes =
          listOf("a", "b")
            .map { text ->
              async(Dispatchers.Default) { either { store.compareAndSet(id, 1L, state(text)) } }
            }
            .awaitAll()

        assertEquals(listOf(Either.Right(2L)), outcomes.filterIsInstance<Either.Right<Long>>())
        val conflict =
          assertIs<StoreFailure.Conflict>(
            outcomes.filterIsInstance<Either.Left<StoreFailure>>().single().value
          )
        assertEquals(2L, conflict.current?.revision)
        assertEquals(2L, StoredSessions.revision(dir, SESSION_ID))
      }
    } finally {
      dir.deleteRecursively()
    }
  }

  // -- 10. Session recreation ---------------------------------------------------------------------

  @Test
  fun item10_arecreatedSessionReopensTheSameStoreAndContinuesTheTranscript() {
    var store: FailingStore? = null
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls = listOf(ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1")),
          ),
          ScriptedModelAdapter.respond("added milk"),
          ScriptedModelAdapter.respond("nothing else"),
        ),
      store = { dir, io -> FailingStore(FileSessionStore(dir, io)).also { store = it } },
    ) {
      send("add two milks")
      val recording = assertNotNull(store)
      val sessionBefore = owner.sessionForTests
      val listBefore = owner.list
      val ledgerBefore = ledger
      // The store is the authority here, and the published state follows it a moment later: the
      // combine that builds SessionUiState runs on the ViewModel's own scope, so sampling
      // `state.value` the instant `send` returns can read the revision before the run's last
      // write reached it. Wait for the two to agree instead of assuming they already do.
      val revisionBefore = assertNotNull(storedRevision())
      awaitState("the published revision to catch up with the store") {
        it.revision == revisionBefore
      }

      recreate()

      // Only the Session was replaced.
      assertNotSame(sessionBefore, owner.sessionForTests, "recreateSession replaces the Session")
      assertSame(listBefore, owner.list, "the repository is the same object")
      assertSame(ledgerBefore, owner.list.ledger, "and so is its ledger")

      // open() returned the persisted revision: nothing was rewritten by reopening a clean state.
      val reopened = awaitState("the reopened revision") { it.revision != null }
      assertEquals(revisionBefore, reopened.revision)
      assertEquals(revisionBefore, storedRevision())

      // The next run continues the same transcript.
      send("anything else?")
      val transcript = requireStoredState().transcript
      assertEquals(
        listOf("add two milks", "anything else?"),
        transcript.filterIsInstance<Message.User>().map { it.text },
      )
      assertEquals(listOf(Item("milk", 2)), items)

      // Revisions are contiguous across both Session objects: every write this store performed,
      // from the first open to the last archive, is one unbroken 1..n sequence.
      assertEquals((1L..recording.revisions.size).toList(), recording.revisions)
      assertEquals(recording.revisions.last(), storedRevision())
    }
  }

  // -- 11. Recreation refused while an operation is active ----------------------------------------

  @Test
  fun item11_recreationIsRefusedWhileAnOperationHoldsTheSlotAndTheRunStillCompletes() {
    val before = Gate()
    withFixture(
      steps =
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls = listOf(ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1")),
          ),
          ScriptedModelAdapter.respond("added milk"),
        ),
      before = before,
    ) {
      begin { owner.send("add two milks") }
      before.awaitReached()
      val sessionDuringRun = owner.sessionForTests

      val start = owner.recreateSession()

      assertEquals(OperationStart.Refused(RefusalReason.Busy), start)
      val refused = awaitState("the busy refusal") { it.busyRefusals == 1 }
      assertTrue(refused.lastRefusal!!.startsWith("busy:"), refused.lastRefusal!!)
      assertIs<Phase.Running>(refused.phase, "a refusal never disturbs the running operation")
      assertSame(sessionDuringRun, owner.sessionForTests, "the Session was not replaced")

      before.release().complete(Unit)
      awaitIdle()

      // The run the refusal did not disturb completed, exactly once.
      assertIs<RunResult.Completed>(runFinishedEvents().single().result)
      assertEquals(1, executions.size)
      assertEquals(listOf(Item("milk", 2)), items)
      assertEquals(1, ledger.size)
      assertEquals(Phase.Idle, awaitPhase("idle after the run") { it is Phase.Idle })

      // And recreation is admitted now that the slot is free.
      recreate()
      assertNotSame(sessionDuringRun, owner.sessionForTests)
    }
  }
}
