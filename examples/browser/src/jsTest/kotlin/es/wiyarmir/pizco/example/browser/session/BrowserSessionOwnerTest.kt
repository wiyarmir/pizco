package es.wiyarmir.pizco.example.browser.session

import arrow.core.raise.either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.example.browser.storage.IndexedDbPlanRepository
import es.wiyarmir.pizco.example.browser.storage.IndexedDbSessionStore
import es.wiyarmir.pizco.example.browser.storage.PizcoDatabase
import es.wiyarmir.pizco.example.browser.storage.deleteDatabase
import es.wiyarmir.pizco.example.browser.testing.AfterCommitGate
import es.wiyarmir.pizco.example.browser.testing.PassThrough
import es.wiyarmir.pizco.examples.dinner.InMemoryPlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeId
import es.wiyarmir.pizco.examples.dinner.SaveOperation
import es.wiyarmir.pizco.examples.dinner.ToolDecorator
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.session.InMemorySessionStore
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
