package es.wiyarmir.pizco.example.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import es.wiyarmir.pizco.example.session.Phase
import es.wiyarmir.pizco.example.session.SessionOwner
import es.wiyarmir.pizco.example.session.displayAnswer
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.RecoveryResolution
import kotlinx.coroutines.launch

/**
 * The whole app. Every control carries a `testTag`, because the instrumented tests drive this
 * screen and assert on the repository, not on the text a model produced.
 */
@Composable
fun SessionScreen(owner: SessionOwner, modifier: Modifier = Modifier) {
  val state by owner.state.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  // Saveable, not remember: the ViewModel survives activity recreation, and so must the half-typed
  // prompt and whichever sheet or dialog is open.
  var prompt by rememberSaveable { mutableStateOf("") }
  var settingsOpen by rememberSaveable { mutableStateOf(false) }
  var resolveOpen by rememberSaveable { mutableStateOf(false) }
  val phase = state.phase

  Column(
    modifier = modifier.fillMaxSize().padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(text = phaseLabel(phase), modifier = Modifier.testTag("phase"))
    // The machine-readable half of the same three facts. The black-box death test drives this
    // screen through UI Automator and reads node text, so the phase kind, the barrier's tool and
    // its operation key, and the code of the last result core returned each get a node of their
    // own with a stable value, instead of being parsed out of a sentence meant for a person.
    Text(text = phaseKind(phase), modifier = Modifier.testTag("phase.kind"))
    if (phase is Phase.RecoveryRequired) {
      Text(text = phase.toolName, modifier = Modifier.testTag("recovery.tool"))
      Text(text = phase.operationKey ?: "", modifier = Modifier.testTag("recovery.key"))
    }
    Text(text = state.lastResultCode ?: "", modifier = Modifier.testTag("result.code"))
    state.lastRefusal?.let { refusal ->
      Text(
        text = "Refused (${state.busyRefusals} while busy): $refusal",
        modifier = Modifier.testTag("refusal"),
      )
    }

    TextField(
      value = prompt,
      onValueChange = { prompt = it },
      label = { Text("Prompt") },
      modifier = Modifier.fillMaxWidth().testTag("prompt"),
    )

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(
        onClick = {
          owner.send(prompt)
          prompt = ""
        },
        modifier = Modifier.testTag("send"),
      ) {
        Text("Send")
      }
      OutlinedButton(
        onClick = { scope.launch { owner.cancel() } },
        enabled = phase is Phase.Running,
        modifier = Modifier.testTag("cancel"),
      ) {
        Text("Cancel")
      }
      OutlinedButton(
        onClick = { owner.recreateSession() },
        enabled = phase is Phase.Idle || phase is Phase.Failed || phase is Phase.AwaitingInput,
        modifier = Modifier.testTag("recreate"),
      ) {
        Text("Recreate session")
      }
      OutlinedButton(onClick = { settingsOpen = true }, modifier = Modifier.testTag("settings")) {
        Text("Settings")
      }
    }

    if (phase is Phase.AwaitingConfirmation) {
      Text(phase.prompt)
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
          onClick = { owner.resume(ConfirmationDecision.Approve(phase.actionKey)) },
          modifier = Modifier.testTag("approve"),
        ) {
          Text("Approve")
        }
        OutlinedButton(
          onClick = { owner.resume(ConfirmationDecision.Reject(phase.actionKey)) },
          modifier = Modifier.testTag("reject"),
        ) {
          Text("Reject")
        }
      }
    }

    if (phase is Phase.RecoveryRequired) {
      Button(onClick = { resolveOpen = true }, modifier = Modifier.testTag("resolve")) {
        Text("Resolve ${phase.toolName}")
      }
    }

    Text(text = state.streamedText, modifier = Modifier.fillMaxWidth().testTag("streamed"))

    // The terminal answer or question, drawn only when the streamed transcript does not already
    // hold it (R-149): a run that streamed its whole answer would otherwise print it twice, while a
    // question asked after a streamed preamble has nowhere else to appear. The prompt field above
    // is how the user answers it — `send` is what core expects for an AwaitingInput run.
    displayAnswer(state.streamedText, state.terminalText)?.let { answer ->
      Text(text = answer, modifier = Modifier.fillMaxWidth().testTag("answer"))
    }

    Text(text = "Model: ${state.adapterIdentity}", modifier = Modifier.testTag("adapter"))

    Text("Items (${state.items.size}), ledger ${state.ledgerSize}, revision ${state.revision}")
    Text(text = "${state.items.size}", modifier = Modifier.testTag("item.count"))
    Text(text = "${state.ledgerSize}", modifier = Modifier.testTag("ledger.count"))
    LazyColumn(modifier = Modifier.fillMaxWidth().testTag("items")) {
      items(state.items) { item ->
        Text(
          text = "${item.quantity} × ${item.name}",
          modifier = Modifier.testTag("item-${item.name}"),
        )
      }
    }

    // Null in the app; the debug test configuration draws its readiness and process-instance
    // nodes here. See TestOverlay.
    TestOverlay.content?.invoke(owner)
  }

  if (resolveOpen && phase is Phase.RecoveryRequired) {
    // The host resolves an uncertain write from its own evidence: "it happened" records the
    // success core never saw, "it did not happen" clears the barrier so the model can retry.
    AlertDialog(
      // A dialog is composed into a window of its own, so it is not under the screen's root and
      // does not inherit whatever that root carries. The overlay's modifier is applied here too, or
      // a black-box driver could see the screen's nodes and none of this dialog's.
      modifier = TestOverlay.rootModifier,
      onDismissRequest = { resolveOpen = false },
      title = { Text("Did ${phase.toolName} happen?") },
      text = { Text("Check the list below before answering.") },
      confirmButton = {
        TextButton(
          onClick = {
            // Resolved from the ledger, not from the button: the entry and the item commit in one
            // document write, so the repository is the evidence and its stored output is the
            // result core never saw (R-133). An absent entry resolves DidNotHappen.
            owner.recoverFromLedger(phase.actionKey)
            resolveOpen = false
          },
          modifier = Modifier.testTag("resolve-succeeded"),
        ) {
          Text("Ask the ledger")
        }
      },
      dismissButton = {
        TextButton(
          onClick = {
            owner.recover(
              phase.actionKey,
              RecoveryResolution.DidNotHappen("the user confirmed nothing was committed"),
            )
            resolveOpen = false
          },
          modifier = Modifier.testTag("resolve-did-not-happen"),
        ) {
          Text("It did not happen")
        }
      },
    )
  }

  if (settingsOpen) {
    SettingsSheet(onApply = { owner.applySettings(it) }, onDismiss = { settingsOpen = false })
  }
}

/** The stable, machine-readable name of the phase, for the nodes the black-box tests read. */
private fun phaseKind(phase: Phase): String =
  when (phase) {
    is Phase.Idle -> "Idle"
    is Phase.Running -> "Running"
    is Phase.AwaitingConfirmation -> "AwaitingConfirmation"
    is Phase.AwaitingInput -> "AwaitingInput"
    is Phase.RecoveryRequired -> "RecoveryRequired"
    is Phase.Failed -> "Failed"
    is Phase.Closed -> "Closed"
  }

private fun phaseLabel(phase: Phase): String =
  when (phase) {
    is Phase.Idle -> "Idle"
    is Phase.Running -> "Running ${phase.runId?.value ?: ""}".trim()
    is Phase.AwaitingConfirmation -> "Awaiting confirmation"
    is Phase.AwaitingInput -> "Awaiting your answer"
    is Phase.RecoveryRequired -> "Recovery required"
    is Phase.Failed -> "Failed: ${phase.code} ${phase.message}"
    is Phase.Closed -> "Closed"
  }
