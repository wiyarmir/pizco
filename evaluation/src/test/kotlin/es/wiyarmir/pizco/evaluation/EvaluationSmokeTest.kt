package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.Pizco
import es.wiyarmir.pizco.testing.PizcoTesting
import kotlin.test.Test
import kotlin.test.assertEquals

class EvaluationSmokeTest {
  @Test
  fun evaluationSeesBothUpstreamModules() {
    assertEquals(Pizco.VERSION, PizcoTesting.coreVersion)
  }
}
