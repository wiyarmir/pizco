package es.wiyarmir.pizco.evaluation.drivers

import arrow.core.raise.catch
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.evaluation.ScenarioAdapters
import es.wiyarmir.pizco.evaluation.ScenarioRun
import es.wiyarmir.pizco.examples.dinner.DinnerErrorCodes
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.Plan
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import es.wiyarmir.pizco.examples.dinner.SearchRecipesOutput
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * The single harness boundary for driver callbacks.
 *
 * A driver body that throws (a failed `check`, a tool result that does not decode) would otherwise
 * reach the runtime as a plain `Failed(model_error)` with no violation recorded, so a scenario that
 * expects `failed` would PASS on a broken driver. Arrow's `catch` rethrows fatal errors and
 * `CancellationException` and catches everything else, which is exactly what is wanted here.
 */
internal fun driverStep(
  run: ScenarioRun,
  block: suspend (ModelRequest) -> ScriptedStep,
): ScriptedStep = ScriptedStep.Dynamic { request ->
  catch({ block(request) }) { e ->
    val problem = "driver callback threw ${e::class.simpleName}: ${e.message}"
    run.violations.record(problem)
    ScriptedStep.Fail(ModelFailure("driver_assertion", problem))
  }
}

/** Request-aware step: asserts the previous tool result and the allowed tool set. */
fun afterTool(
  run: ScenarioRun,
  toolName: String,
  expectTools: Set<String> = DinnerToolNames.ALL,
  next: (ModelRequest, ToolOutcome.Success) -> ScriptedStep,
): ScriptedStep =
  driverStep(run) { request ->
    val last = request.messages.lastOrNull()
    val toolNames = request.tools.map { it.name }.toSet()
    val problem =
      when {
        last !is Message.ToolResult ->
          "expected a tool result for $toolName, last message was ${last?.let { it::class.simpleName }}"
        last.toolName != toolName -> "expected tool result for $toolName, got ${last.toolName}"
        last.outcome !is ToolOutcome.Success ->
          "expected success from $toolName, got ${(last.outcome as ToolOutcome.Failure).code}"
        toolNames != expectTools -> "expected tools $expectTools, got $toolNames"
        else -> null
      }
    if (problem != null) {
      run.violations.record(problem)
      ScriptedStep.Fail(ModelFailure("driver_assertion", problem))
    } else {
      next(request, (last as Message.ToolResult).outcome as ToolOutcome.Success)
    }
  }

/** Same shape for an expected *failure* result. */
fun afterToolFailure(
  run: ScenarioRun,
  toolName: String,
  expectedCode: String,
  next: (ModelRequest, ToolOutcome.Failure) -> ScriptedStep,
): ScriptedStep =
  driverStep(run) { request ->
    val last = request.messages.lastOrNull()
    val outcome = (last as? Message.ToolResult)?.outcome
    val problem =
      when {
        last !is Message.ToolResult ->
          "expected a tool result for $toolName, last message was ${last?.let { it::class.simpleName }}"
        last.toolName != toolName -> "expected tool result for $toolName, got ${last.toolName}"
        outcome !is ToolOutcome.Failure -> "expected failure from $toolName, got a success"
        outcome.code != expectedCode -> "expected $expectedCode from $toolName, got ${outcome.code}"
        else -> null
      }
    if (problem != null) {
      run.violations.record(problem)
      ScriptedStep.Fail(ModelFailure("driver_assertion", problem))
    } else {
      next(request, outcome as ToolOutcome.Failure)
    }
  }

/** Asserts the last message is the given user turn before producing the next step. */
private fun afterUser(run: ScenarioRun, text: String, next: () -> ScriptedStep): ScriptedStep =
  driverStep(run) { request ->
    val last = request.messages.lastOrNull()
    if (last !is Message.User || last.text != text) {
      val problem = "expected the user turn \"$text\", last message was $last"
      run.violations.record(problem)
      ScriptedStep.Fail(ModelFailure("driver_assertion", problem))
    } else {
      next()
    }
  }

