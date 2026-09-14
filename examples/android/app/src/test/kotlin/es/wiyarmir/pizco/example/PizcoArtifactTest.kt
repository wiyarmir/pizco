package es.wiyarmir.pizco.example

import es.wiyarmir.pizco.Pizco
import kotlin.test.Test
import kotlin.test.assertEquals

class PizcoArtifactTest {
  @Test
  fun `core is on the classpath at the version this build resolves`() {
    // BuildConfig.VERSION_NAME is android.defaultConfig.versionName = pizcoVersion, read from the
    // library build's gradle.properties: no second version literal lives in the consumer.
    assertEquals(BuildConfig.VERSION_NAME, Pizco.VERSION)
  }
}
