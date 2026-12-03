package es.wiyarmir.pizco.example.browser

import es.wiyarmir.pizco.Pizco
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.browser.window

class PizcoArtifactTest {
  @Test
  fun theFourModulesAreOnTheClasspathInABrowser() {
    assertEquals(EXPECTED_PIZCO_VERSION, Pizco.VERSION)
    assertTrue(RecipeCatalogues.V1.recipes.isNotEmpty())
    assertEquals("scripted", ScriptedModelAdapter(emptyList()).identity.id)
    assertTrue(js("typeof window.indexedDB") as String == "object")
    assertTrue(window.location.href.startsWith("http"))
  }
}
