package es.wiyarmir.pizco.example.browser.storage

object PizcoDatabase {
  const val SESSIONS = "sessions"
  const val PLANS = "plans"
  const val LEDGER = "ledger"
  const val KEY_INDEX = "idempotencyKey"
  const val VERSION = 1

  suspend fun open(name: String = "pizco"): IDBDatabase =
    openDatabase(name, VERSION) { db, _ ->
      db.createObjectStore(SESSIONS, jsObject("keyPath" to "id"))
      db.createObjectStore(PLANS, jsObject("keyPath" to "planId"))
      val ledger = db.createObjectStore(LEDGER, jsObject("keyPath" to "operationId"))
      ledger.createIndex(KEY_INDEX, KEY_INDEX, jsObject("unique" to true))
    }
}
