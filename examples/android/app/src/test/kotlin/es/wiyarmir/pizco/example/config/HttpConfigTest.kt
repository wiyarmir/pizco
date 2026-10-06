package es.wiyarmir.pizco.example.config

import android.content.SharedPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Only [SharedPreferences.getString] is ever asked of the prefs by [HttpConfig.resolve]; every
 * other member is unreachable and says so.
 */
private class FakePreferences(private val values: Map<String, String>) : SharedPreferences {
  override fun getString(key: String, defValue: String?): String? = values[key] ?: defValue

  override fun getAll(): MutableMap<String, *> = unsupported()

  override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String> =
    unsupported()

  override fun getInt(key: String, defValue: Int): Int = unsupported()

  override fun getLong(key: String, defValue: Long): Long = unsupported()

  override fun getFloat(key: String, defValue: Float): Float = unsupported()

  override fun getBoolean(key: String, defValue: Boolean): Boolean = unsupported()

  override fun contains(key: String): Boolean = unsupported()

  override fun edit(): SharedPreferences.Editor = unsupported()

  override fun registerOnSharedPreferenceChangeListener(
    listener: SharedPreferences.OnSharedPreferenceChangeListener
  ): Unit = unsupported()

  override fun unregisterOnSharedPreferenceChangeListener(
    listener: SharedPreferences.OnSharedPreferenceChangeListener
  ): Unit = unsupported()

  private fun unsupported(): Nothing =
    error("HttpConfig.resolve must only read strings from SharedPreferences")
}

class HttpConfigTest {
  private val buildConfig = BuildConfigValues(baseUrl = "http://build/v1", model = "build-model")

  @Test
  fun theSettingsSheetWinsOverBuildConfig() {
    val config =
      HttpConfig.resolve(
        FakePreferences(
          mapOf(
            HttpConfig.KEY_BASE_URL to "http://settings/v1",
            HttpConfig.KEY_MODEL to "settings-model",
            HttpConfig.KEY_API_KEY to "secret",
          )
        ),
        buildConfig,
      )

    assertEquals(HttpConfig("http://settings/v1", "settings-model", "secret"), config)
    assertTrue(config.isConfigured)
  }

  @Test
  fun buildConfigIsTheFallbackAndABlankSettingIsAbsent() {
    val config =
      HttpConfig.resolve(
        FakePreferences(mapOf(HttpConfig.KEY_BASE_URL to "  ", HttpConfig.KEY_API_KEY to " ")),
        buildConfig,
      )

    assertEquals(HttpConfig("http://build/v1", "build-model", null), config)
    assertNull(config.apiKey, "a blank API key is no API key")
  }

  @Test
  fun blankEverywhereMeansNoModelConfigured() {
    val config = HttpConfig.resolve(FakePreferences(emptyMap()), BuildConfigValues("", ""))

    assertEquals(HttpConfig(null, null, null), config)
    assertFalse(config.isConfigured)
  }
}
