package es.wiyarmir.pizco.interop.apple

import arrow.core.raise.Raise
import arrow.core.raise.catch
import arrow.core.raise.context.raise
import arrow.core.raise.either
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.session.SESSION_FORMAT_VERSION
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore as CoreSessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * How a host finishes one [SessionStoreHandler.startLoad]. Exactly one method decides the call;
 * every later invocation is counted as a late completion and otherwise ignored.
 *
 * The four failure shapes are deliberately distinct: a missing session, an unreadable medium and a
 * state written by a newer format version are three different things to a host, and none is folded
 * into another.
 */
public interface LoadCompletion {
  /** [stateJson] is exactly the text a previous [CasCompletion]-completed store call was given. */
  public fun found(revision: Long, stateJson: String)

  public fun missing()

  public fun incompatibleFormat(found: Int, expected: Int)

  public fun io(message: String)

  /** The host abandoned the call: the caller sees a genuine cancellation. */
  public fun cancelled()
}

/**
 * How a host finishes one [SessionStoreHandler.startCompareAndSet].
 *
 * [stored] must carry the revision the store now holds, which is always the expected revision plus
 * one (`1` on create). Anything else is a store that reordered revisions and is reported as
 * [StoreErrorKind.REVISION_MISMATCH], not silently accepted.
 *
 * [conflict] carries the state the store actually holds when it knows it; both arguments are null
 * when it does not (a create-if-absent that found something it could not read back, say). A
 * `currentStateJson` the facade cannot decode — malformed, or written by another format version —
 * is treated the same way: the failure stays a conflict, with no current state attached, because a
 * conflict the caller cannot see the state of is still a conflict and never an I/O failure.
 */
public interface CasCompletion {
  public fun stored(newRevision: Long)

  public fun conflict(currentRevision: Long?, currentStateJson: String?)

  public fun incompatibleFormat(found: Int, expected: Int)

  public fun io(message: String)

  public fun cancelled()
}

/**
 * A session store authored in Swift (spec §2.5). The facade owns encode and decode: the handler is
 * given opaque text and hands the same text back.
 *
 * **Atomicity is the handler's obligation.** Compare and write are one atomic step against the
 * medium — a per-session lock held across both, plus temp-file-and-rename or the medium's own
 * conditional write. An actor is not enough on its own, because the method suspends between the
 * compare and the write and another call can interleave there. Two concurrent calls for one session
 * must yield exactly one [CasCompletion.stored] and one [CasCompletion.conflict].
 */
public interface SessionStoreHandler {
  public fun startLoad(sessionId: String, completion: LoadCompletion): HostCancelToken?

  /** [expectedRevision] `null` is create-if-absent: an existing session is a conflict. */
  public fun startCompareAndSet(
    sessionId: String,
    expectedRevision: Long?,
    stateJson: String,
    completion: CasCompletion,
  ): HostCancelToken?
}

/**
 * The prefix of the [StoreFailure.Io] message the facade raises when a host store returns a
 * revision other than the one it was told to write.
 *
 * Core's [StoreFailure] is sealed and cannot carry a facade-specific case, so this message prefix
 * *is* the marker: `StoreFailure.toStoreError()` in `Mapping.kt` recognises it and maps it to
 * [StoreErrorKind.REVISION_MISMATCH] rather than [StoreErrorKind.IO]. Change one site and the other
 * must change with it.
 *
 * The prefix is namespaced so a host's own `io(message)` cannot plausibly collide with it: this
 * exact text is only ever produced by [HostStore.compareAndSet], a few lines below.
 */
internal const val REVISION_MISMATCH_PREFIX: String = "pizco.revision_mismatch:"

/** What a [LoadCompletion] decided, before it becomes a core return or a `raise`. */
private sealed interface HostLoadOutcome {
  class Found(val revision: Long, val stateJson: String) : HostLoadOutcome

  data object Missing : HostLoadOutcome

  class IncompatibleFormat(val found: Int, val expected: Int) : HostLoadOutcome

  class Io(val message: String) : HostLoadOutcome
}

/** What a [CasCompletion] decided. */
private sealed interface HostCasOutcome {
  class Stored(val newRevision: Long) : HostCasOutcome

  class Conflict(val currentRevision: Long?, val currentStateJson: String?) : HostCasOutcome

  class IncompatibleFormat(val found: Int, val expected: Int) : HostCasOutcome

  class Io(val message: String) : HostCasOutcome
}

