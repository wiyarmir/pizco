package es.wiyarmir.pizco.example.config

import android.content.SharedPreferences
import es.wiyarmir.pizco.example.BuildConfig

/**
 * Where the app talks to a model, if anywhere.
 *
 * A blank or absent [baseUrl] or [model] means "no model configured": the app still runs, on
 * [NoModelAdapter]. [apiKey] is entered by the user and lives only in `SharedPreferences`; it is
 * never a `BuildConfig` field and is never logged (R-59).
 */
data class HttpConfig(val baseUrl: String?, val model: String?, val apiKey: String?) {
  val isConfigured: Boolean
    get() = !baseUrl.isNullOrBlank() && !model.isNullOrBlank()

  companion object {
    const val KEY_BASE_URL: String = "pizco.http.baseUrl"
    const val KEY_MODEL: String = "pizco.http.model"
    const val KEY_API_KEY: String = "pizco.http.apiKey"

    /**
     * Precedence: the in-app settings sheet ([prefs]) over the build-time [buildConfig] values, a
     * blank setting counting as absent. Instrumentation arguments are deliberately not a source
     * here — they configure tests only and must never reach the app's own configuration.
     */
    fun resolve(prefs: SharedPreferences, buildConfig: BuildConfigValues): HttpConfig =
      HttpConfig(
        baseUrl = prefs.getString(KEY_BASE_URL, null).orIfBlank(buildConfig.baseUrl),
        model = prefs.getString(KEY_MODEL, null).orIfBlank(buildConfig.model),
        apiKey = prefs.getString(KEY_API_KEY, null)?.takeIf { it.isNotBlank() },
      )

    private fun String?.orIfBlank(fallback: String): String? =
      this?.takeIf { it.isNotBlank() } ?: fallback.takeIf { it.isNotBlank() }
  }
}

/**
 * The build-time half of [HttpConfig.resolve], lifted out of `BuildConfig` so the precedence rule
 * is testable without an Android build. Both fields are empty in a release build: the release
 * manifest also has no cleartext permission, so a release build cannot reach a plain-HTTP server.
 */
data class BuildConfigValues(val baseUrl: String, val model: String) {
  companion object {
    fun fromBuildConfig(): BuildConfigValues =
      BuildConfigValues(
        baseUrl = BuildConfig.PIZCO_HTTP_BASE_URL,
        model = BuildConfig.PIZCO_HTTP_MODEL,
      )
  }
}
