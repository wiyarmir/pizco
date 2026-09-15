package es.wiyarmir.pizco.example.store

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
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * A [SessionStore] backed by one JSON file per session under `dir/sessions/<id>.json`, holding
 * `{"revision": n, "state": …}`.
 *
 * **One store owner per process, by design.** The example creates a single instance in the
 * ViewModel and every session goes through it. The coroutine [Mutex] around the whole body of
 * [load] and [compareAndSet] is what makes compare-and-set atomic; the atomic rename below only
 * protects an individual file's integrity against a torn write. There is no OS file lock and no
 * cross-instance registry, so two instances over the same directory — in this process or another —
 * would race, and this store does not attempt to detect that. Blocking file I/O runs on [io],
 * `Dispatchers.IO` by default.
 */
class FileSessionStore(
  private val dir: File,
  private val io: CoroutineDispatcher = Dispatchers.IO,
) : SessionStore {
  private val mutex = Mutex()

  context(_: Raise<StoreFailure>)
  override suspend fun load(id: SessionId): Versioned<SessionState>? = mutex.withLock { read(id) }

  context(_: Raise<StoreFailure>)
  override suspend fun compareAndSet(
    id: SessionId,
    expectedRevision: Long?,
    state: SessionState,
  ): Long = mutex.withLock {
    val current = read(id)
    if (expectedRevision == null) {
      if (current != null) raise(StoreFailure.Conflict(current))
      write(id, revision = 1L, state = state)
      return@withLock 1L
    }
    if (current == null || current.revision != expectedRevision) {
      raise(StoreFailure.Conflict(current))
    }
    val newRevision = current.revision + 1
    write(id, revision = newRevision, state = state)
    newRevision
  }

  private fun fileFor(id: SessionId): File = dir.resolve("sessions").resolve("${id.value}.json")

  context(_: Raise<StoreFailure>)
  private suspend fun read(id: SessionId): Versioned<SessionState>? {
    val file = fileFor(id)
    val text =
      catch({ withContext(io) { if (file.isFile) file.readText() else null } }) { e ->
        raise(StoreFailure.Io("could not read ${file.name}", e))
      } ?: return null
    return decode(text)
  }

  /** Mirrors `InMemorySessionStore.decode`: format version first, any parse failure is [Io]. */
  context(_: Raise<StoreFailure>)
  private fun decode(text: String): Versioned<SessionState> =
    catch({
      val envelope = PizcoJson.parseToJsonElement(text).jsonObject
      val revision = envelope.getValue("revision").jsonPrimitive.long
      val stateElement = envelope.getValue("state").jsonObject
      val formatVersion =
        stateElement["formatVersion"]?.jsonPrimitive?.intOrNull ?: SESSION_FORMAT_VERSION
      if (formatVersion != SESSION_FORMAT_VERSION) {
        raise(StoreFailure.IncompatibleFormat(formatVersion, SESSION_FORMAT_VERSION))
      }
      Versioned(revision, PizcoJson.decodeFromJsonElement(SessionState.serializer(), stateElement))
    }) { e ->
      raise(StoreFailure.Io("corrupt session state", e))
    }

  context(_: Raise<StoreFailure>)
  private suspend fun write(id: SessionId, revision: Long, state: SessionState) {
    val file = fileFor(id)
    val temporary = File(file.parentFile, "${file.name}.tmp")
    val envelope = buildJsonObject {
      put("revision", JsonPrimitive(revision))
      put("state", PizcoJson.encodeToJsonElement(SessionState.serializer(), state))
    }
    val text = PizcoJson.encodeToString(JsonObject.serializer(), envelope)
    catch({
      withContext(io) {
        file.parentFile.mkdirs()
        try {
          temporary.writeText(text)
          // Atomic within one filesystem, which dir/sessions and dir/sessions/*.tmp always share:
          // a reader sees either the previous file or the complete new one, never a partial write.
          // renameTo reports failure by returning false, not by throwing.
          if (!temporary.renameTo(file)) {
            throw IOException("could not rename ${temporary.name} onto ${file.name}")
          }
        } catch (e: Throwable) {
          // Whether the write or the rename failed, the half-written temp file is ours to remove.
          temporary.delete()
          throw e
        }
      }
    }) { e ->
      raise(StoreFailure.Io("could not write ${file.name}", e))
    }
  }
}