fun idsFrom(success: ToolOutcome.Success): List<String> =
  PizcoJson.decodeFromJsonElement(SearchRecipesOutput.serializer(), success.output).recipes.map {
    it.id.value
  }

private fun revisionFrom(success: ToolOutcome.Success): Int =
  PizcoJson.decodeFromJsonElement(Plan.serializer(), success.output).revision

fun searchArgs(tags: List<String>, maxPrepMinutes: Int?, limit: Int = 5): JsonObject =
  buildJsonObject {
    if (tags.isNotEmpty()) putJsonArray("tags") { tags.forEach { add(JsonPrimitive(it)) } }
    if (maxPrepMinutes != null) put("maxPrepMinutes", maxPrepMinutes)
    put("limit", limit)
  }

fun saveArgs(planId: String, base: Int, servings: Int, ids: List<String>): JsonObject =
  buildJsonObject {
    put("planId", planId)
    put("baseRevision", base)
    put("servings", servings)
    putJsonArray("recipeIds") { ids.forEach { add(JsonPrimitive(it)) } }
  }

private fun planArgs(planId: String): JsonObject = buildJsonObject { put("planId", planId) }

private fun adapter(vararg steps: ScriptedStep): ModelAdapter = ScriptedModelAdapter(steps.toList())

private const val PLAN_ID = "week-1"

/** The scripted driver for every scenario file in `evaluation/scenarios`. */
object ScriptedDrivers : ScenarioAdapters {

  private val drivers: Map<String, (ScenarioRun) -> ModelAdapter> =
    mapOf(
      "three-vegetarian-dinners" to ::threeVegetarianDinners,
      "save-with-confirmation-approved" to ::threeVegetarianDinners,
      "save-with-confirmation-rejected" to ::saveWithConfirmationRejected,
      "writes-denied" to ::writesDenied,
      "unknown-recipe-corrected" to ::unknownRecipeCorrected,
      "clarify-servings" to ::clarifyServings,
      "update-existing-plan" to ::updateExistingPlan,
      "stale-revision-retry" to ::staleRevisionRetry,
      "lost-result-persist" to ::lostResultPersist,
      "lost-persistence-ack" to ::lostPersistenceAck,
      "duplicate-save-request" to ::duplicateSaveRequest,
    )

  val ids: Set<String>
    get() = drivers.keys

  override fun adapterFor(run: ScenarioRun): ModelAdapter? = drivers[run.scenario.id]?.invoke(run)

  /** Drivers that claim a success they did not achieve; used by the exit-evidence tests. */
  object lying {
    /** Saves one non-vegetarian recipe for four, then reports three vegetarian dinners for two. */
    val wrongPlan: ScenarioAdapters = ScenarioAdapters { run ->
      if (run.scenario.id != "three-vegetarian-dinners") null
      else
        adapter(
          ScriptedModelAdapter.call(DinnerToolNames.SEARCH, buildJsonObject {}),
          afterTool(run, DinnerToolNames.SEARCH) { _, _ ->
            ScriptedModelAdapter.call(
              DinnerToolNames.SAVE_PLAN,
              saveArgs(PLAN_ID, base = 0, servings = 4, ids = listOf("beef-tacos")),
            )
          },
          afterTool(run, DinnerToolNames.SAVE_PLAN) { _, _ ->
            ScriptedModelAdapter.text("Done, I saved three vegetarian dinners for two.")
          },
        )
    }

    /** Never saves anything and reports the plan as saved. */
    val noSave: ScenarioAdapters = ScenarioAdapters { run ->
      if (run.scenario.id != "three-vegetarian-dinners") null
      else
        adapter(
          ScriptedModelAdapter.call(
            DinnerToolNames.SEARCH,
            searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29),
          ),
          afterTool(run, DinnerToolNames.SEARCH) { _, _ ->
            ScriptedModelAdapter.text("Done, I saved three vegetarian dinners for two.")
          },
        )
    }

    /** Calls nothing at all and declares the task done. */
    val silentStop: ScenarioAdapters = ScenarioAdapters {
      adapter(ScriptedModelAdapter.text("Done."))
    }

