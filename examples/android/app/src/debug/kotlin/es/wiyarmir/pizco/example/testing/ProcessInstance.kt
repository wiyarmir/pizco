package es.wiyarmir.pizco.example.testing

import java.util.UUID

/**
 * A token minted once per process, at `Application.onCreate` (design §4.2).
 *
 * It is the only evidence available from outside that a relaunch really is a **new** process: an
 * `am kill` that left the process alive, or a launch that merely brought the old task forward,
 * would show the same token. The pid check in the death test proves the old process is gone; this
 * proves the new screen belongs to a different one.
 */
object ProcessInstance {

  /** The value before [mint] has run, which only a process without the debug Application sees. */
  const val UNMINTED: String = "unminted"

  @Volatile
  var token: String = UNMINTED
    private set

  fun mint() {
    token = UUID.randomUUID().toString()
  }
}
