package es.wiyarmir.pizco.interop.apple

import arrow.core.Either
import arrow.core.raise.either
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.SESSION_FORMAT_VERSION
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.tool.ToolRegistry as CoreToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

private class StoreToken : HostCancelToken {
  var cancellations: Int = 0
    private set

  override fun cancel() {
    cancellations++
  }
}

/**
 * A Swift-style store, written in Kotlin: it only ever sees opaque text.
 *
 * [serialise] is the atomicity obligation §2.5 puts on the host. With it, the compare and the write
 * happen under one lock and two concurrent calls for a session yield one `stored` and one
 * `conflict`. Without it the two steps are separated by a [yield] — exactly the suspension a Swift
 * actor does *not* protect — and a race double-stores.
 *
 * The new revision is computed from the entry as it is at write time, which is what a store that
 * re-reads the medium to append does; under the lock that is always `expected + 1`, and unlocked it
 * is what makes the second writer's answer visibly wrong.
 */
private class InMemoryStoreHandler(
  private val scope: CoroutineScope,
  private val serialise: Boolean = true,
) : SessionStoreHandler {
  private val mutex = Mutex()
  private val entries = mutableMapOf<String, Versioned<String>>()

  var stores: Int = 0
    private set

  var conflicts: Int = 0
    private set

  fun entry(sessionId: String): Versioned<String>? = entries[sessionId]

  /** Puts [stateJson] in place as a host would have written it, bypassing the facade. */
  fun seed(sessionId: String, revision: Long, stateJson: String) {
    entries[sessionId] = Versioned(revision, stateJson)
  }

  override fun startLoad(sessionId: String, completion: LoadCompletion): HostCancelToken? {
    scope.launch {
      val entry = entries[sessionId]
      if (entry == null) completion.missing() else completion.found(entry.revision, entry.value)
    }
    return null
  }

  override fun startCompareAndSet(
    sessionId: String,
    expectedRevision: Long?,
    stateJson: String,
    completion: CasCompletion,
  ): HostCancelToken? {
    scope.launch {
      if (serialise) {
        mutex.withLock { compareAndWrite(sessionId, expectedRevision, stateJson, completion) }
      } else {
        compareAndWrite(sessionId, expectedRevision, stateJson, completion)
      }
    }
    return null
  }

  private suspend fun compareAndWrite(
    sessionId: String,
    expectedRevision: Long?,
    stateJson: String,
    completion: CasCompletion,
  ) {
    val current = entries[sessionId]
    val matches =
      if (expectedRevision == null) current == null else current?.revision == expectedRevision
    yield()
    if (!matches) {
      conflicts++
      completion.conflict(current?.revision, current?.value)
      return
    }
    val newRevision = (entries[sessionId]?.revision ?: 0L) + 1L
    entries[sessionId] = Versioned(newRevision, stateJson)
    stores++
    completion.stored(newRevision)
  }
}

/** A handler that decides each call synchronously, or (with [startOnly]) never at all. */
private class ScriptedStoreHandler(
  private val onLoad: (LoadCompletion) -> Unit = { it.missing() },
  private val onCas: (Long?, String, CasCompletion) -> Unit = { _, _, c -> c.stored(1L) },
  private val token: HostCancelToken? = null,
  private val startOnly: Boolean = false,
) : SessionStoreHandler {
  var loads: Int = 0
    private set

  override fun startLoad(sessionId: String, completion: LoadCompletion): HostCancelToken? {
    loads++
    if (!startOnly) onLoad(completion)
    return token
  }

  override fun startCompareAndSet(
    sessionId: String,
    expectedRevision: Long?,
    stateJson: String,
    completion: CasCompletion,
  ): HostCancelToken? {
    if (!startOnly) onCas(expectedRevision, stateJson, completion)
    return token
  }
}

private const val SESSION = "s1"

private fun stateOf(id: String = SESSION): SessionState =
  SessionState(sessionId = SessionId(id), modelId = "scripted")

private fun encoded(state: SessionState): String =
  PizcoJson.encodeToString(SessionState.serializer(), state)

/** A format-1 state as a v0.1.x facade wrote it: no formatVersion key, the user text as `text`. */
private fun v1State(formatVersionField: String = ""): String =
  """{$formatVersionField"sessionId":"$SESSION","modelId":"scripted",""" +
    """"transcript":[{"type":"user","text":"add apples"}]}"""

private suspend fun HostStore.loadEither(
  id: String = SESSION
): Either<StoreFailure, Versioned<SessionState>?> = either { load(SessionId(id)) }

private suspend fun HostStore.casEither(
  expectedRevision: Long?,
  state: SessionState = stateOf(),
  id: String = SESSION,
): Either<StoreFailure, Long> = either { compareAndSet(SessionId(id), expectedRevision, state) }