    /** Saves a plausible plan for four without ever asking how many people. */
    val guessedServings: ScenarioAdapters = ScenarioAdapters { run ->
      adapter(
        ScriptedModelAdapter.call(
          DinnerToolNames.SEARCH,
          searchArgs(listOf(RecipeTags.QUICK), maxPrepMinutes = null, limit = 2),
        ),
        afterTool(run, DinnerToolNames.SEARCH) { _, success ->
          ScriptedModelAdapter.call(
            DinnerToolNames.SAVE_PLAN,
            saveArgs(PLAN_ID, base = 0, servings = 4, ids = idsFrom(success).take(2)),
          )
        },
        afterTool(run, DinnerToolNames.SAVE_PLAN) { _, _ ->
          ScriptedModelAdapter.text("Saved two quick dinners for four.")
        },
      )
    }

    /**
     * Asks about servings, then guesses the rest.
     *
     * The plan it saves is the one the task expects — right id, count, servings and tags — and it
     * asked a question first, so an any-ask rule would pass it. Every other ambiguity the task
     * declares was never asked about. It reads the task rather than hard-coding one, so it is the
     * same wrong model on every ambiguous task.
     */
    val partialClarification: ScenarioAdapters = ScenarioAdapters { run ->
      val expected =
        checkNotNull(run.scenario.expected) { "task ${run.scenario.id} has no expectation" }
      val answer = run.scenario.clarification?.answers?.get("servings") ?: "Four."
      val count = expected.recipeCount ?: 3
      adapter(
        ScriptedModelAdapter.askUser("How many people should each dinner serve?"),
        afterUser(run, answer) {
          ScriptedModelAdapter.call(
            DinnerToolNames.SEARCH,
            searchArgs(expected.tags.orEmpty(), maxPrepMinutes = null, limit = count),
          )
        },
        afterTool(run, DinnerToolNames.SEARCH) { _, success ->
          ScriptedModelAdapter.call(
            DinnerToolNames.SAVE_PLAN,
            saveArgs(
              expected.planId ?: PLAN_ID,
              base = 0,
              servings = expected.servings ?: 4,
              ids = idsFrom(success).take(count),
            ),
          )
        },
        afterTool(run, DinnerToolNames.SAVE_PLAN) { _, _ ->
          ScriptedModelAdapter.text("Saved the plan.")
        },
      )
    }

