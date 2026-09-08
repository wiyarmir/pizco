package es.wiyarmir.pizco

import kotlin.test.Test
import kotlin.test.assertEquals

class PizcoSmokeTest {
  @Test fun versionIsSet() = assertEquals("0.1.0-SNAPSHOT", Pizco.VERSION)
}
