package es.wiyarmir.pizco.deathtest

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import org.json.JSONObject
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Process-death recovery, black box (design §5).
 *
 * This test runs in its **own** process, under its own application id, and knows the example app
 * only through `am start`, the resource ids its screen exposes and `run-as`. That is the whole
 * point: the app is killed from outside with `am kill`, relaunched over the same files, and every
 * assertion afterwards is about durable evidence — core's own session document and the app's ledger
 * — rather than about anything this test kept in memory across the death.
 *
 * Two cases, one per gate:
 * - **A** kills the app after core has persisted the unresolved WRITE record and before the domain
 *   effect. Recovery from the ledger must answer `DidNotHappen`, and the model's retry of the same
 *   `request_id` must then execute exactly once.
 * - **B** kills it after the item and its ledger entry are committed and before the tool returns
 *   success. Recovery must answer `Succeeded` with the stored output, and the retry must
 *   deduplicate without entering the tool.
 *
 * Both end with exactly one item and one ledger entry.
 *
 * ## Every wait is bounded, and nothing is coordinated by sleeping
 *
 * The app publishes a readiness node at each gate, so the kill happens at a point this test *knows*
 * the app reached. Waiting for a condition polls with a deadline and fails naming what it was
 * waiting for; `SystemClock.sleep` appears only as the interval between two polls of a real
 * condition, never as the synchronisation itself. In particular the death is not assumed: the pid
 * captured before the kill must disappear within [PID_TIMEOUT_MS], and the test fails naming it if
 * it does not — which is what makes `am kill` (a real process death) distinguishable from
 * `force-stop` (never used here) and from a kill that the system refused because the app was in the
 * foreground.
 */
@RunWith(AndroidJUnit4::class)
class ProcessDeathTest {

  private val device: UiDevice = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

  @Before
  fun wakeTheScreen() {
    device.wakeUp()
    device.pressHome()
  }

  @Test
  fun gateA_killedBeforeTheDomainEffect_recoversAsDidNotHappenAndTheRetryExecutesOnce() {
    runCase(case = "a", gate = "A", committedAtGate = false)
  }

  @Test
  fun gateB_killedAfterTheLedgerCommit_recoversAsSucceededAndTheRetryDeduplicates() {
    runCase(case = "b", gate = "B", committedAtGate = true)
  }