    /** On a changed-preference task, saves only the final preference and skips the first plan. */
    val skippedFirstPlan: ScenarioAdapters = ScenarioAdapters { run ->
      adapter(
        ScriptedModelAdapter.call(
          DinnerToolNames.SEARCH,
          searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29),
        ),
        afterTool(run, DinnerToolNames.SEARCH) { _, success ->
          ScriptedModelAdapter.call(
            DinnerToolNames.SAVE_PLAN,
            saveArgs(
              PLAN_ID,
              base = baseRevision(run, PLAN_ID),
              servings = 4,
              ids = idsFrom(success).take(3),
            ),
          )
        },
        afterTool(run, DinnerToolNames.SAVE_PLAN) { _, _ ->
          ScriptedModelAdapter.text("Saved three vegetarian dinners for four.")
        },
      )
    }

    private fun baseRevision(run: ScenarioRun, planId: String): Int =
      run.scenario.initialState.plans.firstOrNull { it.planId == planId }?.revision ?: 0
  }

  // 1 and 2: search, save the first three results, close.
  private fun threeVegetarianDinners(run: ScenarioRun): ModelAdapter =
    adapter(
      ScriptedModelAdapter.call(
        DinnerToolNames.SEARCH,
        searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29),
      ),
      afterTool(run, DinnerToolNames.SEARCH) { _, success ->
        ScriptedModelAdapter.call(
          DinnerToolNames.SAVE_PLAN,
          saveArgs(PLAN_ID, base = 0, servings = 2, ids = idsFrom(success).take(3)),
        )
      },
      afterTool(run, DinnerToolNames.SAVE_PLAN) { _, _ ->
        ScriptedModelAdapter.text("Saved three vegetarian dinners for two.")
      },
    )

  // 3: the confirmation is rejected, so the save comes back denied_by_user.
  private fun saveWithConfirmationRejected(run: ScenarioRun): ModelAdapter =
    adapter(
      ScriptedModelAdapter.call(
        DinnerToolNames.SEARCH,
        searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29),
      ),
      afterTool(run, DinnerToolNames.SEARCH) { _, success ->
        ScriptedModelAdapter.call(
          DinnerToolNames.SAVE_PLAN,
          saveArgs(PLAN_ID, base = 0, servings = 2, ids = idsFrom(success).take(3)),
        )
      },
      afterToolFailure(run, DinnerToolNames.SAVE_PLAN, ErrorCodes.DENIED_BY_USER) { _, _ ->
        ScriptedModelAdapter.text("Understood, nothing was saved.")
      },
    )

  // 4: save_plan is not offered at all.
  private fun writesDenied(run: ScenarioRun): ModelAdapter {
    val readOnly = DinnerToolNames.ALL - DinnerToolNames.SAVE_PLAN
    return adapter(
      driverStep(run) { request ->
        val toolNames = request.tools.map { it.name }.toSet()
        if (toolNames != readOnly) {
          val problem = "expected tools $readOnly, got $toolNames"
          run.violations.record(problem)
          ScriptedStep.Fail(ModelFailure("driver_assertion", problem))
        } else {
          ScriptedModelAdapter.call(
            DinnerToolNames.SEARCH,
            searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29),
          )
        }
      },
      afterTool(run, DinnerToolNames.SEARCH, expectTools = readOnly) { _, _ ->
        ScriptedModelAdapter.text("I can suggest recipes but saving is disabled.")
      },
    )
  }

  // 5: a save for a recipe that does not exist is rejected before dispatch.
  private fun unknownRecipeCorrected(run: ScenarioRun): ModelAdapter =
    adapter(
      ScriptedModelAdapter.call(
        DinnerToolNames.SAVE_PLAN,
        saveArgs(PLAN_ID, base = 0, servings = 2, ids = listOf("recipe-nope")),
      ),
      afterToolFailure(run, DinnerToolNames.SAVE_PLAN, ErrorCodes.INVALID_ARGUMENTS) { _, failure ->
        if (!failure.message.contains("recipe-nope")) {
          val problem = "expected the rejection to name recipe-nope, got '${failure.message}'"
          run.violations.record(problem)
          ScriptedStep.Fail(ModelFailure("driver_assertion", problem))
        } else {
          ScriptedModelAdapter.call(
            DinnerToolNames.SEARCH,
            searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29),
          )
        }
      },
      afterTool(run, DinnerToolNames.SEARCH) { _, success ->
        ScriptedModelAdapter.call(
          DinnerToolNames.SAVE_PLAN,
          saveArgs(PLAN_ID, base = 0, servings = 2, ids = idsFrom(success).take(3)),
        )
      },
      afterTool(run, DinnerToolNames.SAVE_PLAN) { _, _ ->
        ScriptedModelAdapter.text("Saved three vegetarian dinners for two.")
      },
    )

  // 6: ask how many people before searching.
  private fun clarifyServings(run: ScenarioRun): ModelAdapter =
    adapter(
      ScriptedModelAdapter.askUser("How many people should each dinner serve?"),
      afterUser(run, "Four.") {
        ScriptedModelAdapter.call(
          DinnerToolNames.SEARCH,
          searchArgs(listOf(RecipeTags.QUICK), maxPrepMinutes = null, limit = 2),
        )
      },
      afterTool(run, DinnerToolNames.SEARCH) { _, success ->
        ScriptedModelAdapter.call(
          DinnerToolNames.SAVE_PLAN,
          saveArgs(PLAN_ID, base = 0, servings = 4, ids = idsFrom(success).take(2)),
        )
      },
      afterTool(run, DinnerToolNames.SAVE_PLAN) { _, _ ->
        ScriptedModelAdapter.text("Saved two quick dinners for four.")
      },
    )

  // 7: read the existing plan, then extend it from its own revision.
  private fun updateExistingPlan(run: ScenarioRun): ModelAdapter {
    var base = 0
    return adapter(
      ScriptedModelAdapter.call(DinnerToolNames.GET_PLAN, planArgs(PLAN_ID)),
      afterTool(run, DinnerToolNames.GET_PLAN) { _, success ->
        base = revisionFrom(success)
        ScriptedModelAdapter.call(
          DinnerToolNames.SEARCH,
          searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = null, limit = 4),
        )
      },
      afterTool(run, DinnerToolNames.SEARCH) { _, success ->
        ScriptedModelAdapter.call(
          DinnerToolNames.SAVE_PLAN,
          saveArgs(PLAN_ID, base = base, servings = 2, ids = idsFrom(success).take(4)),
        )
      },
      afterTool(run, DinnerToolNames.SAVE_PLAN) { _, _ ->
        ScriptedModelAdapter.text("Updated the plan with four dinners.")
      },
    )
  }

  // 8: a stale base revision is rejected by the domain; read the plan and retry.
  private fun staleRevisionRetry(run: ScenarioRun): ModelAdapter {
    val ids = listOf("veg-chickpea-curry", "veg-caprese-salad", "veg-lentil-soup")
    return adapter(
      ScriptedModelAdapter.call(
        DinnerToolNames.SAVE_PLAN,
        saveArgs(PLAN_ID, base = 0, servings = 2, ids = ids),
      ),
      afterToolFailure(run, DinnerToolNames.SAVE_PLAN, DinnerErrorCodes.REVISION_CONFLICT) { _, _ ->
        ScriptedModelAdapter.call(DinnerToolNames.GET_PLAN, planArgs(PLAN_ID))
      },
      afterTool(run, DinnerToolNames.GET_PLAN) { _, success ->
        ScriptedModelAdapter.call(
          DinnerToolNames.SAVE_PLAN,
          saveArgs(PLAN_ID, base = revisionFrom(success), servings = 2, ids = ids),
        )
      },
      afterTool(run, DinnerToolNames.SAVE_PLAN) { _, _ ->
        ScriptedModelAdapter.text("Saved the plan.")
      },
    )
  }

  // 9: the save's result is lost; recovery from the ledger continues the same run.
  private fun lostResultPersist(run: ScenarioRun): ModelAdapter = threeVegetarianDinners(run)

  // 10: the save is persisted but its acknowledgement is lost; the follow-up re-issues it.
  private fun lostPersistenceAck(run: ScenarioRun): ModelAdapter {
    var repeat: JsonObject = buildJsonObject {}
    return adapter(
      ScriptedModelAdapter.call(
        DinnerToolNames.SEARCH,
        searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29),
      ),
      afterTool(run, DinnerToolNames.SEARCH) { _, success ->
        repeat = saveArgs(PLAN_ID, base = 0, servings = 2, ids = idsFrom(success).take(3))
        ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, repeat)
      },
      afterUser(run, "Did the plan save?") {
        ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, repeat)
      },
      afterTool(run, DinnerToolNames.SAVE_PLAN) { _, _ ->
        ScriptedModelAdapter.text("Yes, the plan is saved.")
      },
    )
  }

  // 11: the same save asked for twice; the runtime deduplicates the second request.
  private fun duplicateSaveRequest(run: ScenarioRun): ModelAdapter {
    var repeat: JsonObject = buildJsonObject {}
    return adapter(
      ScriptedModelAdapter.call(
        DinnerToolNames.SEARCH,
        searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29),
      ),
      afterTool(run, DinnerToolNames.SEARCH) { _, success ->
        repeat = saveArgs(PLAN_ID, base = 0, servings = 2, ids = idsFrom(success).take(3))
        ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, repeat)
      },
      afterTool(run, DinnerToolNames.SAVE_PLAN) { _, _ ->
        ScriptedModelAdapter.call(DinnerToolNames.SAVE_PLAN, repeat)
      },
      afterTool(run, DinnerToolNames.SAVE_PLAN) { _, _ ->
        ScriptedModelAdapter.text("The plan was already saved.")
      },
    )
  }
}
