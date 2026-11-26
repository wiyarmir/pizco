package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.evaluation.ConversationEntry
import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.ExpectedOutcome
import es.wiyarmir.pizco.evaluation.OutputTokenLimit
import es.wiyarmir.pizco.evaluation.RequestConstraints
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioBudgets
import es.wiyarmir.pizco.evaluation.live.Checkpoint
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The M4.4 task rules a corpus-v2 task file must satisfy (spec §1.2, §1.6, §6.1). */
class CorpusRulesTest {

  private val ingredients: IngredientMap =
    Ingredients.load(
      Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1")
        .resolve("INGREDIENTS.md")
        .readText()
    )

  private val completed = Expectation(outcome = ExpectedOutcome.completed)

  private fun task(
    id: String,
    acceptable: List<Expectation>? = listOf(completed),
    expected: Expectation? = null,
    budgets: ScenarioBudgets? = CorpusRules.M44_BUDGETS,
    constraints: RequestConstraints? = RequestConstraints(tags = listOf("quick"), count = 2),
  ) =
    Scenario(
      id = id,
      version = 1,
      catalogue = "recipes-v1",
      conversation = listOf(ConversationEntry("Two quick dinners for two.")),
      budgets = budgets,
      expected = expected,
      acceptable = acceptable,
      constraints = constraints,
    )

  @Test
  fun requiresSaveCoversPlanCountCommitsAndSequences() {
    assertTrue(CorpusRules.requiresSave(completed.copy(planCount = 1)))
    assertTrue(CorpusRules.requiresSave(completed.copy(committedSaveOperations = 1)))
    assertTrue(CorpusRules.requiresSave(completed.copy(committedSequence = listOf(Checkpoint()))))

    assertFalse(CorpusRules.requiresSave(completed))
    assertFalse(CorpusRules.requiresSave(completed.copy(planCount = 0)))
    assertFalse(
      CorpusRules.requiresSave(completed.copy(planCount = 0, committedSaveOperations = 0))
    )
    assertFalse(
      CorpusRules.requiresSave(Expectation(outcome = ExpectedOutcome.awaiting_input, planCount = 1))
    )
  }

  @Test
  fun aMissingOrNonCanonicalConstraintIsAViolation() {
    val tasks =
      listOf(
        task(
          "canonical",
          constraints =
            RequestConstraints(tags = listOf("vegan"), exclusions = listOf("fish", "garlic")),
        ),
        task("no-constraints", constraints = null),
        task("odd-tag", constraints = RequestConstraints(tags = listOf("veggie"))),
        task("odd-exclusion", constraints = RequestConstraints(exclusions = listOf("kryptonite"))),
      )

    val violations = CorpusRules.constraintsViolations(tasks, ingredients)

    assertEquals(3, violations.size, violations.toString())
    assertContains(violations[0], "no-constraints")
    assertContains(violations[1], "odd-tag")
    assertContains(violations[1], "veggie")
    assertContains(violations[2], "odd-exclusion")
    assertContains(violations[2], "kryptonite")
  }

  @Test
  fun aNotStatedBudgetFieldIsAViolation() {
    val tasks =
      listOf(
        task("stated"),
        task("no-budgets", budgets = null),
        task("no-repairs", budgets = CorpusRules.M44_BUDGETS.copy(maxRepairs = null)),
        task("no-output", budgets = CorpusRules.M44_BUDGETS.copy(maxOutputTokens = null)),
        task(
          "capped",
          budgets = CorpusRules.M44_BUDGETS.copy(maxOutputTokens = OutputTokenLimit.Capped(512)),
        ),
        task("old-turns", budgets = CorpusRules.M44_BUDGETS.copy(maxTurns = 8)),
      )

    val violations = CorpusRules.budgetViolations(tasks)

    assertEquals(5, violations.size, violations.toString())
    for ((violation, id) in
      violations.zip(listOf("no-budgets", "no-repairs", "no-output", "capped", "old-turns"))) {
      assertContains(violation, id)
    }
    assertContains(violations[1], "maxRepairs not stated")
    assertContains(violations[2], "maxOutputTokens not stated")
  }

  @Test
  fun aMissingRevisionWhereASaveIsExpectedIsAViolation() {
    val tasks =
      listOf(
        task("revised", acceptable = listOf(completed.copy(planCount = 1, revision = 1))),
        task(
          "unrevised",
          acceptable =
            listOf(completed.copy(planCount = 0), completed.copy(committedSaveOperations = 1)),
        ),
      )

    val violations = CorpusRules.revisionViolations(tasks)

    assertEquals(1, violations.size, violations.toString())
    assertContains(violations.single(), "unrevised")
    assertContains(violations.single(), "entry 1")
  }

  @Test
  fun anAwaitingInputEntryNeedsNoRevision() {
    val tasks =
      listOf(
        task(
          "asks",
          acceptable =
            listOf(
              Expectation(
                outcome = ExpectedOutcome.awaiting_input,
                questionAbout = listOf("servings"),
              ),
              completed.copy(planCount = 1, revision = 1),
            ),
        )
      )

    assertEquals(emptyList(), CorpusRules.revisionViolations(tasks))
  }

  @Test
  fun anExpectedBlockOrAnEmptyAcceptableIsAViolation() {
    val tasks =
      listOf(
        task("graded"),
        task("development-shaped", acceptable = null, expected = completed),
        task("empty", acceptable = emptyList()),
      )

    val violations = CorpusRules.acceptableViolations(tasks)

    assertEquals(
      listOf(
        "task development-shaped: carries expected",
        "task development-shaped: no acceptable entry",
        "task empty: no acceptable entry",
      ),
      violations,
    )
  }
}