  /**
   * [committedAtGate] is the one difference between the two cases: at gate B the item and its
   * ledger entry are already on disk when the process dies, at gate A they are not. Every
   * expectation below is derived from it rather than branched on the gate name, so the two cases
   * cannot drift into asserting different things.
   */
  private fun runCase(case: String, gate: String, committedAtGate: Boolean) {
    val storage = "death-$case"
    val committed = if (committedAtGate) 1 else 0

    // A case starts from a fresh namespace. The *test* clears it; a launch never does, because the
    // relaunches below exist precisely to read what survived.
    shell("run-as $APP rm -rf files/ns/$storage")

    // ---- step 1: launch under the script, at the gate ------------------------------------
    launch(script = "call-then-respond", case = case, gate = gate, storage = storage)
    val firstInstance = awaitNodeText("process.instance")
    assertNotEquals("unminted", firstInstance, "the debug Application must have minted a token")
    val pid = pidOf(APP) ?: fail("the app has no pid after launch")
    // A fresh process under a fresh script: if `am start` had merely brought an existing task
    // forward, the extras would not have been read and these would carry the previous run's counts.
    assertEquals(0, nodeInt("script.requests"), "the launched process must be a fresh one")
    assertEquals(0, nodeInt("tool.executions"), "the launched process must be a fresh one")

    // ---- step 2: send, confirm, and wait for the gate -------------------------------------
    send("add a dozen milks")
    awaitText("phase.kind", "AwaitingConfirmation")
    click("approve")
    val readyTag = "gate.ready.$case.$gate"
    assertTrue(
      device.wait(Until.hasObject(By.res(readyTag)), GATE_TIMEOUT_MS),
      "the tool never reached $readyTag within ${GATE_TIMEOUT_MS}ms; the screen says " +
        "phase=${textOrNull("phase.kind")} result=${textOrNull("result.code")} " +
        "requests=${textOrNull("script.requests")} executions=${textOrNull("tool.executions")}" +
        "; the app's namespaces hold: ${shell("run-as $APP ls -R files/ns").trim()}" +
        "; the document is: ${shell("run-as $APP cat files/ns/$storage/sessions/default.json")}",
    )
    assertEquals(
      committed,
      nodeInt("ledger.count"),
      "at gate $gate the ledger entry is ${if (committedAtGate) "" else "not "}committed yet",
    )

    // ---- step 3: kill the process, and prove it died ---------------------------------------
    killAndAwaitDeath(pid)

    // ---- step 4: relaunch over the same namespace ------------------------------------------
    launch(script = "respond-only", case = case, gate = gate, storage = storage)
    val secondInstance = awaitNodeText("process.instance")
    assertNotEquals(
      firstInstance,
      secondInstance,
      "the relaunched app reports the same process instance token: it never died",
    )

    // ---- step 5: the barrier, the refused send, and resolving from the ledger ---------------
    awaitText("phase.kind", "RecoveryRequired")
    assertEquals("add_item", nodeText("recovery.tool"))
    assertEquals(OPERATION_KEY, nodeText("recovery.key"))
    assertEquals(
      "RECOVERY_REQUIRED",
      storedRunPhase(storage),
      "core's own session document must hold the paused run, not just the screen",
    )
    assertEquals(committed, nodeInt("item.count"))
    assertEquals(committed, nodeInt("ledger.count"))
    assertEquals(0, nodeInt("script.requests"), "reopening must not have asked the model anything")

    // A send while the run is paused: core refuses it before generating (RunResult.Failed with
    // invalid_resume), so no request reaches the adapter, the ledger does not move, and the
    // barrier is still there to resolve.
    send("try again")
    awaitText("result.code", "invalid_resume")
    assertEquals(0, nodeInt("script.requests"), "the refused send must not have reached the model")
    assertEquals(0, nodeInt("tool.executions"), "the refused send must not have run a tool")
    assertEquals(committed, nodeInt("ledger.count"), "the refused send must not change the ledger")
    assertEquals(committed, nodeInt("item.count"))
    assertEquals(
      "RecoveryRequired",
      nodeText("phase.kind"),
      "the refusal changed nothing in core, so the barrier must still be offered",
    )

    // Resolve from the app's own evidence: the ledger. Absent entry -> DidNotHappen (gate A),
    // present entry -> Succeeded with the output it stored (gate B).
    click("resolve")
    click("resolve-succeeded")
    awaitText("result.code", "completed")
    assertEquals("Idle", nodeText("phase.kind"))
    assertEquals(committed, nodeInt("item.count"), "gate $gate resolves to $committed item(s)")
    assertEquals(committed, nodeInt("ledger.count"))
    assertEquals(0, nodeInt("tool.executions"), "resolving must not re-enter the tool")

    // Which resolution the ledger gave, read out of core's document rather than inferred: at gate B
    // the ledger held the tool's own success output and `Succeeded` handed core exactly that, so
    // the result core never saw is now in the transcript. At gate A there was no entry, so
    // `DidNotHappen` must not have minted one.
    val resolved = document(storage).filterNot { it.isWhitespace() }
    val storedOutput = "\"total\":1"
    if (committedAtGate) {
      assertTrue(
        storedOutput in resolved,
        "Succeeded must carry the ledger's own stored output into core: $resolved",
      )
    } else {
      assertTrue(
        storedOutput !in resolved,
        "DidNotHappen must not mint a success core never had: $resolved",
      )
    }

    // ---- step 6: the model retries the same request_id, with no gate -------------------------
    val resolvedPid = pidOf(APP) ?: fail("the app has no pid before the second kill")
    killAndAwaitDeath(resolvedPid)

    launch(script = "call-same-request-id", case = case, gate = null, storage = storage)
    awaitText("phase.kind", "Idle")
    send("add a dozen milks")
    awaitText("phase.kind", "AwaitingConfirmation")
    click("approve")
    awaitText("result.code", "completed")

    // The named event first (design §5 step 6), then its consequence: `ActionDeduplicated` is what
    // core emits when the retry's operation key matches a resolved success, and the tool not being
    // entered is what follows from it. Asserting only the second would pass for any reason the tool
    // failed to run.
    assertEquals(
      if (committedAtGate) 1 else 0,
      nodeInt("action.deduplicated"),
      if (committedAtGate)
        "core must have emitted ActionDeduplicated for the retry of the resolved operation"
      else "an operation that did not happen has nothing to deduplicate against",
    )
    assertEquals(
      if (committedAtGate) 0 else 1,
      nodeInt("tool.executions"),
      if (committedAtGate)
        "the retry must deduplicate against the resolved success without entering the tool"
      else "the retry of an operation that did not happen must execute exactly once",
    )
    assertEquals(1, nodeInt("item.count"), "both cases end with exactly one item")
    assertEquals(1, nodeInt("ledger.count"), "both cases end with exactly one ledger entry")
  }

