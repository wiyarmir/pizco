package es.wiyarmir.pizco.example.browser.session

import arrow.core.Either
import arrow.core.raise.either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.example.browser.storage.IndexedDbPlanRepository
import es.wiyarmir.pizco.example.browser.storage.IndexedDbSessionStore
import es.wiyarmir.pizco.example.browser.storage.PizcoDatabase
import es.wiyarmir.pizco.example.browser.storage.deleteDatabase
import es.wiyarmir.pizco.example.browser.testing.AfterCommitGate
import es.wiyarmir.pizco.example.browser.testing.PassThrough
import es.wiyarmir.pizco.examples.dinner.CommittedOperation
import es.wiyarmir.pizco.examples.dinner.InMemoryPlanRepository
import es.wiyarmir.pizco.examples.dinner.Plan
import es.wiyarmir.pizco.examples.dinner.PlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeId
import es.wiyarmir.pizco.examples.dinner.SaveConflict
import es.wiyarmir.pizco.examples.dinner.SaveOperation
import es.wiyarmir.pizco.examples.dinner.ToolDecorator
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.RunOutcome
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.RunState
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class BrowserSessionOwnerTest {
  private val saveCall =
    ActionRequest(
      ActionId("call-1"),
      "save_plan",
      buildJsonObject {
        put("planId", JsonPrimitive("week-1"))
        put("baseRevision", JsonPrimitive(0))
        put("servings", JsonPrimitive(2))
        put("recipeIds", JsonArray(listOf(JsonPrimitive("veg-chickpea-curry"))))
      },
    )

  private fun owner(
    steps: List<ScriptedStep>,
    repository: InMemoryPlanRepository = InMemoryPlanRepository(),
    store: InMemorySessionStore = InMemorySessionStore(),
    decorator: ToolDecorator = PassThrough,
  ): BrowserSessionOwner =
    BrowserSessionOwner(
      scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
      store = store,
      repository = repository,
      adapter = ScriptedModelAdapter(steps),
      sessionId = SessionId("t"),
      decorator = decorator,
      onState = {},
    )

  private suspend fun BrowserSessionOwner.awaitPhase(vararg phases: String) {
    while (state.phase !in phases) yield()
  }

  /**
   * "running" is published at admission, before core has loaded or persisted anything; over a
   * suspending store a cancellation at that point never reaches the model and leaves the script's
   * `Hang` step for the next run. Waiting on the adapter's own request log is the point at which
   * the run is provably parked in `Hang`.
   */
  private suspend fun ScriptedModelAdapter.awaitRequests(count: Int) {
    while (requests.size < count) yield()
  }

  @Test
  fun aSaveRunCommitsOnceAndReportsCompleted() = runTest {
    val repository = InMemoryPlanRepository()
    val o =
      owner(
        listOf(
          ScriptedStep.Respond(ModelResponse("", listOf(saveCall), FinishReason.TOOL_CALLS)),
          ScriptedStep.Respond(
            ModelResponse("Saved.", emptyList(), FinishReason.STOP),
            deltas = listOf("Sav", "ed."),
          ),
        ),
        repository,
      )
    o.open().join()
    assertEquals(Admission.Started, o.send("save it"))
    o.awaitPhase("completed")
    assertEquals(1, repository.ledger().size)
    assertEquals(1, repository.get("week-1")?.revision)
    assertEquals("Saved.", o.state.streamed)
    assertEquals(1, o.state.ledgerSize)
  }

  @Test
  fun secondSendWhileRunningIsBusyAndNeverReachesCore() = runTest {
    val o = owner(listOf(ScriptedStep.Hang))
    o.open().join()
    o.send("one")
    o.awaitPhase("running")
    assertEquals(Admission.Busy, o.send("two"))
    assertEquals(1, o.state.busyRefusals)
    o.cancel()
    o.awaitPhase("cancelled")
  }

  @Test
  fun admissionStaysClosedUntilCancelledJobTerminates() = runTest {
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedStep.Hang,
          ScriptedStep.Respond(ModelResponse("ok", emptyList(), FinishReason.STOP)),
        )
      )
    val o =
      BrowserSessionOwner(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        InMemorySessionStore(),
        InMemoryPlanRepository(),
        adapter,
        SessionId("t"),
        PassThrough,
      ) {}
    o.open().join()
    o.send("one")
    o.awaitPhase("running")
    adapter.awaitRequests(1)
    // Undispatched: cancel() runs up to its join, so the job is cancelled but not yet terminated.
    val cancel = async(start = CoroutineStart.UNDISPATCHED) { o.cancel() }
    assertEquals("cancelling", o.state.phase)
    // Between cancel() and termination the slot is still held.
    assertEquals(Admission.Busy, o.send("two"))
    cancel.await()
    o.awaitPhase("cancelled")
    assertEquals(Admission.Started, o.send("three"))
    o.awaitPhase("completed")
  }

  @Test
  fun recreateReplacesOnlyTheSessionAndReopensTheRevision() = runTest {
    val o = owner(listOf(ScriptedStep.Respond(ModelResponse("hi", emptyList(), FinishReason.STOP))))
    o.open().join()
    o.send("x")
    o.awaitPhase("completed")
    val before = o.session
    val revision = o.state.revision
    assertEquals(Admission.Started, o.recreate())
    o.awaitPhase("idle")
    assertEquals(false, before === o.session)
    assertEquals(revision, o.state.revision)
  }

  @Test
  fun recoverFromLedgerResolvesAnUnresolvedWriteWithoutASecondCommit() = runTest {
    // A run whose tool committed but whose result was never persisted: the afterCommit gate holds
    // save_plan after its commit; the owner is abandoned like a lost tab (cancelled, not joined);
    // a fresh owner over the same store and repository must report recovery_required and resolve
    // it from the ledger with exactly one durable effect.
    val store = InMemorySessionStore()
    val repository = InMemoryPlanRepository()
    val held =
      owner(
        listOf(ScriptedStep.Respond(ModelResponse("", listOf(saveCall), FinishReason.TOOL_CALLS))),
        repository,
        store,
        AfterCommitGate {},
      )
    held.open().join()
    held.send("save it")
    while (repository.ledger().isEmpty()) yield()
    held.cancelWithoutJoin()
    val fresh =
      owner(
        listOf(ScriptedStep.Respond(ModelResponse("Done.", emptyList(), FinishReason.STOP))),
        repository,
        store,
      )
    fresh.open().join()
    assertEquals("recovery_required", fresh.state.phase)
    assertEquals(Admission.Started, fresh.recoverFromLedger())
    fresh.awaitPhase("completed")
    assertEquals(1, repository.ledger().size)
    assertEquals(1, repository.get("week-1")?.revision)
  }

  @Test
  fun approveAndRejectWithARecoveryPendingAreBusyAndNeverResume() = runTest {
    // The same unresolved WRITE as above: the pending key names a recovery, not a confirmation,
    // so neither decision may reach Session.resume.
    val store = InMemorySessionStore()
    val repository = InMemoryPlanRepository()
    val held =
      owner(
        listOf(ScriptedStep.Respond(ModelResponse("", listOf(saveCall), FinishReason.TOOL_CALLS))),
        repository,
        store,
        AfterCommitGate {},
      )
    held.open().join()
    held.send("save it")
    while (repository.ledger().isEmpty()) yield()
    held.cancelWithoutJoin()
    val adapter =
      ScriptedModelAdapter(
        listOf(ScriptedStep.Respond(ModelResponse("Done.", emptyList(), FinishReason.STOP)))
      )
    val fresh =
      BrowserSessionOwner(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        store,
        repository,
        adapter,
        SessionId("t"),
        PassThrough,
      ) {}
    fresh.open().join()
    assertEquals("recover", fresh.state.pendingKind)
    val revision = fresh.session.snapshots.value?.revision
    assertEquals(Admission.Busy, fresh.approve())
    assertEquals(Admission.Busy, fresh.reject())
    repeat(10) { yield() }
    assertEquals("recovery_required", fresh.state.phase)
    assertEquals(0, adapter.requests.size)
    assertEquals(revision, fresh.session.snapshots.value?.revision)
    assertEquals(revision, store.revisionOf())
    assertEquals(1, repository.ledger().size)
  }

  private suspend fun InMemorySessionStore.revisionOf(): Long? = either {
    load(SessionId("t"))
  }
    .getOrNull()
    ?.revision

  private suspend fun InMemorySessionStore.stateOf(): SessionState? = either {
    load(SessionId("t"))
  }
    .getOrNull()
    ?.value

  @Test
  fun anUnansweredQuestionReopensAsAwaitingInput() = runTest {
    // Core archives an ASK_USER run (no active run remains), so a reopen must read the question
    // from the archived summary rather than report idle.
    val store = InMemorySessionStore()
    val asking =
      owner(
        listOf(
          ScriptedStep.Respond(ModelResponse("Which day?", emptyList(), FinishReason.ASK_USER))
        ),
        store = store,
      )
    asking.open().join()
    assertEquals(Admission.Started, asking.send("plan dinner"))
    asking.awaitPhase("awaiting_input")
    assertEquals("Which day?", asking.state.pendingQuestion)
    val persisted = store.stateOf()
    assertEquals(null, persisted?.activeRun)
    assertEquals(RunOutcome.AWAITING_INPUT, persisted?.lastRun?.outcome)

    val fresh = owner(emptyList(), store = store)
    fresh.open().join()
    assertEquals("awaiting_input", fresh.state.phase)
    assertEquals("Which day?", fresh.state.pendingQuestion)
    assertEquals(null, fresh.state.pendingKind)
  }

  @Test
  fun recoveryWithoutAnActionRecordIsRefusedWithoutTouchingCore() = runTest {
    // A recovery key with no matching action record: there is no idempotency key to look up in
    // the ledger, so "nothing happened" would be asserted without evidence. The owner refuses.
    val store = InMemorySessionStore()
    either {
      store.compareAndSet(
        SessionId("t"),
        null,
        SessionState(
          sessionId = SessionId("t"),
          modelId = "scripted",
          activeRun =
            RunState(
              runId = RunId("r-1"),
              phase = RunPhase.RECOVERY_REQUIRED,
              budgets = Budgets(),
              usage = BudgetUsage(),
              turn = 1,
              recoveryActionKey = ActionKey("k-missing"),
            ),
        ),
      )
    }
      .getOrNull()!!
    val repository = InMemoryPlanRepository()
    val adapter =
      ScriptedModelAdapter(
        listOf(ScriptedStep.Respond(ModelResponse("Done.", emptyList(), FinishReason.STOP)))
      )
    val o =
      BrowserSessionOwner(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        store,
        repository,
        adapter,
        SessionId("t"),
        PassThrough,
      ) {}
    o.open().join()
    assertEquals("recovery_required", o.state.phase)
    assertEquals("recover", o.state.pendingKind)
    val revision = store.revisionOf()
    assertEquals(Admission.Busy, o.recoverFromLedger())
    assertEquals("failed", o.state.phase)
    assertEquals("recovery_record_missing", o.state.lastResultCode)
    repeat(10) { yield() }
    assertEquals(0, adapter.requests.size)
    assertEquals(revision, store.revisionOf())
    assertEquals(RunPhase.RECOVERY_REQUIRED, store.stateOf()?.activeRun?.phase)
    assertEquals(0, repository.ledger().size)
  }

  /** Delegates to an in-memory repository until [failLedger] is set, then `ledger()` throws. */
  private class ClosingRepository(private val delegate: InMemoryPlanRepository) : PlanRepository {
    var failLedger = false

    override suspend fun get(planId: String): Plan? = delegate.get(planId)

    override suspend fun list(): List<Plan> = delegate.list()

    override suspend fun commit(
      op: SaveOperation,
      idempotencyKey: String?,
      nowMillis: Long,
    ): Either<SaveConflict, CommittedOperation> = delegate.commit(op, idempotencyKey, nowMillis)

    override suspend fun ledger(): List<CommittedOperation> {
      check(!failLedger) { "connection is closing" }
      return delegate.ledger()
    }
  }

  @Test
  fun aFailedDomainRefreshAfterTheRunStillPublishesTheRunResult() = runTest {
    // The post-run refresh reads the repository; a failure there (the IndexedDB connection closed
    // under the page) must not hide the run's own result behind a phase stuck at "running".
    val repository = ClosingRepository(InMemoryPlanRepository())
    val o =
      BrowserSessionOwner(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        InMemorySessionStore(),
        repository,
        ScriptedModelAdapter(
          listOf(ScriptedStep.Respond(ModelResponse("hi", emptyList(), FinishReason.STOP)))
        ),
        SessionId("t"),
        PassThrough,
      ) {}
    o.open().join()
    repository.failLedger = true
    assertEquals(Admission.Started, o.send("x"))
    o.awaitPhase("completed", "failed")
    assertEquals("completed", o.state.phase)
    assertEquals("completed", o.state.lastResultCode)
    assertEquals("hi", o.state.detail)
  }

  @Test
  fun cancellationOverIndexedDbStoresPublishesCancelledAndRefreshesTheDomain() = runTest {
    // The real browser stores: a suspension inside the cancelled coroutine would throw again, so
    // the owner must publish "cancelled" before any store access and refresh under NonCancellable.
    val name = "owner-cancel-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    val db = PizcoDatabase.open(name)
    val repository = IndexedDbPlanRepository(db)
    repository.commit(
      SaveOperation("week-1", 0, 2, listOf(RecipeId("veg-chickpea-curry"))),
      null,
      1L,
    )
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedStep.Hang,
          ScriptedStep.Respond(ModelResponse("ok", emptyList(), FinishReason.STOP)),
        )
      )
    val o =
      BrowserSessionOwner(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        IndexedDbSessionStore(db),
        repository,
        adapter,
        SessionId("t"),
        PassThrough,
      ) {}
    o.open().join()
    o.send("one")
    o.awaitPhase("running")
    adapter.awaitRequests(1)
    // A commit the owner has not seen yet: only the refresh after cancellation can report it.
    repository.commit(
      SaveOperation("week-1", 1, 3, listOf(RecipeId("veg-chickpea-curry"))),
      null,
      2L,
    )
    assertEquals(1, o.state.ledgerSize)
    o.cancel()
    assertEquals("cancelled", o.state.phase)
    assertEquals(2, o.state.ledgerSize)
    assertEquals(2, o.state.planRevision)
    assertEquals(Admission.Started, o.send("two"))
    o.awaitPhase("completed")
  }
}
