package es.wiyarmir.pizco.example.instrumented

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.example.config.AdapterHandle
import es.wiyarmir.pizco.example.config.HttpConfig
import es.wiyarmir.pizco.example.config.NoModelAdapter
import es.wiyarmir.pizco.example.domain.Item
import es.wiyarmir.pizco.example.session.OperationStart
import es.wiyarmir.pizco.example.session.Phase
import es.wiyarmir.pizco.example.session.SessionOwner
import es.wiyarmir.pizco.example.session.SessionUiState
import es.wiyarmir.pizco.example.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.example.testing.ScriptedStep
import es.wiyarmir.pizco.example.testing.StoredSessions
import es.wiyarmir.pizco.example.ui.MainActivity
import es.wiyarmir.pizco.session.RunOutcome
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.tool.ToolContext
import java.io.File
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.fail
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Consumer subset items 12 and 13: the two that need a real `Activity`.
 *
 * These drive `MainActivity` itself, because what item 12 asserts *is* that the activity obtains
 * its owner from its own `ViewModelStore` and therefore keeps it — and the run in flight — across
 * recreation. The activity builds its owner through `SessionOwner.Factory`, so the scripted adapter
 * and the gate reach it through that factory's test seam (R-123) rather than through a factory the
 * test hands the activity, which would defeat the very retention under test.
 *
 * The driver is [runBlocking] against the real `Dispatchers.Main` for the same reason as the rest
 * of the subset (R-122); the Compose rule is the *empty* one, because the activity is launched by
 * the test after the seam is set, not by a rule before `@Before` runs.
 */
@RunWith(AndroidJUnit4::class)
class ActivityConsumerTest {

  @get:Rule val compose = createEmptyComposeRule()

  private val dir: File =
    File(
        InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
        "pizco-activity-${System.nanoTime()}",
      )
      .apply { mkdirs() }

  private val gate = Gate()

  private val executions = Collections.synchronizedList(mutableListOf<ToolContext>())

  private var scenario: ActivityScenario<MainActivity>? = null

  @After
  fun tearDown() {
    gate.releaseAll()
    scenario?.close()
    // The seam is static, so a test that forgot to install it — or one that leaked it into the
    // next test — must fail here rather than quietly hand the app's real deps to an activity.
    assertNotNull(
      SessionOwner.Factory.depsOverride,
      "the seam was not installed by this test, or something else cleared it first",
    )
    SessionOwner.Factory.depsOverride = null
    assertNull(SessionOwner.Factory.depsOverride, "the seam must not outlive the test")
    // The settings item drives the real sheet, which writes the app's real SharedPreferences.
    // Clearing them keeps one test out of the next one's configuration, and out of the installed
    // app's (R-59: a key entered on a device must not survive a test run).
    InstrumentationRegistry.getInstrumentation()
      .targetContext
      .getSharedPreferences(SessionOwner.PREFERENCES, Context.MODE_PRIVATE)
      .edit()
      .clear()
      .commit()
    dir.deleteRecursively()
  }

  /**
   * Installs the seam and launches the activity. Everything the owner needs is fixed here, before
   * the activity exists, because the owner is built in `onCreate`.
   */
  private fun launch(steps: List<ScriptedStep>): ActivityScenario<MainActivity> {
    val adapter = ScriptedModelAdapter(steps)
    SessionOwner.Factory.depsOverride = {
      SessionOwner.Deps(
        storeDir = dir,
        adapterFactory = { AdapterHandle(adapter) {} },
        sessionId = SESSION_ID,
        toolHooks = GatedHooks(before = gate, record = { executions += it }),
      )
    }
    return ActivityScenario.launch(MainActivity::class.java).also { scenario = it }
  }

  /**
   * The app as it ships with no configuration at all: the owner's own default adapter factory picks
   * [NoModelAdapter], and nothing about the owner is substituted but its store directory.
   */
  private fun launchUnconfigured(): ActivityScenario<MainActivity> {
    SessionOwner.Factory.depsOverride = {
      SessionOwner.Deps(storeDir = dir, sessionId = SESSION_ID)
    }
    return ActivityScenario.launch(MainActivity::class.java).also { scenario = it }
  }

  /** The owner the activity is using: its own `ViewModelStore` entry, never a fresh one. */
  private fun ActivityScenario<MainActivity>.owner(): SessionOwner {
    lateinit var owner: SessionOwner
    onActivity { activity ->
      owner = ViewModelProvider(activity, SessionOwner.Factory(activity))[SessionOwner::class.java]
    }
    return owner
  }

