package es.wiyarmir.pizco.example.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import es.wiyarmir.pizco.example.config.AdapterConfig
import es.wiyarmir.pizco.example.config.HttpConfig
import es.wiyarmir.pizco.example.session.SessionOwner

/**
 * Adapter kind, the HTTP endpoint, the embedded model path and the constrained toggle, stored in
 * `SharedPreferences`. The API key is never a `BuildConfig` field and is never logged (R-59).
 *
 * Save writes the preferences — so the next owner resolves the same configuration — and then
 * applies them to the owner that exists, through [onApply]: the adapter is replaced and the session
 * rebuilt over it (R-143). The call is refused while a run holds the admission slot, and that
 * refusal is drawn by the `refusal` line like any other.
 *
 * The embedded model is a path, not a picker: the device script pushes the pinned GGUF into the
 * app's files directory and the evidence names its checksum, so anything the sheet could offer to
 * choose would be a second, unpinned model.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(onApply: (AdapterConfig) -> Unit, onDismiss: () -> Unit) {
  val context = LocalContext.current
  val prefs =
    remember(context) {
      context.getSharedPreferences(SessionOwner.PREFERENCES, Context.MODE_PRIVATE)
    }
  var kind by rememberSaveable {
    mutableStateOf(prefs.getString(AdapterConfig.KEY_KIND, null) ?: AdapterConfig.KIND_HTTP)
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
  var modelPath by rememberSaveable {
    mutableStateOf(prefs.getString(AdapterConfig.KEY_MODEL_PATH, "").orEmpty())
  }
  var constrained by rememberSaveable {
    mutableStateOf(prefs.getBoolean(AdapterConfig.KEY_CONSTRAINED, true))
  }

  ModalBottomSheet(onDismissRequest = onDismiss) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        KIND_LABELS.forEach { (value, label) ->
          FilterChip(
            selected = kind == value,
            onClick = { kind = value },
            label = { Text(label) },
            modifier = Modifier.testTag("settings-kind-$value"),
          )
        }
      }
      if (kind == AdapterConfig.KIND_HTTP) {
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
      }
      if (kind == AdapterConfig.KIND_LLAMA) {
        TextField(
          value = modelPath,
          onValueChange = { modelPath = it },
          label = { Text("GGUF path") },
          modifier = Modifier.fillMaxWidth().testTag("settings-model-path"),
        )
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Switch(
            checked = constrained,
            onCheckedChange = { constrained = it },
            modifier = Modifier.testTag("settings-constrained"),
          )
          Text("Grammar-constrained actions")
        }
      }
      Button(
        onClick = {
          prefs
            .edit()
            .putString(AdapterConfig.KEY_KIND, kind)
            .putString(HttpConfig.KEY_BASE_URL, baseUrl)
            .putString(HttpConfig.KEY_MODEL, model)
            .putString(HttpConfig.KEY_API_KEY, apiKey)
            .putString(AdapterConfig.KEY_MODEL_PATH, modelPath)
            .putBoolean(AdapterConfig.KEY_CONSTRAINED, constrained)
            .apply()
          onApply(
            when (kind) {
              AdapterConfig.KIND_LLAMA -> AdapterConfig.Llama(modelPath.trim(), constrained)
              AdapterConfig.KIND_HTTP ->
                AdapterConfig.Http(HttpConfig(baseUrl = baseUrl, model = model, apiKey = apiKey))
              else -> AdapterConfig.None
            }
          )
          onDismiss()
        },
        modifier = Modifier.testTag("settings-save"),
      ) {
        Text("Save")
      }
    }
  }
}

private val KIND_LABELS =
  listOf(
    AdapterConfig.KIND_NONE to "None",
    AdapterConfig.KIND_HTTP to "HTTP",
    AdapterConfig.KIND_LLAMA to "Embedded",
  )