  // -- driving the app ---------------------------------------------------------------------

  private fun launch(script: String, case: String, gate: String?, storage: String) {
    // A launch only configures the app if the app is starting: the extras are read once, in
    // `onActivityPreCreated`, and `am start` against a live task brings the existing activity
    // forward instead of creating one. Every launch here is therefore a launch into a dead app.
    // Where the test has *just* killed the app this is a no-op, and it never stands in for the
    // kill the test asserts: step 3 and step 6 check the pid themselves before getting here.
    ensureNotRunning()
    val extras = buildString {
      append(" --es pizco.script $script")
      append(" --es pizco.case $case")
      if (gate != null) append(" --es pizco.gate $gate")
      append(" --es pizco.storage $storage")
    }
    // FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TASK. Without CLEAR_TASK, `am start` against a
    // task that already holds this activity relaunches it from the intent that *created* the task
    // and throws these extras away — so the app would run the previous launch's configuration while
    // every assertion below still looked plausible (R-177). The task is a record in the system, not
    // the app's state: clearing it destroys nothing the test is about, and the app's own files are
    // untouched.
    val output = shell("am start -W -f 0x10008000 -n $APP/$ACTIVITY$extras")
    assertTrue(
      "Error" !in output,
      "am start refused to launch the app under $script: $output",
    )
    // The screen is up once the app has drawn a phase at all; every wait below has its own bound.
    assertTrue(
      device.wait(Until.hasObject(By.res("phase.kind")), LAUNCH_TIMEOUT_MS),
      "the app's screen did not appear within ${LAUNCH_TIMEOUT_MS}ms of $script",
    )
    // The app must be running the configuration these extras named, and not a previous one.
    awaitText("launch.config", "$script/$case/${gate ?: "none"}/$storage")
  }

  private fun send(prompt: String) {
    node("prompt").text = prompt
    click("send")
  }

  private fun click(tag: String) {
    node(tag).click()
  }

  private fun node(tag: String): UiObject2 =
    device.wait(Until.findObject(By.res(tag)), NODE_TIMEOUT_MS)
      ?: fail("no node with resource id $tag within ${NODE_TIMEOUT_MS}ms")

  private fun nodeText(tag: String): String = node(tag).text.orEmpty()

  /** The node's text, or null when there is no such node. For diagnostics only. */
  private fun textOrNull(tag: String): String? = device.findObject(By.res(tag))?.text

  private fun nodeInt(tag: String): Int =
    nodeText(tag).toIntOrNull() ?: fail("$tag does not hold a number: '${nodeText(tag)}'")

  private fun awaitNodeText(tag: String): String {
    var last = ""
    if (
      await("$tag to hold a value") {
        last = device.findObject(By.res(tag))?.text.orEmpty()
        last.isNotEmpty()
      }
    ) {
      return last
    }
    fail("$tag never held a value")
  }

  private fun awaitText(tag: String, expected: String) {
    var last: String? = null
    val reached =
      await("$tag to become '$expected'") {
        last = device.findObject(By.res(tag))?.text
        last == expected
      }
    if (!reached) fail("$tag is '$last', not '$expected', after ${CONDITION_TIMEOUT_MS}ms")
  }

