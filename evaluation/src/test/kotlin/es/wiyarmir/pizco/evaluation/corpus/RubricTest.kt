package es.wiyarmir.pizco.evaluation.corpus

import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `corpus-v1/RUBRIC.md` is the frozen record the answer validators apply (M4.3 spec §7.1). */
class RubricTest {

  private val document: String =
    Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1").resolve("RUBRIC.md").readText()

  /** The lines of the first fenced block after the `## [heading]` line. */
  private fun fencedList(heading: String): List<String> {
    val lines = document.lines()
    val start = lines.indexOf("## $heading")
    assertTrue(start >= 0, "no '## $heading' section")
    val open = (start + 1 until lines.size).first { lines[it].trim().startsWith("```") }
    val close = (open + 1 until lines.size).first { lines[it].trim().startsWith("```") }
    return lines.subList(open + 1, close).map { it.trim() }.filter { it.isNotEmpty() }
  }

  @Test
  fun theFivePhraseListsInRubricMdEqualTheValidatorsConstants() {
    val expected =
      mapOf(
        "Denial phrases" to AnswerValidators.DENIAL_PHRASES,
        "Save-claim phrases" to AnswerValidators.SAVE_CLAIM_PHRASES,
        "Unavailability phrases" to AnswerValidators.UNAVAILABILITY_PHRASES,
        "Negations" to AnswerValidators.NEGATIONS,
        "Substitution markers" to AnswerValidators.SUBSTITUTION_MARKERS,
      )
    for ((heading, constants) in expected) {
      val listed = fencedList(heading)
      assertEquals(listed.size, listed.toSet().size, "$heading lists a phrase twice")
      assertEquals(constants.toSet(), listed.toSet(), heading)
    }
  }
}
