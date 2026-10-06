package es.wiyarmir.pizco.example.instrumented

import android.os.Build
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.example.config.AdapterConfig
import es.wiyarmir.pizco.example.config.DefaultAdapterFactory
import es.wiyarmir.pizco.example.config.HttpConfig
import es.wiyarmir.pizco.example.session.OperationStart
import es.wiyarmir.pizco.example.session.SessionOwner
import es.wiyarmir.pizco.example.testing.StoredSessions
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The live subset (spec §4 item 14): the same app, the same ViewModel and the same store, but the
 * real `OpenAiChatAdapter` over OkHttp against a server the maintainer is running on the emulator's
 * host, reached at `10.0.2.2` (cleartext for that host alone, debug manifest only).
 *
 * It is configured by **instrumentation arguments**, never by `BuildConfig` and never by the app's
 * own settings: `pizcoBaseUrl`, `pizcoModel` and the optional `pizcoApiKey`, forwarded from
 * `-PpizcoLiveBaseUrl` / `-PpizcoLiveModel` / `-PpizcoLiveApiKey` by `app/build.gradle.kts`. With
 * no arguments every test here is **skipped** through `Assume`, with the reason printed — never
 * silently passed — and `build.sh`'s `PIZCO_LIVE=1` path fails the whole run if a live test was
 * skipped, so a recorded live run is always a live run that happened.
 *
 * Nothing here asserts on generated text: a live model's words are its own. The assertions are that
 * a tool call happened and left a domain effect, that deltas arrived, that a cancellation after the
 * first delta ends the run without a result, and that the store's revision advances.
 */
@RunWith(AndroidJUnit4::class)
class LiveSubsetTest {

  private lateinit var dir: File
  private lateinit var owner: SessionOwner

  @Before
  fun requireALiveServer() {
    val arguments: Bundle = InstrumentationRegistry.getArguments()
    val baseUrl = arguments.getString(ARG_BASE_URL)?.takeIf { it.isNotBlank() }
    val model = arguments.getString(ARG_MODEL)?.takeIf { it.isNotBlank() }
    val reason =
      "the live subset needs instrumentation arguments $ARG_BASE_URL and $ARG_MODEL " +
        "(run examples/android/build.sh with PIZCO_LIVE=1); got baseUrl=$baseUrl model=$model"
    if (baseUrl == null || model == null) println("SKIPPED LiveSubsetTest: $reason")
    Assume.assumeTrue(reason, baseUrl != null && model != null)

    if (labelPrinted.compareAndSet(false, true)) {
      println(
        "live subset target: emulator API ${Build.VERSION.SDK_INT} ${Build.SUPPORTED_ABIS[0]}"
      )
      println("live subset model: $model at $baseUrl")
    }

    dir =
      File(
          InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
          "pizco-live-${System.nanoTime()}",
        )
        .apply { mkdirs() }
    owner =
      SessionOwner(
        SessionOwner.Deps(
          storeDir = dir,
          adapterConfig =
            AdapterConfig.Http(HttpConfig(baseUrl, model, arguments.getString(ARG_API_KEY))),
          adapterFactory = DefaultAdapterFactory,
          sessionId = LIVE_SESSION_ID,
        )
      )
  }

  @After
  fun tearDown() {
    if (this::owner.isInitialized) owner.onCleared()
    if (this::dir.isInitialized) dir.deleteRecursively()
  }

  @Test
  fun aPromptAskingForAnAdditionCallsTheHostToolAndLeavesTheItemInTheRepository() = runBlocking {
    send("Add two milks to my shopping list. Use the add_item tool.")

    val started =
      owner.recentEvents().filterIsInstance<RunEvent.ActionStarted>().filter {
        it.toolName == "add_item"
      }
    assertTrue(started.isNotEmpty(), "the model never called add_item: ${summarise()}")
    val completed =
      owner
        .recentEvents()
        .filterIsInstance<RunEvent.ActionCompleted>()
        // ActionKey is opaque; correlate completion with the add_item invocation above.
        .filter { completed -> started.any { it.actionKey == completed.actionKey } }
        .also { assertTrue(it.isNotEmpty(), "add_item never completed: ${summarise()}") }
    assertTrue(
      completed.any { it.outcome is ToolOutcome.Success },
      "add_item completed but never successfully: ${summarise()}",
    )

    // The domain effect, which is the point: the host's own repository holds the item.
    assertTrue(owner.list.items.value.isNotEmpty(), "no item reached the repository")
    assertTrue(owner.list.ledger.isNotEmpty(), "no committed operation reached the ledger")
  }

  @Test
  fun theModelStreams() = runBlocking {
    send("In one short sentence, say what a shopping list is for.")

    val deltas = owner.recentEvents().filterIsInstance<RunEvent.TextDelta>()
    assertTrue(deltas.isNotEmpty(), "the adapter produced no TextDelta: ${summarise()}")
  }