/**
 * The core [CoreSessionStore] a Swift [SessionStoreHandler] is seen as.
 *
 * Encoding and decoding are the facade's, byte for byte what `InMemorySessionStore` does: the same
 * `PizcoJson`, the same format-version check before deserialisation, and the same `Io("corrupt
 * session state")` for text that will not parse. A host that stores what it is given and returns it
 * unchanged is therefore interchangeable with core's own store.
 */
internal class HostStore(
  private val handler: SessionStoreHandler,
  private val lateCompletions: LateCompletionCounter,
) : CoreSessionStore {

  context(_: Raise<StoreFailure>)
  override suspend fun load(id: SessionId): Versioned<SessionState>? {
    val outcome =
      hostCall<HostLoadOutcome>(lateCompletions) { resume ->
        handler.startLoad(id.value, HostLoadCompletion(resume))
      }
    return when (outcome) {
      is HostLoadOutcome.Found -> Versioned(outcome.revision, decode(outcome.stateJson))
      HostLoadOutcome.Missing -> null
      is HostLoadOutcome.IncompatibleFormat ->
        raise(StoreFailure.IncompatibleFormat(outcome.found, outcome.expected))
      is HostLoadOutcome.Io -> raise(StoreFailure.Io(outcome.message))
    }
  }

  context(_: Raise<StoreFailure>)
  override suspend fun compareAndSet(
    id: SessionId,
    expectedRevision: Long?,
    state: SessionState,
  ): Long {
    val stateJson = PizcoJson.encodeToString(SessionState.serializer(), state)
    val outcome =
      hostCall<HostCasOutcome>(lateCompletions) { resume ->
        handler.startCompareAndSet(
          id.value,
          expectedRevision,
          stateJson,
          HostCasCompletion(resume),
        )
      }
    return when (outcome) {
      is HostCasOutcome.Stored -> {
        val expected = (expectedRevision ?: 0L) + 1L
        if (outcome.newRevision != expected) {
          raise(
            StoreFailure.Io(
              "$REVISION_MISMATCH_PREFIX expected $expected, store returned ${outcome.newRevision}"
            )
          )
        }
        outcome.newRevision
      }
      is HostCasOutcome.Conflict -> {
        val revision = outcome.currentRevision
        // Both or neither, and the decode is defensive: a half-reported or undecodable conflict is
        // a conflict the store could not describe, never an Io or an IncompatibleFormat. Raising
        // what `decode` raises here would turn a lost race into a corruption report.
        val state = outcome.currentStateJson?.let { decodeOrNull(it) }
        val current = if (revision != null && state != null) Versioned(revision, state) else null
        raise(StoreFailure.Conflict(current))
      }
      is HostCasOutcome.IncompatibleFormat ->
        raise(StoreFailure.IncompatibleFormat(outcome.found, outcome.expected))
      is HostCasOutcome.Io -> raise(StoreFailure.Io(outcome.message))
    }
  }

  /** [decode], with every failure flattened to `null`; see the [CasCompletion.conflict] branch. */
  private fun decodeOrNull(json: String): SessionState? = either { decode(json) }.getOrNull()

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

private class HostLoadCompletion(private val resume: (HostResult<HostLoadOutcome>) -> Unit) :
  LoadCompletion {
  override fun found(revision: Long, stateJson: String) {
    resume(HostResult.Value(HostLoadOutcome.Found(revision, stateJson)))
  }

  override fun missing() {
    resume(HostResult.Value(HostLoadOutcome.Missing))
  }

  override fun incompatibleFormat(found: Int, expected: Int) {
    resume(HostResult.Value(HostLoadOutcome.IncompatibleFormat(found, expected)))
  }

  override fun io(message: String) {
    resume(HostResult.Value(HostLoadOutcome.Io(message)))
  }

  override fun cancelled() {
    resume(HostResult.Cancelled)
  }
}

private class HostCasCompletion(private val resume: (HostResult<HostCasOutcome>) -> Unit) :
  CasCompletion {
  override fun stored(newRevision: Long) {
    resume(HostResult.Value(HostCasOutcome.Stored(newRevision)))
  }

  override fun conflict(currentRevision: Long?, currentStateJson: String?) {
    resume(HostResult.Value(HostCasOutcome.Conflict(currentRevision, currentStateJson)))
  }

  override fun incompatibleFormat(found: Int, expected: Int) {
    resume(HostResult.Value(HostCasOutcome.IncompatibleFormat(found, expected)))
  }

  override fun io(message: String) {
    resume(HostResult.Value(HostCasOutcome.Io(message)))
  }

  override fun cancelled() {
    resume(HostResult.Cancelled)
  }
}
