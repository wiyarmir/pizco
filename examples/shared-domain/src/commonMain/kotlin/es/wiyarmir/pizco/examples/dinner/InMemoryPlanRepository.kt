package es.wiyarmir.pizco.examples.dinner

import arrow.core.Either
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Mutex-guarded map; seed writes plans only, not the ledger. */
public class InMemoryPlanRepository(seed: List<Plan> = emptyList()) : PlanRepository {
  private val mutex = Mutex()
  // Copies of the caller's lists throughout: a plan or ledger entry handed out (or seeded in)
  // must never alias a collection the caller can still mutate.
  private val plans =
    LinkedHashMap<String, Plan>().apply {
      seed.forEach { put(it.planId, it.copy(recipeIds = it.recipeIds.toList())) }
    }
  private val committed = mutableListOf<CommittedOperation>()

  // Detached copies on the way out too: a caller must not be able to corrupt stored evidence by
  // mutating the recipeIds list of a value this repository handed back.
  private fun Plan.detached(): Plan = copy(recipeIds = recipeIds.toList())

  private fun CommittedOperation.detached(): CommittedOperation =
    copy(recipeIds = recipeIds.toList())

  override suspend fun get(planId: String): Plan? = mutex.withLock { plans[planId]?.detached() }

  override suspend fun list(): List<Plan> = mutex.withLock { plans.values.map { it.detached() } }

  override suspend fun commit(
    op: SaveOperation,
    idempotencyKey: String?,
    nowMillis: Long,
  ): Either<SaveConflict, CommittedOperation> = mutex.withLock {
    if (idempotencyKey != null) {
      val original = committed.firstOrNull { it.idempotencyKey == idempotencyKey }
      if (original != null) {
        return@withLock if (original.matches(op)) {
          Either.Right(original.detached())
        } else {
          Either.Left(SaveConflict.IdempotencyKeyReused(idempotencyKey, original.detached()))
        }
      }
    }
    val current = plans[op.planId]?.revision
    if ((current ?: 0) != op.baseRevision) {
      return@withLock Either.Left(
        SaveConflict.RevisionMismatch(op.planId, current, op.baseRevision)
      )
    }
    val recipeIds = op.recipeIds.toList()
    plans[op.planId] = Plan(op.planId, op.servings, recipeIds, op.revision)
    val entry =
      CommittedOperation(
        op.operationId,
        op.planId,
        op.revision,
        op.servings,
        recipeIds,
        idempotencyKey,
        nowMillis,
      )
    committed.add(entry)
    Either.Right(entry.detached())
  }

  override suspend fun ledger(): List<CommittedOperation> = mutex.withLock {
    committed.map { it.detached() }
  }
}