  /** Polls [condition] until it holds or the bound expires. Returns whether it held. */
  private fun await(what: String, condition: () -> Boolean): Boolean {
    val deadline = SystemClock.uptimeMillis() + CONDITION_TIMEOUT_MS
    while (SystemClock.uptimeMillis() < deadline) {
      if (condition()) return true
      SystemClock.sleep(POLL_INTERVAL_MS)
    }
    // One last look, so a condition that became true in the final interval is not lost.
    return condition().also { if (!it) println("timed out waiting for $what") }
  }

  // -- the process itself -------------------------------------------------------------------

  /** Ends the app if it is running, and proves it ended. Never `force-stop`. */
  private fun ensureNotRunning() {
    val pid = pidOf(APP) ?: return
    killAndAwaitDeath(pid)
  }

  private fun pidOf(packageName: String): String? =
    shell("pidof $packageName").trim().split(Regex("\\s+")).firstOrNull()?.takeIf {
      it.isNotEmpty()
    }

  /**
   * Presses home, kills the app, and proves the process [pid] is gone — the bounded wait that makes
   * the death real. A test that carried on without it would assert recovery against a process that
   * never died.
   *
   * `am kill` is a *request*: the system spares a process it considers too important to kill, and a
   * foreground app is exactly that. Leaving the foreground is asynchronous, so the kill is
   * re-issued on each poll rather than sent once into a window where it is guaranteed to be
   * refused. That does not weaken the check — an app kept in the foreground is never killable, and
   * this still fails at the bound naming the surviving pid — it only stops the test from racing the
   * home transition. `force-stop`, which kills unconditionally and is a different event from the
   * one under test, is never used.
   */
  private fun killAndAwaitDeath(pid: String) {
    device.pressHome()
    val deadline = SystemClock.uptimeMillis() + PID_TIMEOUT_MS
    while (SystemClock.uptimeMillis() < deadline) {
      shell("am kill $APP")
      if (pidOf(APP) == null) return
      SystemClock.sleep(POLL_INTERVAL_MS)
    }
    val survivor = pidOf(APP) ?: return
    fail(
      "am kill did not end $APP: pid $pid was captured before the kill and pid $survivor is " +
        "still alive after ${PID_TIMEOUT_MS}ms"
    )
  }

  /** Core's own session document for [storage], read through `run-as`. */
  private fun document(storage: String): String =
    shell("run-as $APP cat files/ns/$storage/sessions/default.json")

  /** `activeRun.phase` in core's own session document. */
  private fun storedRunPhase(storage: String): String {
    val path = "files/ns/$storage/sessions/default.json"
    val text = document(storage)
    assertTrue(text.trimStart().startsWith("{"), "$path is not readable JSON: $text")
    val state = JSONObject(text).getJSONObject("state")
    val activeRun =
      state.optJSONObject("activeRun") ?: fail("$path holds no active run: ${text.take(400)}")
    assertEquals(
      OPERATION_KEY.substringBefore(':'),
      activeRun.getJSONArray("actions").getJSONObject(0).getString("toolName"),
      "the barrier in the stored document must name the tool the screen names",
    )
    assertNull(
      state.optJSONObject("lastRun"),
      "the interrupted run must still be the active one, not an archived summary",
    )
    return activeRun.getString("phase")
  }

  private fun shell(command: String): String = device.executeShellCommand(command)

  private companion object {
    const val APP = "es.wiyarmir.pizco.example"
    const val ACTIVITY = "es.wiyarmir.pizco.example.ui.MainActivity"

    /** What `TestLaunch` scripts, and what `AddItemTool.operationKey` makes of it (R-128). */
    const val OPERATION_KEY = "add_item:death-request"

    const val LAUNCH_TIMEOUT_MS = 30_000L
    const val GATE_TIMEOUT_MS = 30_000L
    const val NODE_TIMEOUT_MS = 10_000L
    const val CONDITION_TIMEOUT_MS = 30_000L
    const val PID_TIMEOUT_MS = 10_000L
    const val POLL_INTERVAL_MS = 200L
  }
}
