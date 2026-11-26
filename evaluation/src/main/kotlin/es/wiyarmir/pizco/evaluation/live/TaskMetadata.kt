package es.wiyarmir.pizco.evaluation.live

import kotlinx.serialization.Serializable

/**
 * Metadata carried by a live task file on top of the scripted
 * [es.wiyarmir.pizco.evaluation.Scenario] format. Every field is optional so the scripted scenarios
 * decode unchanged.
 */
@Serializable
enum class TaskCategory {
  straightforward,
  ambiguous,
  missing_recipe,
  changed_preference,
  denied_write,
  lost_acknowledgement,
  dietary_constraint,
  servings,
  exclusion,
  conflicting_constraints,
}

/** The corpus-v1 strata (M4.3 spec §1.2); derived from the category, never stored. */
enum class Stratum {
  everyday,
  challenge,
}

val TaskCategory.stratum: Stratum
  get() =
    when (this) {
      TaskCategory.straightforward,
      TaskCategory.dietary_constraint,
      TaskCategory.servings,
      TaskCategory.exclusion,
      TaskCategory.changed_preference -> Stratum.everyday
      TaskCategory.ambiguous,
      TaskCategory.missing_recipe,
      TaskCategory.conflicting_constraints,
      TaskCategory.denied_write,
      TaskCategory.lost_acknowledgement -> Stratum.challenge
    }

/** Fixed answers the clarification driver may give, keyed by supported question shape. */
@Serializable
data class ClarificationSpec(val answers: Map<String, String>, val maxInteractions: Int = 2)

/** Structured task intent for the deterministic baseline planner. */
@Serializable
data class BaselineSpec(
  val planId: String,
  val tags: List<String> = emptyList(),
  val maxPrepMinutes: Int? = null,
  val count: Int,
  val servings: Int,
)

/** One expected ledger entry, in commit order. Null fields are not checked. */
@Serializable
data class Checkpoint(
  val revision: Int? = null,
  val servings: Int? = null,
  val tags: List<String>? = null,
  val recipeCount: Int? = null,
)
