package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.evaluation.ConversationEntry
import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.ExpectedOutcome
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** An infrastructure problem and a harness defect are dispositions, never a model `FAILED`. */
class DispositionTest {

  private val task =
    Scenario(
      id = "t-disposition",
      version = 1,
      catalogue = RecipeCatalogues.V1_ID,
      conversation = listOf(ConversationEntry("plan dinner")),
      expected = Expectation(ExpectedOutcome.completed),
      category = TaskCategory.straightforward,
    )

  private fun model(steps: List<ScriptedStep>) =
    ModelUnderTest(name = "qwen-test", adapterFactory = { _, _ -> ScriptedModelAdapter(steps) })

  @Test
  fun scriptedTransportFailureIsAnInfrastructureFailure() = runTest {
    val set =
      LiveRunner(
          tasks = listOf(task),
          model =
            model(
              listOf(
                ScriptedStep.Fail(ModelFailure("transport", "connection reset", retryable = true))
              )
            ),
          variant = Variant.ALL_TOOLS,
          repeats = 2,
        )
        .run()

    assertEquals(2, set.attempts.size, "every attempt is retained")
    for (attempt in set.attempts) {
      assertEquals(Disposition.INFRASTRUCTURE_FAILURE, attempt.disposition)
      assertEquals("transport", attempt.dispositionReason)
      assertNull(attempt.status, "a disposition other than MODEL_OUTCOME carries no status")
      assertTrue(!attempt.measures.taskSuccess)
    }
  }

  @Test
  fun aThrowingPredicateIsAHarnessDefect() = runTest {
    val set =
      LiveRunner(
          tasks = listOf(task),
          model = model(listOf(ScriptedModelAdapter.text("Done."))),
          variant = Variant.ALL_TOOLS,
          repeats = 1,
          gradeOverride = { throw IllegalStateException("predicate blew up") },
        )
        .run()

    val attempt = set.attempts.single()
    assertEquals(Disposition.HARNESS_DEFECT, attempt.disposition)
    assertEquals(
      "IllegalStateException: predicate blew up",
      attempt.dispositionReason,
      "the message is recorded, not swallowed",
    )
    assertNull(attempt.status)
  }

  @Test
  fun aReservedToolNameIsAnUnsupportedCapability() = runTest {
    val set =
      LiveRunner(
          tasks = listOf(task),
          model =
            model(
              listOf(
                ScriptedStep.Fail(
                  ModelFailure("reserved_tool_name", "'ask_user' is reserved", retryable = false)
                )
              )
            ),
          variant = Variant.ALL_TOOLS,
          repeats = 1,
        )
        .run()

    val attempt = set.attempts.single()
    assertEquals(Disposition.UNSUPPORTED_CAPABILITY, attempt.disposition)
    assertEquals("reserved_tool_name", attempt.dispositionReason)
    assertNull(attempt.status)
  }
}
