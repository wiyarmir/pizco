package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.TraceEntry
import es.wiyarmir.pizco.evaluation.live.AttemptRecord
import es.wiyarmir.pizco.evaluation.live.FinalStateRecord
import es.wiyarmir.pizco.evaluation.live.TranscriptEntry
import es.wiyarmir.pizco.evaluation.live.testAttempt
import es.wiyarmir.pizco.examples.dinner.CommittedOperation
import es.wiyarmir.pizco.examples.dinner.RecipeId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class MechanismTest {
  private var actions = 0

  private fun action(
    tool: String,
    arguments: String?,
    dispatched: Boolean = true,
    outcomeCode: String? = null,
  ): TraceEntry {
    val n = ++actions
    return TraceEntry(
      runId = "run-1",
      actionId = "a$n",
      actionKey = "k$n",
      toolName = tool,
      arguments = arguments?.let { Json.parseToJsonElement(it).jsonObject as JsonObject },
      dispatched = dispatched,
      deduplicated = false,
      outcomeCode = outcomeCode,
    )
  }

  private fun search(arguments: String) = action("search_recipes", arguments)

  private fun tool(text: String) = TranscriptEntry("tool", text)

  private fun record(
    trace: List<TraceEntry>,
    transcript: List<TranscriptEntry>,
    terminal: String = "completed",
    saves: Int = 0,
  ): AttemptRecord =
    testAttempt()
      .copy(
        trace = trace,
        redactedTranscript = transcript,
        terminal = terminal,
        finalState =
          FinalStateRecord(
            plans = emptyList(),
            ledger =
              List(saves) {
                CommittedOperation("op$it", "p1", it + 1, 2, listOf(RecipeId("r1")), null, 0)
              },
          ),
      )

  private val oneRecipe =
    """{"recipes":[{"id":"veg-tofu-stir-fry","title":"Tofu stir fry","prepMinutes":15,""" +
      """"tags":["vegan"]}]}"""

  @Test
  fun firstSearchWithQueryAndEmptyResultIsCounted() {
    val m =
      Mechanism.of(
        record(
          trace =
            listOf(
              // A rejected proposal is an invalid proposal, not the first search.
              action("search_recipes", null, dispatched = false, outcomeCode = "invalid_arguments"),
              search("""{"query":"lasagne","tags":null}"""),
              action("get_recipe", """{"recipeId":"veg-tofu-stir-fry"}"""),
              search("""{"tags":["vegan"]}"""),
              action("save_plan", """{"planId":"p1"}"""),
            ),
          transcript =
            listOf(
              TranscriptEntry("assistant", "Looking."),
              tool("""{"recipes":[]}"""),
              tool("""{"id":"veg-tofu-stir-fry","title":"Tofu stir fry"}"""),
              tool(oneRecipe),
              tool("""{"planId":"p1","revision":1,"recipeCount":1}"""),
            ),
          saves = 1,
        )
      )

    assertEquals(
      MechanismObs(
        firstSearchHasQuery = true,
        firstSearchEmpty = true,
        searches = 2,
        awaitingInput = false,
        committedSaves = 1,
        hintedSearches = 0,
        hintedFollowedBySearch = 0,
        constraintDrops = 0,
      ),
      m,
    )
  }

  @Test
  fun aFirstSearchWithoutQueryReturningRecipesIsNeither() {
    val m =
      Mechanism.of(
        record(listOf(search("""{"query":null,"tags":["vegan"]}""")), listOf(tool(oneRecipe)))
      )
    assertEquals(false, m.firstSearchHasQuery)
    assertEquals(false, m.firstSearchEmpty)
  }

  @Test
  fun aHintedSearchFollowedByASearchDroppingATagCountsAConstraintDrop() {
    val hint = """{"recipes":[],"matchesWithoutQuery":3,"queryMatchedNothing":true}"""
    val m =
      Mechanism.of(
        record(
          trace =
            listOf(
              search("""{"query":"tofu","tags":["vegan","quick"],"maxPrepMinutes":20}"""),
              // Keeps quick and the time limit, drops vegan.
              search("""{"query":"stir fry","tags":["quick"],"maxPrepMinutes":20}"""),
              // Keeps everything the second carried: no drop.
              search("""{"tags":["quick","spicy"],"maxPrepMinutes":15}"""),
            ),
          transcript = listOf(tool(hint), tool(hint), tool(oneRecipe)),
        )
      )
    assertEquals(3, m.searches)
    assertEquals(2, m.hintedSearches)
    assertEquals(2, m.hintedFollowedBySearch)
    assertEquals(1, m.constraintDrops)
  }

  @Test
  fun aHintedSearchFollowedByALooserTimeLimitCountsAConstraintDrop() {
    val hint = """{"recipes":[],"matchesWithoutQuery":0,"queryMatchedNothing":false}"""
    val m =
      Mechanism.of(
        record(
          trace =
            listOf(
              search("""{"query":"tofu","maxPrepMinutes":20}"""),
              search("""{"query":"tofu","maxPrepMinutes":30}"""),
              search("""{"query":"tofu"}"""),
            ),
          // The second output has no hint fields (an arm without feedback): not hinted.
          transcript = listOf(tool(hint), tool("""{"recipes":[]}"""), tool(oneRecipe)),
        )
      )
    assertEquals(1, m.hintedSearches)
    assertEquals(1, m.hintedFollowedBySearch)
    assertEquals(1, m.constraintDrops)
  }

  @Test
  fun aRecordWithoutSearchesHasNullFirstSearchFields() {
    val m = Mechanism.of(record(emptyList(), emptyList(), terminal = "awaiting_input"))
    assertEquals(
      MechanismObs(null, null, 0, awaitingInput = true, committedSaves = 0, 0, 0, 0),
      m,
    )
  }

  @Test
  fun searchesThatDoNotAlignWithTheTranscriptAreRefused() {
    assertFailsWith<IllegalStateException> {
      Mechanism.of(record(listOf(search("""{"query":"tofu"}""")), emptyList()))
    }
  }
}
