package es.wiyarmir.pizco.example.config

import android.content.SharedPreferences

/**
 * Which model the app talks to, if any. One value, resolved from the settings sheet's preferences,
 * and the only thing [AdapterFactory] is given.
 *
 * [Llama] names a GGUF file in the app's own files directory — the device script pushes it there —
 * and whether the action envelope is grammar-constrained. Those two are the whole of the embedded
 * configuration: everything else (context size, sampling, backend) is pinned by the model ruling
 * and comes from `pizco-model-llama`'s own defaults, so the app cannot silently diverge from the
 * settings the evidence was recorded under.
 */
sealed interface AdapterConfig {
  /** No model: the app runs on [NoModelAdapter]. */
  data object None : AdapterConfig

  data class Http(val config: HttpConfig) : AdapterConfig

  data class Llama(val modelPath: String, val constrained: Boolean) : AdapterConfig

  companion object {
    const val KEY_KIND: String = "pizco.adapter.kind"
    const val KEY_MODEL_PATH: String = "pizco.llama.modelPath"
    const val KEY_CONSTRAINED: String = "pizco.llama.constrained"

    const val KIND_NONE: String = "none"
    const val KIND_HTTP: String = "http"
    const val KIND_LLAMA: String = "llama"

    /**
     * The configured adapter, or [None].
     *
     * The kind is explicit rather than inferred: a user who filled in a base URL, then switched to
     * the embedded model, must not be sent back to the server because the URL is still stored. The
     * one inference left is backward compatibility — an installation that predates this setting has
     * no kind and is treated as HTTP, which is what it was.
     */
    fun resolve(prefs: SharedPreferences, buildConfig: BuildConfigValues): AdapterConfig {
      val http = HttpConfig.resolve(prefs, buildConfig)
      return when (prefs.getString(KEY_KIND, null)) {
        KIND_NONE -> None
        KIND_LLAMA ->
          prefs
            .getString(KEY_MODEL_PATH, null)
            ?.takeIf { it.isNotBlank() }
            ?.let { Llama(it, prefs.getBoolean(KEY_CONSTRAINED, true)) } ?: None
        KIND_HTTP -> if (http.isConfigured) Http(http) else None
        else -> if (http.isConfigured) Http(http) else None
      }
    }
  }
}