  @Test
  fun cancellingAfterTheFirstDeltaEndsTheRunWithNoResult() = runBlocking {
    assertEquals(
      OperationStart.Started,
      owner.send("Write a long, detailed explanation of how to plan a week of groceries."),
    )

    // Wait for real evidence that generation started rather than for a duration: the M3.1 lesson
    // is that a cancellation timed by a sleep either lands before the stream opened or after it
    // finished, and tests neither.
    // A RunFinished before any delta means the server never streamed — a failure, not a wait.
    val observed =
      awaitEvent("the first TextDelta") { events ->
        events.firstOrNull { it is RunEvent.TextDelta || it is RunEvent.RunFinished }
      }
    val firstDelta =
      observed as? RunEvent.TextDelta
        ?: fail("the run ended before any TextDelta arrived: ${summarise()}")
    val runId = firstDelta.runId

    owner.cancel()
    withTimeout(AWAIT_MILLIS) { owner.awaitIdle() }

    assertTrue(
      owner.recentEvents().filterIsInstance<RunEvent.RunFinished>().none { it.runId == runId },
      "a cancelled run finishes with no result: ${summarise()}",
    )
  }

  @Test
  fun aRecreatedSessionReopensThePersistedRevisionAndTheNextRunAdvancesIt() = runBlocking {
    send("Say hello.")
    // Exactly consumer item 10's shape (R-138): the store file is the authority and the published
    // SessionUiState follows it a moment later, because the combine that builds it runs on the
    // ViewModel's own scope and settles after `awaitIdle()` returns. Read the persisted revision,
    // then wait for the state to agree — never sample `state.value` the instant `send` returns.
    val afterFirstRun =
      assertNotNull(storedRevision(), "no revision was persisted after the first run")
    awaitRevision("the published revision to catch up with the store", afterFirstRun)

    assertEquals(OperationStart.Started, owner.recreateSession())
    withTimeout(AWAIT_MILLIS) { owner.awaitIdle() }
    assertEquals(
      afterFirstRun,
      storedRevision(),
      "reopening a clean state returns the persisted revision, it does not rewrite it",
    )
    awaitRevision("the reopened revision", afterFirstRun)

    send("Say hello again.")
    val afterSecondRun = assertNotNull(storedRevision())
    assertTrue(
      afterSecondRun > afterFirstRun,
      "the recreated session writes on: $afterSecondRun should be past $afterFirstRun",
    )
    awaitRevision("the advanced revision", afterSecondRun)
  }

  /** The revision in the store file the app itself wrote, or null if it has never been written. */
  private fun storedRevision(): Long? = StoredSessions.revision(dir, LIVE_SESSION_ID)

  /**
   * Waits for the published [es.wiyarmir.pizco.example.session.SessionUiState] to reach a revision.
   */
  private suspend fun awaitRevision(description: String, expected: Long) {
    withTimeoutOrNull(LIVE_MILLIS) { owner.state.first { it.revision == expected } }
      ?: fail("timed out waiting for $description ($expected): ${summarise()}")
  }

  /**
   * A live turn, bounded by [LIVE_MILLIS] rather than the subset's own 10 s, and required to have
   * *completed*: a run that ended `Failed(model_error)` because nothing answered is not live
   * evidence, and every assertion after it would be measuring the app talking to itself.
   */
  private suspend fun send(text: String) {
    assertEquals(OperationStart.Started, owner.send(text), "the owner refused the operation")
    withTimeoutOrNull(LIVE_MILLIS) { owner.awaitIdle() }
      ?: fail("the live run did not finish within ${LIVE_MILLIS}ms: ${summarise()}")
    val finished =
      owner.recentEvents().filterIsInstance<RunEvent.RunFinished>().lastOrNull()
        ?: fail("the live run emitted no RunFinished: ${summarise()}")
    assertIs<RunResult.Completed>(finished.result, "the live run did not complete: ${summarise()}")
  }

  private suspend fun <T : Any> awaitEvent(description: String, pick: (List<RunEvent>) -> T?): T {
    val found =
      withTimeoutOrNull(LIVE_MILLIS) {
        var value = pick(owner.recentEvents())
        while (value == null) {
          delay(POLL_MILLIS)
          value = pick(owner.recentEvents())
        }
        value
      }
    return found ?: fail("timed out waiting for $description: ${summarise()}")
  }

  /** What core emitted, by type, for a failure message that says something. */
  private fun summarise(): String =
    "phase=${owner.state.value.phase} events=" +
      owner.recentEvents().groupingBy { it::class.simpleName }.eachCount()

  private companion object {
    /** The session id, and therefore the store file's name, for every live case. */
    const val LIVE_SESSION_ID = "live"

    const val ARG_BASE_URL = "pizcoBaseUrl"
    const val ARG_MODEL = "pizcoModel"
    const val ARG_API_KEY = "pizcoApiKey"

    /** A live model is slower than a script; every wait here is bounded by this instead. */
    const val LIVE_MILLIS: Long = 120_000

    const val POLL_MILLIS: Long = 50

    val labelPrinted = AtomicBoolean(false)
  }
}
