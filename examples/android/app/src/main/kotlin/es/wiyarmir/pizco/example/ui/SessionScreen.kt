package es.wiyarmir.pizco.example.ui

import android.content.Context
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import es.wiyarmir.pizco.example.config.HttpConfig
import es.wiyarmir.pizco.example.session.Phase
import es.wiyarmir.pizco.example.session.SessionOwner
import es.wiyarmir.pizco.example.session.displayAnswer
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.RecoveryResolution
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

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
    // hold it (R-147): a run that streamed its whole answer would otherwise print it twice, while a
    // question asked after a streamed preamble has nowhere else to appear. The prompt field above
    // is how the user answers it — `send` is what core expects for an AwaitingInput run.
    displayAnswer(state.streamedText, state.terminalText)?.let { answer ->
      Text(text = answer, modifier = Modifier.fillMaxWidth().testTag("answer"))
    }

    Text(text = "Model: ${state.adapterIdentity}", modifier = Modifier.testTag("adapter"))

    Text("Items (${state.items.size}), ledger ${state.ledgerSize}, revision ${state.revision}")
    LazyColumn(modifier = Modifier.fillMaxWidth().testTag("items")) {
      items(state.items) { item ->
        Text(
          text = "${item.quantity} × ${item.name}",
          modifier = Modifier.testTag("item-${item.name}"),
        )
      }
    }
  }

  if (resolveOpen && phase is Phase.RecoveryRequired) {
    // The host resolves an uncertain write from its own evidence: "it happened" records the
    // success core never saw, "it did not happen" clears the barrier so the model can retry.
    AlertDialog(
      onDismissRequest = { resolveOpen = false },
      title = { Text("Did ${phase.toolName} happen?") },
      text = { Text("Check the list below before answering.") },
      confirmButton = {
        TextButton(
          onClick = {
            owner.recover(
              phase.actionKey,
              RecoveryResolution.Succeeded(JsonPrimitive("confirmed by the user")),
            )
            resolveOpen = false
          },
          modifier = Modifier.testTag("resolve-succeeded"),
        ) {
          Text("It happened (output)")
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

/**
 * Base URL, model and API key, stored in `SharedPreferences`. The API key is never a `BuildConfig`
 * field and is never logged. Save writes the preferences — so the next owner resolves the same
 * configuration — and then applies them to the owner that exists, through [onApply]: the adapter is
 * replaced and the session rebuilt over it. The call is refused while a run holds the admission
 * slot, and that refusal is drawn by the `refusal` line like any other.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(onApply: (HttpConfig) -> Unit, onDismiss: () -> Unit) {
  val context = LocalContext.current
  val prefs =
    remember(context) {
      context.getSharedPreferences(SessionOwner.PREFERENCES, Context.MODE_PRIVATE)
    }
  var baseUrl by rememberSaveable {
    mutableStateOf(prefs.getString(HttpConfig.KEY_BASE_URL, "").orEmpty())
  }
  var model by rememberSaveable {
    mutableStateOf(prefs.getString(HttpConfig.KEY_MODEL, "").orEmpty())
  }
  // remember, not rememberSaveable: saved instance state is written out of the process, and the
  // API key has no business leaving SharedPreferences (R-59).
  var apiKey by remember { mutableStateOf(prefs.getString(HttpConfig.KEY_API_KEY, "").orEmpty()) }

  ModalBottomSheet(onDismissRequest = onDismiss) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      TextField(
        value = baseUrl,
        onValueChange = { baseUrl = it },
        label = { Text("Base URL") },
        modifier = Modifier.fillMaxWidth().testTag("settings-base-url"),
      )
      TextField(
        value = model,
        onValueChange = { model = it },
        label = { Text("Model") },
        modifier = Modifier.fillMaxWidth().testTag("settings-model"),
      )
      TextField(
        value = apiKey,
        onValueChange = { apiKey = it },
        label = { Text("API key") },
        modifier = Modifier.fillMaxWidth().testTag("settings-api-key"),
      )
      Button(
        onClick = {
          prefs
            .edit()
            .putString(HttpConfig.KEY_BASE_URL, baseUrl)
            .putString(HttpConfig.KEY_MODEL, model)
            .putString(HttpConfig.KEY_API_KEY, apiKey)
            .apply()
          onApply(HttpConfig(baseUrl = baseUrl, model = model, apiKey = apiKey))
          onDismiss()
        },
        modifier = Modifier.testTag("settings-save"),
      ) {
        Text("Save")
      }
    }
  }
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