  private fun awaitPhase(owner: SessionOwner, description: String, predicate: (Phase) -> Boolean) =
    runBlocking {
      withTimeoutOrNull(AWAIT_MILLIS) { owner.state.first { predicate(it.phase) } }
        ?: fail("timed out waiting for $description; last state was ${owner.state.value}")
    }

  private fun awaitState(
    owner: SessionOwner,
    description: String,
    predicate: (SessionUiState) -> Boolean,
  ): SessionUiState = runBlocking {
    withTimeoutOrNull(AWAIT_MILLIS) { owner.state.first(predicate) }
      ?: fail("timed out waiting for $description; last state was ${owner.state.value}")
  }

  private fun awaitTag(tag: String) {
    compose.waitUntil(AWAIT_MILLIS) {
      compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }
  }

  // -- 12. Activity recreation --------------------------------------------------------------------

  @Test
  fun item12_activityRecreationKeepsTheSameRunAndTheToolExecutesOnce() {
    val scenario =
      launch(
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls = listOf(ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1")),
          ),
          // Streamed after the gate is released, so the deltas land on the *new* activity's screen.
          ScriptedModelAdapter.respond(text = "added milk", deltas = listOf("added ", "milk")),
        )
      )
    val owner = scenario.owner()

    assertEquals(OperationStart.Started, owner.send("add two milks"))
    runBlocking { withTimeout(AWAIT_MILLIS) { gate.reached().await() } }
    val runningBefore =
      awaitPhase(owner, "the run to start") { it is Phase.Running && it.runId != null }
    val runId = assertNotNull((runningBefore.phase as Phase.Running).runId)
    assertEquals(runId, activeRunId(owner), "the run is active in the session's own snapshot")

    // The activity goes away and comes back while the tool is still suspended at the gate.
    scenario.recreate()

    val recreated = scenario.owner()
    assertSame(owner, recreated, "the ViewModel is retained across activity recreation")
    assertEquals(runId, activeRunId(recreated), "the same run is still active")
    assertEquals(1, gate.arrivals, "recreation did not restart the tool")

    gate.release().complete(Unit)
    runBlocking { withTimeout(AWAIT_MILLIS) { recreated.awaitIdle() } }

    assertEquals(1, executions.size, "the tool executed exactly once across the recreation")
    assertEquals(listOf(Item("milk", 2)), recreated.list.items.value)
    assertEquals(1, recreated.list.ledger.size)

    // The new activity's screen draws both the item the retained repository holds and the text the
    // retained collector streamed after the recreation.
    awaitTag("item-milk")
    compose.onNodeWithTag("item-milk").assertTextEquals("2 × milk")
    compose.waitUntil(AWAIT_MILLIS) {
      compose.onAllNodesWithTag("streamed").fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithTag("streamed").assertTextEquals("added milk")
  }

  // -- 13. Compose interaction --------------------------------------------------------------------

  @Test
  fun item13_typingAndSendingStreamsTextAddsTheItemAndEnablesCancelOnlyWhileRunning() {
    val scenario =
      launch(
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls = listOf(ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1")),
          ),
          ScriptedModelAdapter.respond(text = "added milk", deltas = listOf("added ", "milk")),
        )
      )
    val owner = scenario.owner()

    compose.onNodeWithTag("cancel").assertIsNotEnabled()

    compose.onNodeWithTag("prompt").performTextInput("add two milks")
    compose.onNodeWithTag("send").performClick()

    // The tool is suspended at the gate, so the run is unambiguously in flight here.
    runBlocking { withTimeout(AWAIT_MILLIS) { gate.reached().await() } }
    awaitPhase(owner, "the run to start") { it is Phase.Running && it.runId != null }
    compose.waitForIdle()
    compose.onNodeWithTag("cancel").assertIsEnabled()

    gate.release().complete(Unit)
    runBlocking { withTimeout(AWAIT_MILLIS) { owner.awaitIdle() } }
    awaitPhase(owner, "idle after the run") { it is Phase.Idle }

