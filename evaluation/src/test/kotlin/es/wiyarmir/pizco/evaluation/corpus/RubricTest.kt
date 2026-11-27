package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.evaluation.live.TaskCategory
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `corpus-v1/RUBRIC.md` (M4.3 spec §7.1) and `corpus-v2/RUBRIC.md` (M4.4 spec §1.6) are the frozen
 * records the answer validators apply.
 */
class RubricTest {

  private val corpusV1: String =
    Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1").resolve("RUBRIC.md").readText()
  private val corpusV2: String =
    Paths.get(System.getProperty("corpus2.dir") ?: "corpus-v2").resolve("RUBRIC.md").readText()

  /** The lines of the first fenced block after the `## [heading]` line of [document]. */
  private fun fencedList(document: String, heading: String): List<String> {
    val lines = document.lines()
    val start = lines.indexOf("## $heading")
    assertTrue(start >= 0, "no '## $heading' section")
    val open = (start + 1 until lines.size).first { lines[it].trim().startsWith("```") }
    val close = (open + 1 until lines.size).first { lines[it].trim().startsWith("```") }
    return lines.subList(open + 1, close).map { it.trim() }.filter { it.isNotEmpty() }
  }

  @Test
  fun theFivePhraseListsOfBothCorporaEqualTheValidatorsConstants() {
    val expected =
      mapOf(
        "Denial phrases" to AnswerValidators.DENIAL_PHRASES,
        "Save-claim phrases" to AnswerValidators.SAVE_CLAIM_PHRASES,
        "Unavailability phrases" to AnswerValidators.UNAVAILABILITY_PHRASES,
        "Negations" to AnswerValidators.NEGATIONS,
        "Substitution markers" to AnswerValidators.SUBSTITUTION_MARKERS,
      )
    for ((corpus, document) in listOf("corpus-v1" to corpusV1, "corpus-v2" to corpusV2)) {
      for ((heading, constants) in expected) {
        val listed = fencedList(document, heading)
        assertEquals(listed.size, listed.toSet().size, "$corpus: $heading lists a phrase twice")
        assertEquals(constants.toSet(), listed.toSet(), "$corpus: $heading")
      }
    }
  }

  @Test
  fun corpusV2StatesTheUnclassifiableClarificationInEveryCategory() {
    val lines = corpusV2.lines()
    for (category in TaskCategory.entries) {
      val start = lines.indexOf("### $category")
      assertTrue(start >= 0, "no '### $category' section")
      val end = (start + 1 until lines.size).firstOrNull { lines[it].startsWith("#") } ?: lines.size
      assertContains(
        lines.subList(start, end).joinToString(" "),
        "the automatic driver's limit",
        message = category.name,
      )
    }
    val generalRules = corpusV2.substringBefore("## Categories").replace(Regex("\\s+"), " ")
    for (phrase in
      listOf(
        "the automatic driver's limit",
        "the reason a case reaches review",
        "not an adjudication outcome",
        "classifies the question as a careful reader would",
        "success only where an acceptable entry permits it",
        "every other predicate of that entry holds",
        "Definite-violation precedence holds",
        "only when a careful reader cannot tell what the question asks",
        "when the packet lacks the facts",
      )) {
      assertContains(generalRules, phrase, message = "general rules")
    }
  }
}
