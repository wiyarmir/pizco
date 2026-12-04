package es.wiyarmir.pizco.example.store

import arrow.core.Either
import arrow.core.raise.either
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.example.testing.StoredSessions
import es.wiyarmir.pizco.session.SESSION_FORMAT_VERSION
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

class FileSessionStoreTest {
  private val dir: File =
    File.createTempFile("pizco-store", "").let {
      it.delete()
      it.mkdirs()
      it
    }
  private val id = SessionId("session-1")

  @AfterTest
  fun cleanUp() {
    dir.deleteRecursively()
  }

  private fun state(text: String): SessionState =
    SessionState(
      sessionId = id,
      modelId = "scripted",
      transcript = listOf(Message.User(text)),
    )

  // One place knows the store's file layout: the shared helper the instrumented fixtures read
  // persisted state through.
  private fun sessionFile(): File = StoredSessions.file(dir, id.value)

  private fun temporaryFile(): File = File(sessionFile().parentFile, "${sessionFile().name}.tmp")

  @Test
  fun createIfAbsentReturnsRevisionOneAndWritesTheFile() = runTest {
    val store = FileSessionStore(dir, UnconfinedTestDispatcher(testScheduler))

    val revision = either { store.compareAndSet(id, null, state("hello")) }

    assertEquals(Either.Right(1L), revision)
    assertTrue(sessionFile().isFile)
    assertFalse(temporaryFile().exists())
  }

  @Test
  fun compareAndSetAdvancesTheRevisionAndLoadReturnsTheNewState() = runTest {
    val store = FileSessionStore(dir, UnconfinedTestDispatcher(testScheduler))

    val outcome = either {
      store.compareAndSet(id, null, state("first"))
      val second = store.compareAndSet(id, 1L, state("second"))
      second to store.load(id)
    }

    val (revision, loaded) =
      assertIs<Either.Right<Pair<Long, Versioned<SessionState>?>>>(outcome).value
    assertEquals(2L, revision)
    assertEquals(2L, loaded?.revision)
    assertEquals(state("second"), loaded?.value)
    assertFalse(temporaryFile().exists())
  }

  @Test
  fun loadOfAMissingSessionIsNull() = runTest {
    val store = FileSessionStore(dir, UnconfinedTestDispatcher(testScheduler))

    assertEquals(
      Either.Right(null),
      either<StoreFailure, Versioned<SessionState>?> { store.load(id) },
    )
  }

  @Test
  fun staleExpectedRevisionConflictsWithTheCurrentVersionedState() = runTest {
    val store = FileSessionStore(dir, UnconfinedTestDispatcher(testScheduler))

    val outcome = either {
      store.compareAndSet(id, null, state("first"))
      store.compareAndSet(id, 1L, state("second"))
      store.compareAndSet(id, 1L, state("stale"))
    }

    val failure = assertIs<Either.Left<StoreFailure>>(outcome).value
    val conflict = assertIs<StoreFailure.Conflict>(failure)
    assertEquals(2L, conflict.current?.revision)
    assertEquals(state("second"), conflict.current?.value)
  }

  @Test
  fun createWhenPresentConflicts() = runTest {
    val store = FileSessionStore(dir, UnconfinedTestDispatcher(testScheduler))

    val outcome = either {
      store.compareAndSet(id, null, state("first"))
      store.compareAndSet(id, null, state("again"))
    }

    val conflict =
      assertIs<StoreFailure.Conflict>(assertIs<Either.Left<StoreFailure>>(outcome).value)
    assertEquals(1L, conflict.current?.revision)
  }

  @Test
  fun compareAndSetOnAMissingSessionConflictsWithNoCurrentState() = runTest {
    val store = FileSessionStore(dir, UnconfinedTestDispatcher(testScheduler))

    val outcome = either { store.compareAndSet(id, 1L, state("first")) }

    val conflict =
      assertIs<StoreFailure.Conflict>(assertIs<Either.Left<StoreFailure>>(outcome).value)
    assertNull(conflict.current)
  }

  @Test
  fun aStateWrittenWithAnotherFormatVersionIsIncompatible() = runTest {
    val store = FileSessionStore(dir, UnconfinedTestDispatcher(testScheduler))
    val stateElement =
      PizcoJson.encodeToJsonElement(SessionState.serializer(), state("first")).jsonObject
    val envelope = buildJsonObject {
      put("revision", JsonPrimitive(1))
      put(
        "state",
        JsonObject(stateElement.toMutableMap().apply { put("formatVersion", JsonPrimitive(99)) }),
      )
    }
    sessionFile().parentFile.mkdirs()
    sessionFile().writeText(PizcoJson.encodeToString(JsonObject.serializer(), envelope))

    val outcome = either { store.load(id) }

    assertEquals(
      Either.Left(StoreFailure.IncompatibleFormat(99, SESSION_FORMAT_VERSION)),
      outcome,
    )
  }

