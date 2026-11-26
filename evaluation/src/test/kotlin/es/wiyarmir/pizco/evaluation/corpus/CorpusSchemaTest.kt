package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.evaluation.ExpectedOutcome
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import es.wiyarmir.pizco.evaluation.live.Stratum
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.evaluation.live.stratum
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The corpus-v1 additions to the task format (spec §1.3) and the loader that reads the corpus. */
class CorpusSchemaTest {

  private val dir: Path = createTempDirectory("corpus-schema")

  private fun task(id: String, expectation: String): String =
    """
    {
      "id": "$id",
      "version": 1,
      "catalogue": "recipes-v1",
      "conversation": [{ "user": "Plan one dinner for two." }],
      $expectation
    }
    """
      .trimIndent()

  private fun write(name: String, content: String): Path =
    dir.resolve(name).also { it.writeText(content) }

  @Test
  fun aTaskWithAcceptableAndNoExpectedDecodes() {
    val file =
      write(
        "01-only-acceptable.json",
        task("only-acceptable", """"acceptable": [{ "outcome": "completed", "planCount": 1 }]"""),
      )

    val scenario = ScenarioFiles.load(file)

    assertEquals(1, scenario.acceptable!!.size)
    assertEquals(ExpectedOutcome.completed, scenario.acceptable!!.single().outcome)
    assertEquals(1, scenario.acceptable!!.single().planCount)
    assertNull(scenario.expected)
  }

  @Test
  fun aTaskWithBothExpectedAndAcceptableIsRefused() {
    val file =
      write(
        "01-both.json",
        task(
          "both-blocks",
          """
          "expected": { "outcome": "completed" },
          "acceptable": [{ "outcome": "completed" }]
          """
            .trimIndent(),
        ),
      )

    val error = assertFailsWith<IllegalArgumentException> { ScenarioFiles.load(file) }
    assertContains(error.message.orEmpty(), "both-blocks")
  }

