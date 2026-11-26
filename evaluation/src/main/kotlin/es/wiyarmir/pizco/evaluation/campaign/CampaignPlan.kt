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

/** [repeat] is 1-based; [ordinal] is the 0-based position in the whole plan. */
@Serializable
data class PlanEntry(
  val taskId: String,
  val repeat: Int,
  val model: ModelRole,
  val cell: Cell,
  val seed: Int,
  val ordinal: Int,
)

fun PlanEntry.fileStem(): String = "${model.name}-${cell.tools.name}-${cell.grammar.label}"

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
   * task `i` visits every model-by-cell combination starting at combination `i % size`, so no
   * combination is always first or always last. Every entry of one task and repeat shares a seed.
   */
  fun build(
    taskIds: List<String>,
    repeats: Int,
    seedBase: Int,
    cells: List<Cell> = ALL_CELLS,
  ): List<PlanEntry> {
    val combinations = ModelRole.entries.flatMap { model -> cells.map { model to it } }
    val plan = mutableListOf<PlanEntry>()
    for (repeat in 1..repeats) {
      taskIds.shuffled(Random(seedBase * 7919 + repeat)).forEachIndexed { taskIndex, taskId ->
        val seed = llamaSeed(seedBase, taskId, repeat - 1)
        for (step in combinations.indices) {
          val (model, cell) = combinations[(taskIndex + step) % combinations.size]
          plan += PlanEntry(taskId, repeat, model, cell, seed, plan.size)
        }
      }
    }
    return plan
  }
}
