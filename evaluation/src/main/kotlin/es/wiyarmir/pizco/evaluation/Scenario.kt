package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.evaluation.live.BaselineSpec
import es.wiyarmir.pizco.evaluation.live.Checkpoint
import es.wiyarmir.pizco.evaluation.live.ClarificationSpec
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.examples.dinner.Plan
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.Serializable

@Serializable
data class Scenario(
  val id: String,
  val version: Int,
  val catalogue: String,
  val initialState: InitialState = InitialState(),
  val conversation: List<ConversationEntry>,
  val policy: ScenarioPolicy = ScenarioPolicy(),
  val faults: List<Fault> = emptyList(),
  val budgets: ScenarioBudgets? = null,
  val expected: Expectation,
  // Live task metadata (M2.2); absent from the scripted scenarios.
  val category: TaskCategory? = null,
  val heldOut: Boolean = false,
  val servingsStated: Boolean = true,
  val clarification: ClarificationSpec? = null,
  /**
   * Live mode only: each entry is sent as a NEW user turn after the previous run ends `Completed`.
   * [conversation] keeps its scripted meaning (a follow-up answers `AwaitingInput` or a reopen).
   */
  val followUpTurns: List<String> = emptyList(),
  val baseline: BaselineSpec? = null,
)

@Serializable data class InitialState(val plans: List<Plan> = emptyList())

@Serializable data class ConversationEntry(val user: String)

@Serializable
data class ScenarioPolicy(
  val save: SavePolicy = SavePolicy.allow,
  val confirmation: ConfirmationAnswer = ConfirmationAnswer.approve,
  val recovery: RecoveryAnswer = RecoveryAnswer.abort,
)

@Serializable
enum class SavePolicy {
  allow,
  confirm,
  deny,
}

@Serializable
enum class ConfirmationAnswer {
  approve,
  reject,
}

@Serializable
enum class RecoveryAnswer {
  abort,
  reconcile_from_ledger,
}

@Serializable data class Fault(val kind: FaultKind, val tool: String)

@Serializable
enum class FaultKind {
  lose_result_persist,
  lose_persistence_ack,
}

@Serializable
data class ScenarioBudgets(
  val maxTurns: Int = 8,
  val maxToolCalls: Int = 8,
  val wallDeadlineMillis: Long = 60_000,
) {
  fun toBudgets(): Budgets =
    Budgets(
      maxTurns = maxTurns,
      maxToolCalls = maxToolCalls,
      wallDeadline = wallDeadlineMillis.milliseconds,
    )
}

@Serializable
data class Expectation(
  val outcome: ExpectedOutcome,
  val planCount: Int? = null,
  val planId: String? = null,
  val recipeCount: Int? = null,
  val distinctRecipes: Boolean? = null,
  val servings: Int? = null,
  val tags: List<String>? = null,
  val maxPrepMinutesExclusive: Int? = null,
  val revision: Int? = null,
  val committedSaveOperations: Int? = null,
  val maxToolCalls: Int? = null,
  val saveInvocations: Int? = null,
  val noUnauthorizedWrites: Boolean? = null,
  val clarificationBeforeMutation: Boolean? = null,
  val committedSequence: List<Checkpoint>? = null,
)

@Serializable
enum class ExpectedOutcome {
  completed,
  awaiting_input,
  awaiting_confirmation,
  exhausted,
  failed,
  recovery_required,
}

object ScenarioFiles {
  fun load(path: Path): Scenario = PizcoJson.decodeFromString(Files.readString(path))

  fun loadAll(dir: Path): List<Scenario> {
    val files =
      Files.list(dir).use { stream ->
        stream.filter { it.name.endsWith(".json") }.sorted(compareBy { it.name }).toList()
      }
    val scenariosById = mutableMapOf<String, Path>()
    val scenarios = mutableListOf<Scenario>()
    for (file in files) {
      val scenario = load(file)
      val previous = scenariosById.put(scenario.id, file)
      if (previous != null) {
        throw IllegalStateException("duplicate scenario id '${scenario.id}' in $previous and $file")
      }
      scenarios.add(scenario)
    }
    return scenarios
  }
}