  @Test
  fun aTaskWithNeitherIsRefused() {
    val file = write("01-neither.json", task("neither-block", """"family": "f""""))

    val error = assertFailsWith<IllegalArgumentException> { ScenarioFiles.load(file) }
    assertContains(error.message.orEmpty(), "neither-block")
  }

  @Test
  fun theFourNewCategoriesDecodeAndMapToStrata() {
    for (name in listOf("dietary_constraint", "servings", "exclusion", "conflicting_constraints")) {
      val file =
        write(
          "01-$name.json",
          task(
            "cat-$name",
            """"category": "$name", "acceptable": [{ "outcome": "completed" }]""",
          ),
        )
      assertEquals(TaskCategory.valueOf(name), ScenarioFiles.load(file).category)
    }

    assertEquals(Stratum.everyday, TaskCategory.exclusion.stratum)
    assertEquals(Stratum.challenge, TaskCategory.conflicting_constraints.stratum)
    assertEquals(
      setOf(
        TaskCategory.straightforward,
        TaskCategory.dietary_constraint,
        TaskCategory.servings,
        TaskCategory.exclusion,
        TaskCategory.changed_preference,
      ),
      TaskCategory.entries.filter { it.stratum == Stratum.everyday }.toSet(),
    )
    assertEquals(
      setOf(
        TaskCategory.ambiguous,
        TaskCategory.missing_recipe,
        TaskCategory.conflicting_constraints,
        TaskCategory.denied_write,
        TaskCategory.lost_acknowledgement,
      ),
      TaskCategory.entries.filter { it.stratum == Stratum.challenge }.toSet(),
    )
  }

  @Test
  fun theNewExpectationFieldsDecode() {
    val file =
      write(
        "01-new-fields.json",
        task(
          "new-fields",
          """
          "family": "fishless-week",
          "acceptable": [
            {
              "outcome": "completed",
              "excludesIngredients": ["fish"],
              "answerReportsDenial": true,
              "missingRecipeExplained": ["beef wellington"],
              "answerNeedsReview": true
            },
            { "outcome": "awaiting_input", "questionAbout": ["servings"] }
          ]
          """
            .trimIndent(),
        ),
      )

    val scenario = ScenarioFiles.load(file)

    assertEquals("fishless-week", scenario.family)
    val (completed, awaiting) = assertNotNull(scenario.acceptable)
    assertEquals(listOf("fish"), completed.excludesIngredients)
    assertEquals(true, completed.answerReportsDenial)
    assertEquals(listOf("beef wellington"), completed.missingRecipeExplained)
    assertEquals(true, completed.answerNeedsReview)
    assertEquals(ExpectedOutcome.awaiting_input, awaiting.outcome)
    assertEquals(listOf("servings"), awaiting.questionAbout)
  }

  @Test
  fun theTwentyDevelopmentTasksStillDecodeUnchanged() {
    val tasks = ScenarioFiles.loadAll(Paths.get(System.getProperty("tasks.dir") ?: "tasks"))

    assertEquals(20, tasks.size)
    assertTrue(tasks.all { it.expected != null }, tasks.filter { it.expected == null }.toString())
    assertTrue(tasks.all { it.acceptable == null && it.family == null })
  }

  @Test
  fun corpusFilesLoadsOnlyTaskFilesBesideTheFreezeRecord() {
    write("100-b.json", task("b", """"acceptable": [{ "outcome": "completed" }]"""))
    write("01-a.json", task("a", """"acceptable": [{ "outcome": "completed" }]"""))
    write("FREEZE.json", """{"evaluationVersion":"eval-1","frozenCommit":"x","frozenTree":"y"}""")
    write("CORPUS.md", "# corpus-v1\n")

    val tasks = CorpusFiles.loadAll(dir)

    assertEquals(listOf("a", "b"), tasks.map { it.id })
  }

  @Test
  fun corpusFilesRefusesDuplicateIds() {
    write("01-a.json", task("same", """"acceptable": [{ "outcome": "completed" }]"""))
    write("02-b.json", task("same", """"acceptable": [{ "outcome": "completed" }]"""))

    val error = assertFailsWith<IllegalStateException> { CorpusFiles.loadAll(dir) }
    assertContains(error.message.orEmpty(), "same")
  }

  @Test
  fun anEmptyMissingRecipeExplainedIsRefusedAtLoad() {
    val file =
      write(
        "01-empty-dish.json",
        task(
          "empty-dish",
          """"acceptable": [{ "outcome": "completed" }, { "outcome": "completed", "missingRecipeExplained": [] }]""",
        ),
      )

    val error = assertFailsWith<IllegalArgumentException> { ScenarioFiles.load(file) }
    assertEquals("task empty-dish: missingRecipeExplained names no dish", error.message)
    assertFailsWith<IllegalArgumentException> { CorpusFiles.loadAll(dir) }
  }

  @Test
  fun anUngradedTaskLoadsOnlyWhenNotGraded() {
    val file = write("01-smoke.json", task("smoke-task", """"category": "straightforward""""))

    val scenario = ScenarioFiles.load(file, graded = false)
    assertEquals("smoke-task", scenario.id)
    assertNull(scenario.expected)
    assertNull(scenario.acceptable)
    assertEquals(listOf("smoke-task"), CorpusFiles.loadAll(dir, graded = false).map { it.id })

    val error = assertFailsWith<IllegalArgumentException> { ScenarioFiles.load(file) }
    assertContains(error.message.orEmpty(), "smoke-task")
    assertFailsWith<IllegalArgumentException> { CorpusFiles.loadAll(dir) }
  }

  @Test
  fun anUngradedLoadRefusesATaskThatCarriesAnExpectation() {
    val withAcceptable =
      write("01-graded.json", task("graded-a", """"acceptable": [{ "outcome": "completed" }]"""))
    val withExpected =
      write("02-graded.json", task("graded-e", """"expected": { "outcome": "completed" }"""))

    for ((file, id) in listOf(withAcceptable to "graded-a", withExpected to "graded-e")) {
      val error =
        assertFailsWith<IllegalArgumentException> { ScenarioFiles.load(file, graded = false) }
      assertContains(error.message.orEmpty(), id)
    }
    assertFailsWith<IllegalArgumentException> { CorpusFiles.loadAll(dir, graded = false) }
  }
}
