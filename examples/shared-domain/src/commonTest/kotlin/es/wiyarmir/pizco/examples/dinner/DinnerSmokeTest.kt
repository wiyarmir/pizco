package es.wiyarmir.pizco.examples.dinner

import kotlin.test.Test
import kotlin.test.assertEquals

class DinnerSmokeTest {
  @Test
  fun catalogueV1IsRecipesV1() {
    assertEquals("recipes-v1", Dinner.CATALOGUE_V1)
  }
}
