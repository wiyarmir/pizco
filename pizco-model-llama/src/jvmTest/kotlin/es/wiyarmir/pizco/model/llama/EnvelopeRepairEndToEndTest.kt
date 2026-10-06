package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.BudgetLimit
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.testing.EventRecorder
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking

/**
 * An invalid envelope is repaired by core's own budgeted loop, never by an adapter-local retry
 * (design §2.1). A real `Session` drives a real `LlamaAdapter` over a fake native layer that
 * answers with prose first and an envelope second.
 *
 * `runBlocking`, not `runTest`: the adapter's generation loop runs on `Dispatchers.IO`, and core
 * wraps a generation in `withTimeoutOrNull(remainingWall())`. Under a virtual clock that timeout
 * fires the moment the test dispatcher goes idle waiting for the real loop, so the run would end as
 * `Exhausted(WALL_DEADLINE)` before the first repair. Nothing here waits on time.
 */
class EnvelopeRepairEndToEndTest {

  private fun session(adapter: LlamaAdapter, budgets: Budgets) =
    Session(
      SessionId("session-repair"),
      SessionConfig(
        adapter = adapter,
        tools = ToolRegistry.build {},
        instructions = "be nice",
        store = InMemorySessionStore(),
        budgets = budgets,
      ),
    )

  private suspend fun adapter(fake: FakeNative): LlamaAdapter =
    LlamaEngine.open(fake, LlamaConfig(modelPath = "/models/pinned.gguf"), "0123456789abcdef")
      .adapter(constrained = true)

  @Test
  fun aMalformedEnvelopeIsRepairedWithinTheBudgetAndTheHintReachesTheSecondPrompt() = runBlocking {
    val fake =
      FakeNative(
        listOf(
          scriptOf("Sure, I can help with that."),
          scriptOf("""{"action":"respond","text":"done"}"""),
        )
      )
    val adapter = adapter(fake)
    val recorder = EventRecorder()

    val result = session(adapter, Budgets(maxRepairs = 1)).send("hi", recorder)

    val repair = recorder.ofType<RunEvent.RepairRequested>().single()
    assertEquals("model reported an error finish reason", repair.reason)
    assertEquals(2, fake.rendered.size, "the repair turn did not reach the engine")
    // The hint core sets for the repair turn is appended to the system message for that turn only.
    val secondSystemMessage = fake.rendered[1].second.first()
    assertContains(secondSystemMessage, repair.reason)
    assertEquals(false, fake.rendered[0].second.first().contains(repair.reason))

    val completed = assertIs<RunResult.Completed>(result)
    assertEquals("done", completed.text)
    assertEquals(LlamaCodes.NO_LEADING_OBJECT, adapter.diagnostics.rejections().single().reason)
  }

  @Test
  fun aMalformedEnvelopeWithNoRepairBudgetExhaustsTheRun() = runBlocking {
    val fake = FakeNative(listOf(scriptOf("Sure, I can help with that.")))
    val recorder = EventRecorder()

    val result = session(adapter(fake), Budgets(maxRepairs = 0)).send("hi", recorder)

    assertEquals(1, recorder.ofType<RunEvent.RepairRequested>().size)
    val exhausted = assertIs<RunResult.Exhausted>(result)
    assertEquals(BudgetLimit.REPAIRS, exhausted.limit)
    assertEquals(1, fake.rendered.size, "a repair turn ran with no budget for it")
  }
}