private fun failureOf(result: Either<StoreFailure, Any?>): StoreFailure =
  when (result) {
    is Either.Left -> result.value
    is Either.Right -> fail("expected a store failure, got ${result.value}")
  }

private fun <T> valueOf(result: Either<StoreFailure, T>): T =
  when (result) {
    is Either.Left -> fail("expected a value, got ${result.value}")
    is Either.Right -> result.value
  }

/**
 * A Swift-authored session store driven through the facade's [HostStore] and, for the end-to-end
 * case, through a real core `Session` (spec §2.5).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StoreAdapterTest {

  @Test
  fun createIfAbsentStoresRevisionOneAndTheSecondCreateConflicts() = runTest {
    val handler = InMemoryStoreHandler(backgroundScope)
    val store = HostStore(handler, LateCompletionCounter())

    val first = store.casEither(null)
    assertEquals(1L, valueOf(first))
    assertEquals(1, handler.stores)
    assertEquals(1L, assertNotNull(handler.entry(SESSION)).revision)

    val second = store.casEither(null)
    val conflict = assertIs<StoreFailure.Conflict>(failureOf(second))
    assertEquals(1L, assertNotNull(conflict.current).revision)
    assertEquals(stateOf(), conflict.current!!.value)
    assertEquals(1, handler.stores)
    assertEquals(1, handler.conflicts)
  }

  @Test
  fun aStoreThatReturnsTheWrongRevisionIsARevisionMismatchNotASuccess() = runTest {
    // A misbehaving store: it writes, but reports a revision two ahead of the one it was told.
    val handler =
      ScriptedStoreHandler(onCas = { expected, _, c -> c.stored((expected ?: 0L) + 2L) })
    val store = HostStore(handler, LateCompletionCounter())

    val failure = failureOf(store.casEither(3L))
    val io = assertIs<StoreFailure.Io>(failure)
    assertEquals("pizco.revision_mismatch: expected 4, store returned 5", io.message)
    assertEquals(StoreErrorKind.REVISION_MISMATCH, io.toStoreError().kind)
    assertEquals(io.message, io.toStoreError().message)
  }

  @Test
  fun aPlainIoFailureStaysIoAndIsNotMistakenForARevisionMismatch() = runTest {
    val handler = ScriptedStoreHandler(onCas = { _, _, c -> c.io("disk full") })
    val store = HostStore(handler, LateCompletionCounter())

    val io = assertIs<StoreFailure.Io>(failureOf(store.casEither(1L)))
    assertEquals("disk full", io.message)
    assertEquals(StoreErrorKind.IO, io.toStoreError().kind)
  }

  @Test
  fun theFourLoadCompletionsMapToFourDistinctOutcomes() = runTest {
    val counter = LateCompletionCounter()

    val missing = HostStore(ScriptedStoreHandler(onLoad = { it.missing() }), counter).loadEither()
    assertNull(valueOf(missing))

    val state = stateOf()
    val found =
      HostStore(ScriptedStoreHandler(onLoad = { it.found(7L, encoded(state)) }), counter)
        .loadEither()
    assertEquals(Versioned(7L, state), valueOf(found))

    val incompatible =
      HostStore(
          ScriptedStoreHandler(onLoad = { it.incompatibleFormat(99, SESSION_FORMAT_VERSION) }),
          counter,
        )
        .loadEither()
    assertEquals(
      StoreFailure.IncompatibleFormat(99, SESSION_FORMAT_VERSION),
      failureOf(incompatible),
    )
    assertEquals(
      StoreErrorKind.INCOMPATIBLE_FORMAT,
      (failureOf(incompatible) as StoreFailure.IncompatibleFormat).toStoreError().kind,
    )

    val io = HostStore(ScriptedStoreHandler(onLoad = { it.io("unreadable") }), counter).loadEither()
    assertEquals("unreadable", assertIs<StoreFailure.Io>(failureOf(io)).message)
  }

  @Test
  fun theFourCasCompletionsMapToFourDistinctOutcomes() = runTest {
    val counter = LateCompletionCounter()
    val state = stateOf()

    val stored =
      HostStore(ScriptedStoreHandler(onCas = { _, _, c -> c.stored(1L) }), counter).casEither(null)
    assertEquals(1L, valueOf(stored))

    val conflict =
      HostStore(
          ScriptedStoreHandler(onCas = { _, _, c -> c.conflict(4L, encoded(state)) }),
          counter,
        )
        .casEither(2L)
    assertEquals(
      StoreFailure.Conflict(Versioned(4L, state)),
      assertIs<StoreFailure.Conflict>(failureOf(conflict)),
    )

    // Both null: the store knows it conflicted but cannot describe what it holds.
    val blindConflict =
      HostStore(ScriptedStoreHandler(onCas = { _, _, c -> c.conflict(null, null) }), counter)
        .casEither(2L)
    assertNull(assertIs<StoreFailure.Conflict>(failureOf(blindConflict)).current)

    val incompatible =
      HostStore(ScriptedStoreHandler(onCas = { _, _, c -> c.incompatibleFormat(99, 1) }), counter)
        .casEither(2L)
    assertEquals(StoreFailure.IncompatibleFormat(99, 1), failureOf(incompatible))

    val io =
      HostStore(ScriptedStoreHandler(onCas = { _, _, c -> c.io("disk full") }), counter)
        .casEither(2L)
    assertEquals("disk full", assertIs<StoreFailure.Io>(failureOf(io)).message)
  }

  @Test
  fun aConflictWhoseStateWillNotParseIsStillAConflict() = runTest {
    // The failure the caller must see is "you lost the race", not "the medium is corrupt": the
    // decode of the conflicting state is defensive, so an undecodable current state costs the
    // caller the state, not the diagnosis.
    val store =
      HostStore(
        ScriptedStoreHandler(onCas = { _, _, c -> c.conflict(4L, "{not json") }),
        LateCompletionCounter(),
      )

    assertNull(assertIs<StoreFailure.Conflict>(failureOf(store.casEither(2L))).current)
  }

  @Test
  fun aConflictWhoseStateIsFromAnotherFormatVersionIsStillAConflict() = runTest {
    val alien = """{"formatVersion":99,"sessionId":"s1","modelId":"scripted"}"""
    val store =
      HostStore(
        ScriptedStoreHandler(onCas = { _, _, c -> c.conflict(4L, alien) }),
        LateCompletionCounter(),
      )

    assertNull(assertIs<StoreFailure.Conflict>(failureOf(store.casEither(2L))).current)
  }

  @Test
  fun aStateJsonTheFacadeCannotParseIsCorruptSessionState() = runTest {
    val handler = ScriptedStoreHandler(onLoad = { it.found(1L, "{not json") })
    val store = HostStore(handler, LateCompletionCounter())

    val io = assertIs<StoreFailure.Io>(failureOf(store.loadEither()))
    assertEquals("corrupt session state", io.message)
    assertEquals(StoreErrorKind.IO, io.toStoreError().kind)
  }

  @Test
  fun aStateJsonFromAnotherFormatVersionIsIncompatibleFormatNotCorruption() = runTest {
    val alien = """{"formatVersion":99,"sessionId":"s1","modelId":"scripted"}"""
    val store =
      HostStore(ScriptedStoreHandler(onLoad = { it.found(1L, alien) }), LateCompletionCounter())

    assertEquals(
      StoreFailure.IncompatibleFormat(99, SESSION_FORMAT_VERSION),
      failureOf(store.loadEither()),
    )
  }

  @Test
  fun v1RecordWithoutVersionLoadsMigrated() = runTest {
    val handler = InMemoryStoreHandler(backgroundScope)
    handler.seed(SESSION, 7L, v1State())
    val store = HostStore(handler, LateCompletionCounter())

    val loaded = assertNotNull(valueOf(store.loadEither()))

    assertEquals(7L, loaded.revision)
    assertEquals(SESSION_FORMAT_VERSION, loaded.value.formatVersion)
    assertEquals(listOf<Message>(Message.User("add apples")), loaded.value.transcript)
    assertEquals(Versioned(7L, v1State()), handler.entry(SESSION))
    assertEquals(0, handler.stores)
  }

  @Test
  fun v1RecordWithVersionOneLoadsMigrated() = runTest {
    val handler = InMemoryStoreHandler(backgroundScope)
    val stored = v1State(formatVersionField = "\"formatVersion\":1,")
    handler.seed(SESSION, 7L, stored)
    val store = HostStore(handler, LateCompletionCounter())

    val loaded = assertNotNull(valueOf(store.loadEither()))

    assertEquals(7L, loaded.revision)
    assertEquals(SESSION_FORMAT_VERSION, loaded.value.formatVersion)
    assertEquals(listOf<Message>(Message.User("add apples")), loaded.value.transcript)
    assertEquals(Versioned(7L, stored), handler.entry(SESSION))
    assertEquals(0, handler.stores)
  }

  @Test
  fun v2WriteIsExplicitAndLoadDoesNotRewrite() = runTest {
    val handler = InMemoryStoreHandler(backgroundScope)
    handler.seed(SESSION, 7L, v1State())
    val store = HostStore(handler, LateCompletionCounter())

    val loaded = assertNotNull(valueOf(store.loadEither()))
    val next = store.casEither(loaded.revision, loaded.value)

    assertEquals(8L, valueOf(next))
    assertEquals(1, handler.stores)
    val written = assertNotNull(handler.entry(SESSION))
    assertEquals(8L, written.revision)
    assertTrue(written.value.contains("\"formatVersion\":2"), written.value)
    val reloaded = assertNotNull(valueOf(store.loadEither()))
    assertEquals(written, handler.entry(SESSION))
    assertEquals(1, handler.stores)
    assertEquals(8L, reloaded.revision)
    assertEquals(listOf<Message>(Message.User("add apples")), reloaded.value.transcript)
  }

  @Test
  fun twoConcurrentCasCallsAgainstASerialisingStoreYieldOneStoredAndOneConflict() = runTest {
    val handler = InMemoryStoreHandler(backgroundScope, serialise = true)
    val store = HostStore(handler, LateCompletionCounter())
    assertEquals(1L, valueOf(store.casEither(null)))

    val results = mutableListOf<Either<StoreFailure, Long>>()
    val a = launch { results += store.casEither(1L) }
    val b = launch { results += store.casEither(1L) }
    a.join()
    b.join()

    assertEquals(2, results.size)
    assertEquals(1, results.count { it is Either.Right && it.value == 2L })
    assertEquals(1, results.count { it is Either.Left && it.value is StoreFailure.Conflict })
    // Two calls, one write on top of the create: the lock did its job.
    assertEquals(2, handler.stores)
    assertEquals(1, handler.conflicts)
    assertEquals(2L, assertNotNull(handler.entry(SESSION)).revision)
  }

  @Test
  fun anUnlockedStoreDoubleStoresWhenRacedAndTheFacadeCatchesTheSecondAnswer() = runTest {
    // Documents the obligation §2.5 puts on the host: this handler compares, suspends, then
    // writes. Two concurrent calls both pass the compare, so both write — the medium is corrupted
    // whatever the facade does. What the facade guarantees is that the caller is told: the second
    // writer's fresh read makes it answer `stored(3)` where the facade expected 2, so it is raised
    // as a revision mismatch rather than accepted as a successful write of revision 2.
    val handler = InMemoryStoreHandler(backgroundScope, serialise = false)
    val store = HostStore(handler, LateCompletionCounter())
    assertEquals(1L, valueOf(store.casEither(null)))

    val results = mutableListOf<Either<StoreFailure, Long>>()
    val a = launch { results += store.casEither(1L) }
    val b = launch { results += store.casEither(1L) }
    a.join()
    b.join()

    // Both wrote: three stores in total, and no conflict was ever reported.
    assertEquals(3, handler.stores)
    assertEquals(0, handler.conflicts)
    assertEquals(3L, assertNotNull(handler.entry(SESSION)).revision)
    assertEquals(1, results.count { it is Either.Right && it.value == 2L })
    val failure =
      assertIs<StoreFailure.Io>(results.mapNotNull { (it as? Either.Left)?.value }.single())
    assertEquals("pizco.revision_mismatch: expected 2, store returned 3", failure.message)
    assertEquals(StoreErrorKind.REVISION_MISMATCH, failure.toStoreError().kind)
  }

  @Test
  fun cancellingASuspendedLoadCancelsTheTokenAndThrowsCancellation() = runTest {
    val token = StoreToken()
    val handler = ScriptedStoreHandler(token = token, startOnly = true)
    val store = HostStore(handler, LateCompletionCounter())

    var caught: Throwable? = null
    val job = launch {
      try {
        store.loadEither()
      } catch (e: CancellationException) {
        caught = e
        throw e
      }
    }
    runCurrent()
    assertEquals(1, handler.loads)
    assertEquals(0, token.cancellations)

    job.cancelAndJoin()
    assertEquals(1, token.cancellations)
    assertIs<CancellationException>(caught)
  }

  @Test
  fun aRealSessionRunsOverTheHostStoreAndTheHandlerHoldsTheStateCoreHolds() = runTest {
    val handler = InMemoryStoreHandler(backgroundScope)
    val store = HostStore(handler, LateCompletionCounter())
    val config =
      SessionConfig(
        adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("hello back"))),
        tools = CoreToolRegistry.build {},
        instructions = "be nice",
        store = store,
      )
    val session = Session(SessionId(SESSION), config)

    val result = session.send("hi")
    assertIs<RunResult.Completed>(result)
    assertEquals("hello back", result.text)

    val snapshot = assertNotNull(session.snapshots.value)
    val entry = assertNotNull(handler.entry(SESSION))
    assertEquals(snapshot.revision, entry.revision)
    assertEquals(
      snapshot.state,
      PizcoJson.decodeFromString(SessionState.serializer(), entry.value),
    )
    assertTrue(snapshot.state.transcript.isNotEmpty())
  }
}
