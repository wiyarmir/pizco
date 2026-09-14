package es.wiyarmir.pizco.example.instrumented

import androidx.test.ext.junit.runners.AndroidJUnit4
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.example.domain.AddItemOutput
import es.wiyarmir.pizco.example.domain.Item
import es.wiyarmir.pizco.example.session.Phase
import es.wiyarmir.pizco.example.testing.ScriptedModelAdapter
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
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import org.junit.Test
import org.junit.runner.RunWith

/** Every action the persisted state knows about, whether the run is still active or archived. */
private fun SessionState.allActions(): List<ActionRecord> =
  completedActions + (activeRun?.actions ?: emptyList())

private fun List<RunEvent>.textDeltas(): List<String> =
  filterIsInstance<RunEvent.TextDelta>().map { it.text }

/**
 * Items 1-7 of the consumer subset (spec §4), on the API 34 AOSP arm64-v8a managed device, against
 * Pizco resolved from the evidence Maven repository.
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
      assertEquals(Phase.Idle, awaitPhase("idle after the run") { it is Phase.Idle })
      assertNotNull(owner.state.value.lastRun, "the run was archived into the session state")
      assertEquals(RunOutcome.COMPLETED, owner.state.value.lastRun?.outcome)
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
      perform { owner.send("add two more milks") }
      val failed = awaitPhase("invalid_resume") { it is Phase.Failed }
      assertEquals(FailureCodes.INVALID_RESUME, (failed as Phase.Failed).code)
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

      // (i)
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

      // (iii)
      perform { owner.send("add two more milks") }
      val failed = awaitPhase("invalid_resume") { it is Phase.Failed }
      assertEquals(FailureCodes.INVALID_RESUME, (failed as Phase.Failed).code)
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
}
