package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.examples.dinner.Plan
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.descriptors.elementNames

/**
 * `corpus-v2/AUTHORING.md`, the only instructions the authoring roles receive besides their
 * dispatch prompt (M4.4 spec §6.3): complete about the task shape, silent about the experiments.
 */
class AuthoringInstructionsTest {

  private val document: String =
    Paths.get(System.getProperty("corpus2.dir") ?: "corpus-v2").resolve("AUTHORING.md").readText()

  /** The text of the `## [heading]` section, up to the next `## ` heading. */
  private fun section(heading: String): String {
    val start = document.indexOf("\n## $heading\n")
    assertTrue(start >= 0, "no '## $heading' section")
    val end = document.indexOf("\n## ", start + 1).takeIf { it >= 0 } ?: document.length
    return document.substring(start, end)
  }

  @Test
  fun initialPlanSchemaNamesEveryPlanField() {
    val bullets = section("Initial plans").split("\n- ").drop(1)
    val bounds =
      mapOf(
        "planId" to "`[a-z0-9-]{1,40}`",
        "servings" to "from 1 to 12",
        "recipeIds" to "1 to 7 distinct",
        "revision" to "at least 1",
      )
    val fields = Plan.serializer().descriptor.elementNames.toList()
    assertEquals(bounds.keys, fields.toSet())
    for (field in fields) {
      val bullet = assertNotNull(bullets.firstOrNull { it.startsWith("`$field`:") }, field)
      assertContains(bullet, bounds.getValue(field))
    }
    assertContains(section("Initial plans"), "\"planId\": \"this-week\"")
  }

  @Test
  fun mentionsNoArmSearchBehaviourOrResult() {
    val forbidden =
      listOf(
        "search_recipes",
        "query",
        "A0",
        "arm ",
        "arm,",
        "arm.",
        "arms",
        "search",
        "winning",
        "contract",
        "eval-1",
        "eval-2",
        "completion rate",
        "Qwen",
        "candidate model",
        "reference model",
        "R-338",
        "matchesWithoutQuery",
        "substring",
      )
    val text = document.lowercase()
    assertEquals(emptyList(), forbidden.filter { it.lowercase() in text })
  }
}
