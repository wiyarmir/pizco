package es.wiyarmir.pizco.examples.dinner

import es.wiyarmir.pizco.budget.EpochClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class SearchContractsTest {
  @Test
  fun idsAreTheFiveArms() {
    assertEquals(listOf("A0", "A", "B", "C", "A+B"), SearchContracts.ALL.map { it.id })
    assertEquals(listOf(1, 1, 2, 2, 2), SearchContracts.ALL.map { it.version })
    assertEquals(
      listOf(
        SearchMatching.TITLE_OR_INGREDIENT,
        SearchMatching.TITLE_OR_INGREDIENT,
        SearchMatching.TITLE_OR_INGREDIENT,
        SearchMatching.TITLE_INGREDIENT_OR_TAG,
        SearchMatching.TITLE_OR_INGREDIENT,
      ),
      SearchContracts.ALL.map { it.matching },
    )
    assertEquals(listOf(false, false, true, false, true), SearchContracts.ALL.map { it.feedback })
    for (contract in SearchContracts.ALL) {
      assertEquals(contract, SearchContracts.byId(contract.id))
    }
    assertNull(SearchContracts.byId("D"))
  }

  @Test
  fun inputStructureAndBoundsAreFixedAcrossArms() {
    for (contract in SearchContracts.ALL) {
      assertEquals(
        """{"properties":{""" +
          """"query":{"type":"nullable","inner":{"type":"string","maxLength":100}},""" +
          """"tags":{"type":"nullable","inner":{"type":"array","items":{"type":"string",""" +
          """"enum":["vegetarian","vegan","gluten_free","dairy_free","quick","spicy"]},""" +
          """"maxItems":6}},""" +
          """"maxPrepMinutes":{"type":"nullable","inner":{"type":"integer","minimum":1,""" +
          """"maximum":240}},""" +
          """"limit":{"type":"nullable","inner":{"type":"integer","minimum":1,"maximum":10}}""" +
          """},"required":[]}""",
        strippedInputSchema(contract),
        "stripped schema of ${contract.id}",
      )
    }
  }

  @Test
  fun noArmDescriptionTellsTheModelToDropAConstraint() {
    val forbidden =
      listOf("drop", "remove", "ignore", "relax", "discard", "loosen", "fewer filters")
    for (contract in SearchContracts.ALL) {
      for (description in advertisedDescriptions(contract)) {
        val lower = description!!.lowercase()
        for (word in forbidden) {
          assertFalse(word in lower, "${contract.id} description contains '$word': $description")
        }
      }
    }
  }

  @Test
  fun defaultRegistryIsA0() {
    val service = v1Service()
    val clock = EpochClock { 0L }
    assertEquals(
      DinnerTools.registry(service, clock, contract = SearchContracts.A0)
        .specs(DinnerToolNames.ALL),
      DinnerTools.registry(service, clock).specs(DinnerToolNames.ALL),
    )
  }
}
