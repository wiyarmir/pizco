package es.wiyarmir.pizco.example.testing

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.session.SessionState
import java.io.File
import kotlinx.serialization.json.jsonObject

/**
 * Reads back what `FileSessionStore` wrote, for tests that assert on the *persisted* state rather
 * than on an in-memory snapshot.
 *
 * The envelope shape (`sessions/<id>.json` holding `{"revision": n, "state": …}`) is written in one
 * place — the store — and read in one place, here, so the two cannot drift apart across the JVM and
 * instrumented suites.
 */
object StoredSessions {
  fun file(dir: File, sessionId: String): File =
    dir.resolve("sessions").resolve("$sessionId.json")

  /** The persisted state, or null if the session has never been written. */
  fun read(dir: File, sessionId: String): SessionState? {
    val file = file(dir, sessionId)
    if (!file.isFile) return null
    val envelope = PizcoJson.parseToJsonElement(file.readText()).jsonObject
    return PizcoJson.decodeFromJsonElement(
      SessionState.serializer(),
      envelope.getValue("state").jsonObject,
    )
  }

}
