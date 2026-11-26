package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.Variant
import es.wiyarmir.pizco.evaluation.live.llamaSeed
import java.nio.file.Path
import kotlin.random.Random
import kotlinx.serialization.Serializable

@Serializable
enum class ModelRole {
  candidate,
  reference,
}

@Serializable
enum class Tools {
  all,
  state_dependent;

  fun variant(): Variant =
    when (this) {
      all -> Variant.ALL_TOOLS
      state_dependent -> Variant.STATE_DEPENDENT_TOOLS
    }
}

@Serializable data class Cell(val tools: Tools, val grammar: LlamaMode)

/**
 * [repeat] is 1-based; [ordinal] is the 0-based position in the whole plan. [contract] is the
 * `search_recipes` contract id the entry runs (spec §2.7), a plain string so a record still reports
 * after its arm is removed; null only in a record written before the contract factor, which ran
 * [LEGACY_SEARCH_CONTRACT].
 */
@Serializable
data class PlanEntry(
  val taskId: String,
  val repeat: Int,
  val model: ModelRole,
  val cell: Cell,
  val seed: Int,
  val ordinal: Int,
  val contract: String? = null,
)

/** `<model>-<tools>-<grammar>`, prefixed `<contract>-` when the entry names a contract. */
fun PlanEntry.fileStem(): String {
  val stem = "${model.name}-${cell.tools.name}-${cell.grammar.label}"
  return if (contract == null) stem else "$contract-$stem"
}

/** The contract the entry ran: a legacy entry without one ran [LEGACY_SEARCH_CONTRACT]. */
val PlanEntry.contractId: String
  get() = contract ?: LEGACY_SEARCH_CONTRACT

fun PlanEntry.dir(root: Path): Path = root.resolve("attempts").resolve(taskId).resolve("r$repeat")

val ALL_CELLS: List<Cell> =
  listOf(
    Cell(Tools.all, LlamaMode.CONSTRAINED),
    Cell(Tools.all, LlamaMode.UNCONSTRAINED),
    Cell(Tools.state_dependent, LlamaMode.CONSTRAINED),
    Cell(Tools.state_dependent, LlamaMode.UNCONSTRAINED),
  )

object CampaignPlan {
  /**
   * Repeat-major. Within a repeat the tasks are shuffled by `Random(seedBase * 7919 + repeat)`, and
   * task `i` visits every contract-by-model-by-cell combination starting at combination `i % size`,
   * so no combination is always first or always last and an interruption leaves every arm within
   * one task of the others (spec §2.7). Every entry of one task and repeat shares a seed, whatever
   * its contract. The default single null contract builds the plan of a campaign written before the
   * contract factor.
   */
  fun build(
    taskIds: List<String>,
    repeats: Int,
    seedBase: Int,
    cells: List<Cell> = ALL_CELLS,
    contracts: List<String?> = listOf(null),
  ): List<PlanEntry> {
    require(contracts.isNotEmpty() && contracts.distinct().size == contracts.size) {
      "contracts must be distinct and non-empty: $contracts"
    }
    val combinations = contracts.flatMap { contract ->
      ModelRole.entries.flatMap { model -> cells.map { Triple(contract, model, it) } }
    }
    val plan = mutableListOf<PlanEntry>()
    for (repeat in 1..repeats) {
      taskIds.shuffled(Random(seedBase * 7919 + repeat)).forEachIndexed { taskIndex, taskId ->
        val seed = llamaSeed(seedBase, taskId, repeat - 1)
        for (step in combinations.indices) {
          val (contract, model, cell) = combinations[(taskIndex + step) % combinations.size]
          plan += PlanEntry(taskId, repeat, model, cell, seed, plan.size, contract)
        }
      }
    }
    return plan
  }
}