  // A format-1 file as a v0.1.x build wrote it: no formatVersion key, the user message as `text`.
  private fun v1File(formatVersionField: String = ""): String =
    """{"revision":7,"state":{$formatVersionField"sessionId":"session-1","modelId":"scripted",""" +
      """"transcript":[{"type":"user","text":"add apples"}]}}"""

  private fun seed(text: String) {
    sessionFile().parentFile.mkdirs()
    sessionFile().writeText(text)
  }

  @Test
  fun v1RecordWithoutVersionLoadsMigrated() = runTest {
    val store = FileSessionStore(dir, UnconfinedTestDispatcher(testScheduler))
    val stored = v1File()
    seed(stored)

    val loaded = assertIs<Either.Right<Versioned<SessionState>?>>(either { store.load(id) }).value

    assertEquals(7L, loaded?.revision)
    assertEquals(SESSION_FORMAT_VERSION, loaded?.value?.formatVersion)
    assertEquals(listOf<Message>(Message.User("add apples")), loaded?.value?.transcript)
    assertEquals(stored, sessionFile().readText())
  }

  @Test
  fun v1RecordWithVersionOneLoadsMigrated() = runTest {
    val store = FileSessionStore(dir, UnconfinedTestDispatcher(testScheduler))
    val stored = v1File(formatVersionField = "\"formatVersion\":1,")
    seed(stored)

    val loaded = assertIs<Either.Right<Versioned<SessionState>?>>(either { store.load(id) }).value

    assertEquals(7L, loaded?.revision)
    assertEquals(SESSION_FORMAT_VERSION, loaded?.value?.formatVersion)
    assertEquals(listOf<Message>(Message.User("add apples")), loaded?.value?.transcript)
    assertEquals(stored, sessionFile().readText())
  }

  @Test
  fun v2WriteIsExplicitAndLoadDoesNotRewrite() = runTest {
    val store = FileSessionStore(dir, UnconfinedTestDispatcher(testScheduler))
    seed(v1File())

    val outcome = either {
      val loaded = checkNotNull(store.load(id))
      val next = store.compareAndSet(id, loaded.revision, loaded.value)
      val written = sessionFile().readText()
      val reloaded = store.load(id)
      Triple(next, written, reloaded)
    }

    val (next, written, reloaded) =
      assertIs<Either.Right<Triple<Long, String, Versioned<SessionState>?>>>(outcome).value
    assertEquals(8L, next)
    assertTrue(written.contains("\"formatVersion\":2"), written)
    assertEquals(written, sessionFile().readText())
    assertEquals(8L, reloaded?.revision)
    assertEquals(listOf<Message>(Message.User("add apples")), reloaded?.value?.transcript)
  }

  @Test
  fun anUnreadableFileIsIo() = runTest {
    val store = FileSessionStore(dir, UnconfinedTestDispatcher(testScheduler))
    sessionFile().parentFile.mkdirs()
    sessionFile().writeText("{ this is not session state")

    val outcome = either { store.load(id) }

    val failure = assertIs<StoreFailure.Io>(assertIs<Either.Left<StoreFailure>>(outcome).value)
    assertEquals("corrupt session state", failure.message)
  }

  @Test
  fun twoConcurrentCompareAndSetsAtTheSameRevisionLeaveOneWinnerAndOneConflict() = runTest {
    val store = FileSessionStore(dir, StandardTestDispatcher(testScheduler))
    val seeded = either { store.compareAndSet(id, null, state("first")) }
    assertEquals(Either.Right(1L), seeded)

    val outcomes = mutableListOf<Either<StoreFailure, Long>>()
    launch { outcomes += either { store.compareAndSet(id, 1L, state("a")) } }
    launch { outcomes += either { store.compareAndSet(id, 1L, state("b")) } }
    advanceUntilIdle()

    assertEquals(2, outcomes.size)
    assertEquals(listOf(Either.Right(2L)), outcomes.filterIsInstance<Either.Right<Long>>())
    val conflict =
      assertIs<StoreFailure.Conflict>(
        outcomes.filterIsInstance<Either.Left<StoreFailure>>().single().value
      )
    assertEquals(2L, conflict.current?.revision)
    assertFalse(temporaryFile().exists())
  }

  @Test
  fun aRenameThatCannotSucceedIsIoAndLeavesNoTemporaryFile() = runTest {
    val store = FileSessionStore(dir, UnconfinedTestDispatcher(testScheduler))
    // A non-empty directory where the session file belongs: File.renameTo cannot replace it, and
    // reports that by returning false rather than by throwing. read() ignores it too, because it
    // is not a regular file, so compareAndSet gets as far as the write.
    sessionFile().mkdirs()
    sessionFile().resolve("occupied").writeText("in the way")

    val outcome = either { store.compareAndSet(id, null, state("first")) }

    val failure = assertIs<StoreFailure.Io>(assertIs<Either.Left<StoreFailure>>(outcome).value)
    assertTrue(failure.message.startsWith("could not write"), failure.message)
    assertFalse(temporaryFile().exists())
  }
}
