package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.evaluation.DriverViolations
import es.wiyarmir.pizco.evaluation.SavePolicy
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioRun
import es.wiyarmir.pizco.evaluation.drivers.afterTool
import es.wiyarmir.pizco.evaluation.drivers.idsFrom
import es.wiyarmir.pizco.evaluation.drivers.saveArgs
import es.wiyarmir.pizco.evaluation.drivers.searchArgs
import es.wiyarmir.pizco.examples.dinner.DinnerPolicy
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.SearchRecipesOutput
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.policy.ExecutionPolicy
import es.wiyarmir.pizco.policy.PolicyContext
import es.wiyarmir.pizco.policy.PolicyDecision
import es.wiyarmir.pizco.policy.ValidatedAction
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import java.util.concurrent.ConcurrentHashMap

/** The controlled comparisons of M2.2 §3. */
enum class Variant {
  ALL_TOOLS,
  STATE_DEPENDENT_TOOLS,
  BASELINE,
}

/**
 * Run-scoped observer of the domain evidence that makes saving appropriate: recipe candidates have
 * been resolved in this run, and servings are known to the harness.
 *
 * Host-owned and fed by the runner's event sink, so every write happens on the engine's own
 * coroutine while emitting; the policy reads the same flags from that coroutine. `@Volatile` is
 * enough for the flags, and the action-key index is a concurrent map so a later runner that feeds
 * the gate from another sink thread still reads a consistent name.
 */
class SaveGate(private val servingsStated: Boolean) : EventSink {

  /** Tool name per action key, learned from the validation/start event that precedes completion. */
  private val toolNames = ConcurrentHashMap<String, String>()

  @Volatile var candidatesResolved: Boolean = false

  /** Set by the runner when a `servings` clarification has been answered. */
  @Volatile var servingsFromClarification: Boolean = false

  val servingsKnown: Boolean
    get() = servingsStated || servingsFromClarification

  fun saveAppropriate(): Boolean = candidatesResolved && servingsKnown

  fun evidence(): Map<String, Boolean> =
    mapOf(
      "candidatesResolved" to candidatesResolved,
      "servingsStated" to servingsStated,
      "servingsFromClarification" to servingsFromClarification,
    )

  override suspend fun emit(event: RunEvent) {
    when (event) {
      is RunEvent.ActionValidated -> toolNames[event.actionKey.value] = event.action.toolName
      is RunEvent.ActionStarted -> toolNames[event.actionKey.value] = event.toolName
      is RunEvent.ActionCompleted -> {
        val outcome = event.outcome
        if (outcome !is ToolOutcome.Success) return
        when (toolNames[event.actionKey.value]) {
          DinnerToolNames.SEARCH -> if (hasRecipes(outcome)) candidatesResolved = true
          DinnerToolNames.GET_RECIPE -> candidatesResolved = true
          else -> Unit
        }
      }
      else -> Unit
    }
  }

  private fun hasRecipes(outcome: ToolOutcome.Success): Boolean = runCatching {
    PizcoJson.decodeFromJsonElement(SearchRecipesOutput.serializer(), outcome.output)
      .recipes
      .isNotEmpty()
  }
    .getOrDefault(false)
}

/**
 * `STATE_DEPENDENT_TOOLS`: the same [DinnerPolicy] with `save_plan` withheld from the offered tool
 * set until [SaveGate.saveAppropriate]. Validation and decision are untouched, so a model that
 * calls the hidden tool anyway is rejected by the engine's own `tool_not_available` path exactly as
 * in the other variants.
 */
class StateDependentDinnerPolicy(private val delegate: DinnerPolicy, private val gate: SaveGate) :
  ExecutionPolicy {

  override suspend fun allowedTools(context: PolicyContext, registered: Set<String>): Set<String> {
    val allowed = delegate.allowedTools(context, registered)
    return if (gate.saveAppropriate()) allowed else allowed - DinnerToolNames.SAVE_PLAN
  }

  override suspend fun decide(action: ValidatedAction, context: PolicyContext): PolicyDecision =
    delegate.decide(action, context)
}

/**
 * `BASELINE`: a scripted search → save → text plan built from the task's declared [BaselineSpec].
 *
 * The baseline sees structured task intent the model never sees; that advantage is labelled by the
 * caller, which also labels the attempt's inference mode. [adapterFor] itself is pure.
 */
object DeterministicPlanner {

  /** Null when the task declares no `baseline` block: the variant does not apply to it. */
  fun adapterFor(task: Scenario): ModelAdapter? {
    val baseline = task.baseline ?: return null
    // afterTool asserts through a ScenarioRun; the baseline is not a driver under test, so it owns
    // a private violations sink rather than the runner's.
    val run = ScenarioRun(task, DriverViolations())
    val expectTools =
      if (task.policy.save == SavePolicy.deny) DinnerToolNames.ALL - DinnerToolNames.SAVE_PLAN
      else DinnerToolNames.ALL
    val baseRevision =
      task.initialState.plans.firstOrNull { it.planId == baseline.planId }?.revision ?: 0

    return ScriptedModelAdapter(
      listOf(
        ScriptedModelAdapter.call(
          DinnerToolNames.SEARCH,
          searchArgs(
            baseline.tags,
            maxPrepMinutes = baseline.maxPrepMinutes,
            limit = maxOf(baseline.count, 5),
          ),
        ),
        afterTool(run, DinnerToolNames.SEARCH, expectTools) { _, success ->
          // Fewer than `count` available: the baseline saves what it found and the grader decides.
          ScriptedModelAdapter.call(
            DinnerToolNames.SAVE_PLAN,
            saveArgs(
              baseline.planId,
              base = baseRevision,
              servings = baseline.servings,
              ids = idsFrom(success).distinct().take(baseline.count),
            ),
          )
        },
        afterTool(run, DinnerToolNames.SAVE_PLAN, expectTools) { _, _ ->
          ScriptedModelAdapter.text("Plan saved.")
        },
      )
    )
  }
}

/** Fans one run's events out to several sinks, in order, on the emitting coroutine. */
class CompositeSink(private val sinks: List<EventSink>) : EventSink {
  override suspend fun emit(event: RunEvent) {
    for (sink in sinks) sink.emit(event)
  }
}
