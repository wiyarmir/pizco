package es.wiyarmir.pizco.example.session

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.example.config.AdapterHandle
import es.wiyarmir.pizco.example.domain.AddItemTool
import es.wiyarmir.pizco.example.domain.Item
import es.wiyarmir.pizco.example.domain.ListItemsTool
import es.wiyarmir.pizco.example.domain.NoInput
import es.wiyarmir.pizco.example.domain.ShoppingList
import es.wiyarmir.pizco.example.domain.ToolHooks
import es.wiyarmir.pizco.example.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.session.RunOutcome
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ToolRegistry
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.buildJsonObject

/** A WRITE tool that cannot tell whether it committed: the only way to reach RECOVERY_REQUIRED. */
private class UncertainTool : Tool<NoInput, String> {
  override val name: String = "flaky"
  override val version: Int = 1
  override val description: String = "Always uncertain."
  override val kind: ToolKind = ToolKind.WRITE
  override val inputSerializer: KSerializer<NoInput> = NoInput.serializer()
  override val outputSerializer: KSerializer<String> = String.serializer()
  override val inputSchema: Schema.Obj = Schema.Obj(properties = emptyMap(), required = emptySet())

  context(_: Raise<ToolFailure>)
  override suspend fun execute(input: NoInput, context: ToolContext): String =
    raise(ToolFailure.Uncertain("the write may or may not have landed"))
}

/** [SessionUiState] as the screen sees it, derived from real runs. */
class UiStateTest {
  private val mainDispatcher = StandardTestDispatcher()
  private lateinit var dir: File

  @BeforeTest
  fun setUp() {
    Dispatchers.setMain(mainDispatcher)
    dir = File.createTempFile("pizco-ui", "").apply { delete() }.also { it.mkdirs() }
  }

  @AfterTest
  fun tearDown() {
    Dispatchers.resetMain()
    dir.deleteRecursively()
  }

  private fun TestScope.owner(
    adapter: ScriptedModelAdapter,
    toolsFactory: (ShoppingList, ToolHooks) -> ToolRegistry = ::shoppingTools,
  ): SessionOwner =
    SessionOwner(
      SessionOwner.Deps(
        storeDir = dir,
        adapterFactory = { AdapterHandle(adapter) {} },
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        toolsFactory = toolsFactory,
      )
    )

  @Test
  fun streamedTextAccumulatesInOrderAndACompletedRunReturnsToIdle() =
    runTest(mainDispatcher) {
      val owner =
        owner(
          ScriptedModelAdapter(
            listOf(ScriptedModelAdapter.respond("hello", deltas = listOf("he", "ll", "o")))
          )
        )

      owner.send("say hello")
      owner.awaitIdle()
      advanceUntilIdle()

      val state = owner.state.value
      assertEquals("hello", state.streamedText)
      assertEquals(
        listOf("he", "ll", "o"),
        owner.recentEvents().filterIsInstance<RunEvent.TextDelta>().map { it.text },
      )
      assertEquals(Phase.Idle, state.phase)
      val lastRun = assertNotNull(state.lastRun)
      assertEquals(RunOutcome.COMPLETED, lastRun.outcome)
      assertNotNull(state.revision)
      owner.onCleared()
    }

  @Test
  fun anAwaitingConfirmationPhaseCarriesThePendingActionKey() =
    runTest(mainDispatcher) {
      val adapter =
        ScriptedModelAdapter(
          listOf(
            ScriptedModelAdapter.respond(
              text = "",
              calls = listOf(ScriptedModelAdapter.addItem("milk", 20, requestId = "req-1")),
            )
          )
        )
      val owner = owner(adapter)

      owner.send("add twenty milks")
      owner.awaitIdle()
      advanceUntilIdle()

      val phase = owner.state.value.phase
      assertIs<Phase.AwaitingConfirmation>(phase)
      assertEquals("add_item", phase.toolName)
      assertEquals(20, phase.quantity)
      assertEquals("Add 20 × milk?", phase.prompt)
      val required = owner.recentEvents().filterIsInstance<RunEvent.ConfirmationRequired>().single()
      assertEquals(required.pending.actionKey, phase.actionKey)
      // The policy paused before execution: nothing is in the repository.
      assertEquals(emptyList<Item>(), owner.state.value.items)
      owner.onCleared()
    }

  @Test
  fun aRecoveryRequiredPhaseCarriesTheActionKey() =
    runTest(mainDispatcher) {
      val adapter =
        ScriptedModelAdapter(
          listOf(
            ScriptedModelAdapter.respond(
              text = "",
              calls = listOf(ActionRequest(ActionId("a-1"), "flaky", buildJsonObject {})),
            )
          )
        )
      val owner =
        owner(adapter) { list, hooks ->
          ToolRegistry.build {
            add(AddItemTool(list, hooks))
            add(ListItemsTool(list))
            add(UncertainTool())
          }
        }

      owner.send("do the flaky thing")
      owner.awaitIdle()
      advanceUntilIdle()

      val phase = owner.state.value.phase
      assertIs<Phase.RecoveryRequired>(phase)
      assertEquals("flaky", phase.toolName)
      val started = owner.recentEvents().filterIsInstance<RunEvent.ActionStarted>().single()
      assertEquals(started.actionKey, phase.actionKey)
      owner.onCleared()
    }
}
