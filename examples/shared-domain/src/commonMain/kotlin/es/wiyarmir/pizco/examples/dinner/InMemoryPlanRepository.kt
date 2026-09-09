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

  override suspend fun get(planId: String): Plan? = mutex.withLock { plans[planId] }

  override suspend fun list(): List<Plan> = mutex.withLock { plans.values.toList() }

  override suspend fun commit(
    op: SaveOperation,
    idempotencyKey: String?,
    nowMillis: Long,
  ): Either<SaveConflict, CommittedOperation> = mutex.withLock {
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
    Either.Right(entry)
  }

  override suspend fun ledger(): List<CommittedOperation> = mutex.withLock { committed.toList() }
}
