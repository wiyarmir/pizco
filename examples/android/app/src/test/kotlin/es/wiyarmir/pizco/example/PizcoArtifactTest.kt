package es.wiyarmir.pizco.example

import es.wiyarmir.pizco.Pizco
import kotlin.test.Test
import kotlin.test.assertEquals

class PizcoArtifactTest {
  @Test
  fun `core is on the classpath at the expected version`() {
    assertEquals("0.1.0", Pizco.VERSION)
  }
}
