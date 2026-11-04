package es.wiyarmir.pizco.example.browser.storage

import arrow.core.Either
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.examples.dinner.CommittedOperation
import es.wiyarmir.pizco.examples.dinner.Plan
import es.wiyarmir.pizco.examples.dinner.PlanRepository
import es.wiyarmir.pizco.examples.dinner.SaveConflict
import es.wiyarmir.pizco.examples.dinner.SaveOperation
import es.wiyarmir.pizco.examples.dinner.matches

/**
 * Plans in `plans` as `{ planId, json }`, ledger entries in `ledger` as `{ operationId,
 * idempotencyKey?, json }` with a unique index on the key property, which is absent for a null key
 * (spec §2, §2.4). Every commit is one readwrite transaction over both.
 */
class IndexedDbPlanRepository(private val db: IDBDatabase) : PlanRepository {

  private fun decodePlan(raw: dynamic): Plan =
    PizcoJson.decodeFromString(Plan.serializer(), raw.json as String)

  private fun decodeEntry(raw: dynamic): CommittedOperation =
    PizcoJson.decodeFromString(CommittedOperation.serializer(), raw.json as String)

  override suspend fun get(planId: String): Plan? =
    transaction<Nothing, Plan?>(db, arrayOf(PizcoDatabase.PLANS), "readonly") { tx, out ->
        val get = tx.objectStore(PizcoDatabase.PLANS).get(planId)
        get.onsuccess = {
          out.succeed(if (get.result == undefined) null else decodePlan(get.result))
        }
      }
      .getOrNull()

  override suspend fun list(): List<Plan> =
    transaction<Nothing, List<Plan>>(db, arrayOf(PizcoDatabase.PLANS), "readonly") { tx, out ->
        val all = tx.objectStore(PizcoDatabase.PLANS).getAll()
        all.onsuccess = { out.succeed((all.result as Array<dynamic>).map(::decodePlan)) }
      }
      .getOrNull()!!

  override suspend fun ledger(): List<CommittedOperation> =
    transaction<Nothing, List<CommittedOperation>>(db, arrayOf(PizcoDatabase.LEDGER), "readonly") {
        tx,
        out ->
        val all = tx.objectStore(PizcoDatabase.LEDGER).getAll()
        all.onsuccess = {
          out.succeed(
            (all.result as Array<dynamic>).map(::decodeEntry).sortedBy { it.committedAtMillis }
          )
        }
      }
      .getOrNull()!!

  override suspend fun commit(
    op: SaveOperation,
    idempotencyKey: String?,
    nowMillis: Long,
  ): Either<SaveConflict, CommittedOperation> {
    val entry =
      CommittedOperation(
        op.operationId,
        op.planId,
        op.revision,
        op.servings,
        op.recipeIds.toList(),
        idempotencyKey,
        nowMillis,
      )
    val newPlan = Plan(op.planId, op.servings, op.recipeIds.toList(), op.revision)
    val entryJson = PizcoJson.encodeToString(CommittedOperation.serializer(), entry)
    val planJson = PizcoJson.encodeToString(Plan.serializer(), newPlan)
    return transaction(db, arrayOf(PizcoDatabase.PLANS, PizcoDatabase.LEDGER), "readwrite") {
      tx,
      out ->
      val plans = tx.objectStore(PizcoDatabase.PLANS)
      val ledger = tx.objectStore(PizcoDatabase.LEDGER)
      fun checkRevisionAndWrite() {
        val get = plans.get(op.planId)
        get.onsuccess = {
          val current = if (get.result == undefined) null else decodePlan(get.result).revision
          if ((current ?: 0) != op.baseRevision) {
            out.fail(SaveConflict.RevisionMismatch(op.planId, current, op.baseRevision))
            tx.abort()
          } else {
            plans.put(jsObject("planId" to op.planId, "json" to planJson))
            val add =
              ledger.add(
                jsObject(
                  "operationId" to op.operationId,
                  "idempotencyKey" to idempotencyKey,
                  "json" to entryJson,
                )
              )
            add.onsuccess = { out.succeed(entry) }
          }
        }
      }
      if (idempotencyKey == null) {
        checkRevisionAndWrite()
      } else {
        val lookup = ledger.index(PizcoDatabase.KEY_INDEX).get(idempotencyKey)
        lookup.onsuccess = {
          if (lookup.result == undefined) {
            checkRevisionAndWrite()
          } else {
            val original = decodeEntry(lookup.result)
            if (original.matches(op)) {
              out.succeed(original)
            } else {
              out.fail(SaveConflict.IdempotencyKeyReused(idempotencyKey, original))
              tx.abort()
            }
          }
        }
      }
    }
  }
}
