package es.wiyarmir.pizco.testing

import es.wiyarmir.pizco.Pizco
import kotlin.test.Test
import kotlin.test.assertEquals

class TestingSmokeTest {
  @Test fun coreVersionMatches() = assertEquals(Pizco.VERSION, PizcoTesting.coreVersion)
}