    awaitTag("item-milk")
    compose.onNodeWithTag("item-milk").assertTextEquals("2 × milk")
    compose.onNodeWithTag("streamed").assertTextEquals("added milk")
    // The run streamed its whole answer, so the terminal text repeats the accumulation and the
    // answer block is not drawn at all: the answer appears once (R-147).
    assertEquals("added milk", owner.state.value.terminalText)
    compose.onNodeWithTag("answer").assertDoesNotExist()
    compose.onNodeWithTag("cancel").assertIsNotEnabled()
  }

  // -- Review round: the controls the three UI findings are about ---------------------------------

  /**
   * Cancelling a gated WRITE leaves core at a `RECOVERY_REQUIRED` barrier, and Resolve is the only
   * control that clears it. Before the fix the screen went back to `Idle` and offered nothing.
   */
  @Test
  fun reviewItem_cancellingAGatedWriteOffersResolve() {
    val scenario =
      launch(
        listOf(
          ScriptedModelAdapter.respond(
            text = "",
            calls = listOf(ScriptedModelAdapter.addItem("milk", 2, requestId = "req-1")),
          ),
          ScriptedModelAdapter.respond("nothing was committed"),
        )
      )
    val owner = scenario.owner()

    compose.onNodeWithTag("prompt").performTextInput("add two milks")
    compose.onNodeWithTag("send").performClick()
    runBlocking { withTimeout(AWAIT_MILLIS) { gate.reached().await() } }
    compose.waitForIdle()
    compose.onNodeWithTag("cancel").performClick()

    val phase = awaitPhase(owner, "the recovery barrier") { it is Phase.RecoveryRequired }.phase
    val barrier = (phase as Phase.RecoveryRequired).actionKey

    // The durable fact the screen is now agreeing with.
    val stored = assertNotNull(StoredSessions.read(dir, SESSION_ID))
    val run = assertNotNull(stored.activeRun)
    assertEquals(RunPhase.RECOVERY_REQUIRED, run.phase)
    assertEquals(barrier, run.recoveryActionKey)

    awaitTag("resolve")
    compose.onNodeWithTag("resolve").assertIsDisplayed().assertIsEnabled()
    compose.onNodeWithTag("phase").assertTextEquals("Recovery required")
  }

  /**
   * The unconfigured app answers, and its answer reaches the screen: the no-model adapter streams
   * nothing, so its message arrives as the run's terminal text and the `answer` node is what draws
   * it, while the streamed transcript stays empty (R-147).
   */
  @Test
  fun reviewItem_theUnconfiguredAppShowsTheNoModelInstructions() {
    val scenario = launchUnconfigured()
    val owner = scenario.owner()

    compose.onNodeWithTag("adapter").assertTextEquals("Model: no-model")
    compose.onNodeWithTag("prompt").performTextInput("add two milks")
    compose.onNodeWithTag("send").performClick()

    awaitState(owner, "the no-model answer") { it.terminalText == NoModelAdapter.MESSAGE }
    awaitPhase(owner, "idle after the turn") { it is Phase.Idle }
    compose.waitForIdle()
    compose.onNodeWithTag("answer").assertTextEquals(NoModelAdapter.MESSAGE)
    compose.onNodeWithTag("streamed").assertTextEquals("")
    // The turn completed rather than failing `adapter_unsupported` before the adapter was called.
    assertEquals(RunOutcome.COMPLETED, assertNotNull(owner.state.value.lastRun).outcome)
  }

  /**
   * Saved settings reach the owner that is running: Save writes the preferences *and* applies them,
   * so the adapter identity on screen changes without relaunching the app. Nothing is sent — no run
   * is started here — so the endpoint below never has to exist.
   */
  @Test
  fun reviewItem_savingSettingsReconfiguresTheRunningApp() {
    val scenario = launchUnconfigured()
    val owner = scenario.owner()

    compose.onNodeWithTag("adapter").assertTextEquals("Model: no-model")
    compose.onNodeWithTag("settings").performClick()
    awaitTag("settings-save")
    compose.onNodeWithTag("settings-base-url").performTextInput(BASE_URL)
    compose.onNodeWithTag("settings-model").performTextInput(MODEL)
    compose.onNodeWithTag("settings-save").performClick()

    val identity = "openai-chat:$MODEL@$BASE_URL"
    awaitState(owner, "the reconfigured adapter") { it.adapterIdentity == identity }
    compose.waitForIdle()
    compose.onNodeWithTag("adapter").assertTextEquals("Model: $identity")
    // Reconfiguring is not a run: no request was made and the session is idle over the same store.
    assertNull(owner.state.value.lastRun, "applying settings must not start a run")
    assertEquals(Phase.Idle, owner.state.value.phase)
    // The preferences carry the same configuration, so the next owner resolves it too.
    val prefs =
      InstrumentationRegistry.getInstrumentation()
        .targetContext
        .getSharedPreferences(SessionOwner.PREFERENCES, Context.MODE_PRIVATE)
    assertEquals(BASE_URL, prefs.getString(HttpConfig.KEY_BASE_URL, null))
    assertEquals(MODEL, prefs.getString(HttpConfig.KEY_MODEL, null))
  }

  private fun activeRunId(owner: SessionOwner): RunId? =
    owner.sessionForTests.snapshots.value?.state?.activeRun?.runId

  private companion object {
    /** Never contacted: the settings item applies a configuration, it does not start a run. */
    const val BASE_URL = "http://10.0.2.2:11434/v1"
    const val MODEL = "llama"
  }
}
