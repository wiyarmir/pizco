package es.wiyarmir.pizco

import kotlin.test.Test
import kotlin.test.assertTrue

class PizcoSmokeTest {
  @Test fun versionIsSemantic() = assertTrue(Regex("""\d+\.\d+\.\d+""").matches(Pizco.VERSION))
}
