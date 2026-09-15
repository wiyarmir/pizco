package es.wiyarmir.pizco.example.testing

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import es.wiyarmir.pizco.example.domain.AddItemInput
import es.wiyarmir.pizco.example.domain.ToolHooks
import es.wiyarmir.pizco.example.session.SessionOwner
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.tool.ToolContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The two death gates (design §4.2 and §5) and the nodes the black-box test reads them through.
 *
 * A gate is a point inside `add_item` at which the tool publishes a readiness node and then
 * suspends **for ever** (`awaitCancellation`). Nothing releases it: the only way out is the death
 * of the process, which is the event under test. The readiness node is what makes the kill precise
 * — the test never sleeps hoping the app got far enough.
 *
 * Gate A is `beforeCommit`. That is the point design §4.2 asks for — "after core has persisted the
 * unresolved write and before the domain effect" — because `TurnEngine.executeAction` persists the
 * action record as `Started` with the run in `EXECUTING`, and only then invokes the tool (R-176).
 * Gate B is `afterCommit`: the item and its ledger entry are on disk in one document write, and the
 * tool has not yet returned success to core.
 */
object DeathGates {

  private val _ready = MutableStateFlow<String?>(null)

  /** The readiness tag currently published, or null before a gate is reached. */
  val ready: StateFlow<String?> = _ready.asStateFlow()

  private val _configuration = MutableStateFlow("none")

  /**
   * The configuration this process is actually running, as `<script>/<case>/<gate>/<storage>`.
   *
   * It exists because a launch's extras are easy to lose without anything looking wrong: `am start`
   * against an existing task recreates the activity from the intent that *created* the task and
   * drops the new extras, so a test can drive an app that is quietly still running the previous
   * case's configuration and still see plausible results (R-177). The launcher asserts this node
   * against what it asked for, so that failure is loud.
   */
  val configuration: StateFlow<String> = _configuration.asStateFlow()

  private val _requests = MutableStateFlow(0)

  /** How many requests the scripted adapter has been given in this process. */
  val requests: StateFlow<Int> = _requests.asStateFlow()

  private val _executions = MutableStateFlow(0)

  /**
   * How many times `add_item` has actually been **entered** in this process.
   *
   * This is the invocation count design §5 step 6 turns on: a retry of the same operation key
   * executes the tool once where the first attempt did not happen (gate A) and never enters it at
   * all where core deduplicates against the resolved success (gate B). The ledger says what the
   * effect was; this says whether the tool ran, and the two together are the whole of the claim.
   */
  val executions: StateFlow<Int> = _executions.asStateFlow()

  /**
   * The test tag — and, through `testTagsAsResourceId`, the resource id — of a gate's readiness.
   */
  fun tag(case: String, gate: TestLaunch.Gate): String = "gate.ready.$case.$gate"

  internal fun recordRequest() {
    _requests.update { it + 1 }
  }

  /** How [configuration] is spelled, in the launcher's terms and the app's alike. */
  fun describe(configuration: TestLaunch.Configuration): String =
    with(configuration) { "${script.value}/$case/${gate?.name ?: "none"}/$storage" }

  /** A fresh process starts at zero; so does a fresh configuration within one. */
  internal fun reset(configuration: TestLaunch.Configuration) {
    _configuration.value = describe(configuration)
    _ready.value = null
    _requests.value = 0
    _executions.value = 0
  }

  /**
   * [ToolHooks] that count every entry into `add_item` and, when the configuration names one, stop
   * it for ever at that gate. The count is kept even with no gate: step 6 launches without one and
   * the count is exactly what it asserts.
   */
  fun hooks(configuration: TestLaunch.Configuration): ToolHooks {
    val gate = configuration.gate
    val tag = gate?.let { tag(configuration.case, it) }
    return object : ToolHooks {
      override suspend fun beforeCommit(input: AddItemInput, context: ToolContext) {
        _executions.update { it + 1 }
        if (gate == TestLaunch.Gate.A) park(checkNotNull(tag))
      }

      override suspend fun afterCommit(input: AddItemInput, context: ToolContext) {
        if (gate == TestLaunch.Gate.B) park(checkNotNull(tag))
      }
    }
  }

  private suspend fun park(tag: String): Nothing {
    _ready.value = tag
    awaitCancellation()
  }
}

/**
 * The nodes the death test reads, drawn at the bottom of the screen through
 * [es.wiyarmir.pizco.example.ui.TestOverlay]:
 * - `process.instance`: the token this process minted at `Application.onCreate`. A relaunch that
 *   reports the same token never died.
 * - `script.requests`: how many requests the scripted adapter has been given. Design §5 step 5
 *   asserts this stays 0 across the refused send, which is how "core refused before generating" is
 *   proved rather than assumed.
 * - `tool.executions`: how many times `add_item` was entered in this process (design §5 step 6).
 * - `action.deduplicated`: how many `RunEvent.ActionDeduplicated` core has emitted for the current
 *   operation. Design §5 step 6 names that event, and the invocation count beside it is a
 *   consequence of it rather than the event itself, so both are asserted.
 * - `launch.config`: the configuration this process is running, which the launcher checks against
 *   the extras it passed.
 * - the gate readiness node, whose *tag* carries the case and gate, so waiting for it cannot be
 *   satisfied by the other case's gate.
 */
@Composable
fun DeathTestNodes(owner: SessionOwner) {
  val ready by DeathGates.ready.collectAsStateWithLifecycle()
  val requests by DeathGates.requests.collectAsStateWithLifecycle()
  val executions by DeathGates.executions.collectAsStateWithLifecycle()
  val configuration by DeathGates.configuration.collectAsStateWithLifecycle()
  val collected by owner.eventLog.collectAsStateWithLifecycle()
  val deduplicated = collected.events.count { it is RunEvent.ActionDeduplicated }
  Column {
    Text(text = ProcessInstance.token, modifier = Modifier.testTag("process.instance"))
    Text(text = configuration, modifier = Modifier.testTag("launch.config"))
    Text(text = "$requests", modifier = Modifier.testTag("script.requests"))
    Text(text = "$executions", modifier = Modifier.testTag("tool.executions"))
    Text(text = "$deduplicated", modifier = Modifier.testTag("action.deduplicated"))
    ready?.let { tag -> Text(text = "ready", modifier = Modifier.testTag(tag)) }
  }
}
