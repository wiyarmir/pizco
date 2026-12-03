package es.wiyarmir.pizco

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class PizcoVersionGenerationTest {
  @Test
  fun versionEqualsTheGradleProperty() {
    val expected = System.getProperty("pizco.gradlePropertiesVersion")
    assertNotNull(expected, "jvmTest must set pizco.gradlePropertiesVersion")
    assertEquals(expected, Pizco.VERSION)
  }
}
