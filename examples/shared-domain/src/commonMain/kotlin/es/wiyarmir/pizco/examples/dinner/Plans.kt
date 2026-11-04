package es.wiyarmir.pizco.examples.dinner

import arrow.core.Either
import kotlinx.serialization.Serializable

@Serializable
public data class Plan(
  val planId: String,
  val servings: Int,
  val recipeIds: List<RecipeId>,
  val revision: Int,
)

public data class SaveOperation(
  val planId: String,
  val baseRevision: Int,
  val servings: Int,
  val recipeIds: List<RecipeId>,
) {
  public val revision: Int
    get() = baseRevision + 1

  public val operationId: String
    get() = operationId(planId, revision)

  public companion object {
    public fun operationId(planId: String, revision: Int): String = "$planId@$revision"
  }
}

@Serializable
public data class CommittedOperation(
  val operationId: String,
  val planId: String,
  val revision: Int,
  val servings: Int,
  val recipeIds: List<RecipeId>,
  val idempotencyKey: String?,
  val committedAtMillis: Long,
)

public sealed interface SaveConflict {
  public data class RevisionMismatch(val planId: String, val current: Int?, val expected: Int) :
    SaveConflict

  /**
   * [idempotencyKey] already names a committed operation whose fields differ from the one offered.
   * A key must always carry the same operation; nothing is written.
   */
  public data class IdempotencyKeyReused(
    val idempotencyKey: String,
    val original: CommittedOperation,
  ) : SaveConflict
}

/**
 * Replay equality: the operation fields a key binds. `committedAtMillis` and `operationId` are
 * excluded — the first is the clock, the second is derived from planId and baseRevision.
 */
public fun CommittedOperation.matches(op: SaveOperation): Boolean =
  planId == op.planId &&
    revision == op.revision &&
    servings == op.servings &&
    recipeIds == op.recipeIds

public interface PlanRepository {
  public suspend fun get(planId: String): Plan?

  public suspend fun list(): List<Plan>

  public suspend fun commit(
    op: SaveOperation,
    idempotencyKey: String?,
    nowMillis: Long,
  ): Either<SaveConflict, CommittedOperation>

  public suspend fun ledger(): List<CommittedOperation>
}
