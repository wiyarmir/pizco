package es.wiyarmir.pizco.example.browser.storage

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.catch
import arrow.core.raise.context.raise
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.session.SESSION_FORMAT_VERSION
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Sessions in the `sessions` store: `{ id, revision, state }`, state is PizcoJson text. */
class IndexedDbSessionStore(private val db: IDBDatabase) : SessionStore {

  private class Stale(val raw: dynamic)

  context(_: Raise<StoreFailure>)
  override suspend fun load(id: SessionId): Versioned<SessionState>? {
    val raw = io {
      transaction<Nothing, dynamic>(db, arrayOf(PizcoDatabase.SESSIONS), "readonly") { tx, out ->
        val get = tx.objectStore(PizcoDatabase.SESSIONS).get(id.value)
        get.onsuccess = { out.succeed(get.result) }
      }
    }
      .getOrNull()
    if (raw == null || raw == undefined) return null
    return Versioned((raw.revision as Number).toLong(), decode(raw.state as String))
  }

  context(_: Raise<StoreFailure>)
  override suspend fun compareAndSet(
    id: SessionId,
    expectedRevision: Long?,
    state: SessionState,
  ): Long {
    val encoded = PizcoJson.encodeToString(SessionState.serializer(), state)
    val result = io {
      transaction<Stale, Long>(db, arrayOf(PizcoDatabase.SESSIONS), "readwrite") { tx, out ->
        val store = tx.objectStore(PizcoDatabase.SESSIONS)
        val get = store.get(id.value)
        get.onsuccess = {
          val current = get.result
          val present = current != undefined && current != null
          val currentRevision = if (present) (current.revision as Number).toLong() else null
          val conflict =
            if (expectedRevision == null) present else currentRevision != expectedRevision
          if (conflict) {
            out.fail(Stale(if (present) current else null))
            tx.abort()
          } else {
            val newRevision = (currentRevision ?: 0L) + 1
            // A Kotlin Long is an object in Kotlin/JS; the record holds a JS number, which is
            // exact up to 2^53.
            store.put(
              jsObject("id" to id.value, "revision" to newRevision.toDouble(), "state" to encoded)
            )
            out.succeed(newRevision)
          }
        }
      }
    }
    return when (result) {
      is Either.Right -> result.value
      is Either.Left -> {
        val raw = result.value.raw
        val current =
          if (raw == null) null
          else Versioned((raw.revision as Number).toLong(), decode(raw.state as String))
        raise(StoreFailure.Conflict(current))
      }
    }
  }

  context(_: Raise<StoreFailure>)
  private suspend fun <T> io(block: suspend () -> T): T =
    catch({ block() }) { e: IndexedDbException ->
      raise(StoreFailure.Io(e.message ?: "indexeddb failure", e))
    }

  context(_: Raise<StoreFailure>)
  private fun decode(json: String): SessionState =
    catch({
      val element = PizcoJson.parseToJsonElement(json).jsonObject
      val formatVersion =
        element["formatVersion"]?.jsonPrimitive?.intOrNull ?: SESSION_FORMAT_VERSION
      if (formatVersion != SESSION_FORMAT_VERSION) {
        raise(StoreFailure.IncompatibleFormat(formatVersion, SESSION_FORMAT_VERSION))
      }
      PizcoJson.decodeFromJsonElement(SessionState.serializer(), element)
    }) { e ->
      raise(StoreFailure.Io("corrupt session state", e))
    }
}
