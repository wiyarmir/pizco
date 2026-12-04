package es.wiyarmir.pizco.testing

import arrow.core.raise.context.raise
import es.wiyarmir.pizco.ImageLimits
import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.ImageSource
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.budget.BudgetLimit
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.model.ImageInput
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.ContextSelector
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.RunOutcome
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStateCodec
import es.wiyarmir.pizco.session.TailContextSelector
import es.wiyarmir.pizco.testing.Pictures.B1001
import es.wiyarmir.pizco.testing.Pictures.B1001_SHA256
import es.wiyarmir.pizco.testing.Pictures.B800
import es.wiyarmir.pizco.testing.Pictures.B800_SHA256
import es.wiyarmir.pizco.testing.Pictures.KEEP_ALL
import es.wiyarmir.pizco.testing.Pictures.ONE
import es.wiyarmir.pizco.testing.Pictures.ONE_SHA256
import es.wiyarmir.pizco.testing.Pictures.OTHER16
import es.wiyarmir.pizco.testing.Pictures.OTHER16_SHA256
import es.wiyarmir.pizco.testing.Pictures.SMALL
import es.wiyarmir.pizco.testing.Pictures.SMALL_SHA256
import es.wiyarmir.pizco.testing.Pictures.part
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

/**
 * Request-build image resolution (P-9, P-11, P-18): before every inference, the first and every
 * repair, the selected context's images are revalidated under the current effective limits, counted
 * per occurrence against the per-request limits, and read once per distinct ref into the transient
 * `ModelRequest.images`. A failure ends the run before that inference and keeps history intact.
 */
class ImageRequestBuildTest {
  private val id = SessionId("image-build")

  private fun adapter(
    vararg steps: ScriptedStep,
    imageInput: ImageInput? = Pictures.CORE_DEFAULT_INPUT,
  ) = ScriptedModelAdapter(steps.toList(), capabilities = Pictures.capabilities(imageInput))

  private fun replies(n: Int, imageInput: ImageInput? = Pictures.CORE_DEFAULT_INPUT) =
    adapter(*Array(n) { ScriptedModelAdapter.text("seen $it") }, imageInput = imageInput)

  private fun session(
    adapter: ScriptedModelAdapter,
    store: CountingStore,
    source: ImageSource?,
    selector: ContextSelector = KEEP_ALL,
    limits: ImageLimits = ImageLimits(),
    tools: ToolRegistry = ToolRegistry.build {},
    budgets: Budgets = Budgets(maxTurns = 4, maxToolCalls = 4),
    timeSource: kotlin.time.TimeSource = kotlin.time.TimeSource.Monotonic,
  ) =
    Session(
      id,
      SessionConfig(
        adapter = adapter,
        tools = tools,
        instructions = "describe images",
        store = store,
        contextSelector = selector,
        budgets = budgets,
        imageSource = source,
        imageLimits = limits,
        timeSource = timeSource,
      ),
    )

  private fun store() = CountingStore(InMemorySessionStore())

  private suspend fun CountingStore.state(): SessionState = assertNotNull(durable(id)).value

  private fun assertFailed(code: String, result: RunResult): RunResult.Failed {
    val failed = assertIs<RunResult.Failed>(result, "expected $code")
    assertEquals(code, failed.failure.code, failed.failure.message)
    return failed
  }

  /** The run that just failed with [code] is archived like any failed run. */
  private suspend fun assertArchivedFailure(store: CountingStore, code: String) {
    val state = store.state()
    assertNull(state.activeRun)
    assertEquals(RunOutcome.FAILED, state.lastRun?.outcome)
    assertEquals(code, state.lastRun?.failureCode)
  }

  private fun imagesOf(state: SessionState): List<ImageRef> =
    state.transcript.filterIsInstance<Message.User>().flatMap { user ->
      user.content.filterIsInstance<UserPart.Image>().map { it.ref }
    }

  @Test
  fun bytesReachTheRequestInPartOrder() = runTest {
    val r1 = part("r1", SMALL, SMALL_SHA256)
    val r2 = part("r2", OTHER16, OTHER16_SHA256)
    val source = KeyedImageSource(mapOf("r1" to SMALL, "r2" to OTHER16))
    val adapter = replies(1)
    val store = store()
    val parts = listOf(UserPart.Text("a"), r1, UserPart.Text("b"), r2)

    assertIs<RunResult.Completed>(session(adapter, store, source).send(parts))

    val request = adapter.requests.single()
    assertEquals(Message.User(parts), request.messages.last())
    assertEquals(listOf(r1.ref, r2.ref), request.images.keys.toList())
    assertContentEquals(SMALL, request.images.getValue(r1.ref))
    assertContentEquals(OTHER16, request.images.getValue(r2.ref))
    val json = SessionStateCodec.encodeToString(store.state())
    assertFalse(Base64.encode(SMALL) in json, "r1 payload persisted")
    assertFalse(Base64.encode(OTHER16) in json, "r2 payload persisted")
    assertEquals(2, source.reads("r1"))
    assertEquals(2, source.reads("r2"))
  }

  @Test
  fun aRepeatedImageCountsEveryOccurrence() = runTest {
    val bytes = Pictures.pattern(4_194_304)
    val r1 = part("r1", bytes, Pictures.MIB4_SHA256)
    val source = KeyedImageSource(mapOf("r1" to bytes))
    val adapter = replies(6)
    val store = store()
    val session = session(adapter, store, source)

    for (k in 1..5) {
      assertIs<RunResult.Completed>(session.send(listOf(UserPart.Text("send $k"), r1)))
      assertEquals(k, adapter.requests.size)
      assertEquals(2 * k, source.reads("r1"))
      assertEquals(setOf(r1.ref), adapter.requests.last().images.keys)
    }

    val failed =
      assertFailed(
        FailureCodes.IMAGE_LIMIT_EXCEEDED,
        session.send(listOf(UserPart.Text("send 6"), r1)),
      )
    assertTrue("25165824" in failed.failure.message, failed.failure.message)
    assertEquals(11, source.reads("r1"))
    assertEquals(11, source.opens("r1"))
    assertEquals(5, adapter.requests.size)
    assertArchivedFailure(store, FailureCodes.IMAGE_LIMIT_EXCEEDED)
    assertEquals(List(6) { r1.ref }, imagesOf(store.state()))
  }

  @Test
  fun requestCountBoundaryEightVersusNine() = runTest {
    val source = KeyedImageSource((0 until 9).associate { "o$it" to ONE })
    val adapter = replies(3)
    val store = store()
    val session = session(adapter, store, source)
    fun ones(range: IntRange) = range.map { part("o$it", ONE, ONE_SHA256) }

    assertIs<RunResult.Completed>(session.send(ones(0..3)))
    assertIs<RunResult.Completed>(session.send(ones(4..7)))
    assertEquals(8, adapter.requests[1].images.size)

    assertFailed(FailureCodes.IMAGE_LIMIT_EXCEEDED, session.send(ones(8..8)))
    assertEquals(2, adapter.requests.size)
    assertEquals(1, source.reads("o8"))
  }

  @Test
  fun requestByteBoundaryExact() = runTest {
    val big = Pictures.pattern(5_242_880)
    val source = KeyedImageSource((0 until 4).associate { "b$it" to big } + ("one" to ONE))
    val adapter = replies(2)
    val store = store()
    val session = session(adapter, store, source)

    assertIs<RunResult.Completed>(
      session.send((0 until 4).map { part("b$it", big, Pictures.MIB5_SHA256) })
    )
    assertEquals(4, adapter.requests.single().images.size)

    val failed =
      assertFailed(
        FailureCodes.IMAGE_LIMIT_EXCEEDED,
        session.send(listOf(part("one", ONE, ONE_SHA256))),
      )
    assertTrue("20971521" in failed.failure.message, failed.failure.message)
    assertEquals(1, adapter.requests.size)
  }

  @Test
  fun anImageOutsideTheSelectedContextIsNeitherReadNorRequired() = runTest {
    val old = part("old", SMALL, SMALL_SHA256)
    val source = KeyedImageSource(mapOf("old" to SMALL))
    val adapter = replies(2)
    val store = store()
    val session = session(adapter, store, source, selector = TailContextSelector(maxMessages = 2))
    assertIs<RunResult.Completed>(session.send(listOf(UserPart.Text("look"), old)))
    val opensBefore = source.opens("old")
    source.images.remove("old")

    assertIs<RunResult.Completed>(session.send("next"))

    assertEquals(opensBefore, source.opens("old"))
    assertTrue(adapter.requests.last().images.isEmpty())
    assertEquals(listOf(old.ref), imagesOf(store.state()))
  }

  private suspend fun repairScenario(change: (KeyedImageSource) -> Unit, code: String) {
    val r1 = part("r1", SMALL, SMALL_SHA256)
    val source = KeyedImageSource(mapOf("r1" to SMALL))
    val adapter =
      adapter(
        ScriptedStep.Dynamic {
          change(source)
          ScriptedStep.Malformed()
        },
        ScriptedModelAdapter.text("unused"),
      )
    val store = store()
    val parts = listOf(UserPart.Text("look"), r1)

    assertFailed(code, session(adapter, store, source).send(parts))

    assertEquals(1, adapter.requests.size)
    assertArchivedFailure(store, code)
    val state = store.state()
    assertTrue(state.completedActions.isEmpty())
    assertEquals(listOf<Message>(Message.User(parts)), state.transcript)
  }

  @Test
  fun resolvedAgainBeforeEveryRepair() = runTest {
    repairScenario({ it.images["r1"] = OTHER16 }, FailureCodes.IMAGE_DIGEST_MISMATCH)
    repairScenario({ it.images.remove("r1") }, FailureCodes.IMAGE_UNAVAILABLE)
  }

  @Test
  fun revalidatedBetweenToolRounds() = runTest {
    val r1 = part("r1", SMALL, SMALL_SHA256)
    val source = KeyedImageSource(mapOf("r1" to SMALL))
    val tool = echoTool()
    val adapter =
      adapter(
        ScriptedStep.Dynamic {
          source.images.remove("r1")
          ScriptedModelAdapter.call("echo", echoArgs("x"), id = "e1")
        },
        ScriptedModelAdapter.text("unused"),
      )
    val store = store()
    val session = session(adapter, store, source, tools = ToolRegistry.build { add(tool) })

    assertFailed(
      FailureCodes.IMAGE_UNAVAILABLE,
      session.send(listOf(UserPart.Text("look"), r1)),
    )

    assertEquals(1, tool.invocationCount)
    assertEquals(1, adapter.requests.size)
    assertArchivedFailure(store, FailureCodes.IMAGE_UNAVAILABLE)
    val action = store.state().completedActions.single()
    assertEquals("e1", action.actionId.value)
    assertIs<ActionStatus.Completed>(action.status)
    assertIs<Message.ToolResult>(store.state().transcript.last())
  }

  @Test
  fun aStartedWriteKeepsItsRecoveryObligation() = runTest {
    val r1 = part("r1", SMALL, SMALL_SHA256)
    val source = KeyedImageSource(mapOf("r1" to SMALL))
    val tool = echoTool(kind = ToolKind.WRITE) { _, _ -> raise(ToolFailure.Uncertain("timeout")) }
    val adapter =
      adapter(
        ScriptedModelAdapter.call("echo", echoArgs("w"), id = "w1"),
        ScriptedModelAdapter.text("unused"),
      )
    val store = store()
    val session = session(adapter, store, source, tools = ToolRegistry.build { add(tool) })

    val recovery =
      assertIs<RunResult.RecoveryRequired>(session.send(listOf(UserPart.Text("look"), r1)))
    assertIs<ActionStatus.Uncertain>(recovery.action.status)
    assertEquals(RunPhase.RECOVERY_REQUIRED, store.state().activeRun?.phase)
    assertEquals(1, tool.invocationCount)
    source.images.remove("r1")

    assertFailed(
      FailureCodes.IMAGE_UNAVAILABLE,
      session.recover(recovery.action.key, RecoveryResolution.DidNotHappen("nothing written")),
    )

    assertEquals(1, adapter.requests.size)
    assertEquals(1, tool.invocationCount)
    assertArchivedFailure(store, FailureCodes.IMAGE_UNAVAILABLE)
    val action = store.state().completedActions.single()
    assertEquals(recovery.action.key, action.key)
    assertFalse(action.committed)
    val status = assertIs<ActionStatus.Completed>(action.status)
    assertIs<es.wiyarmir.pizco.ToolOutcome.Failure>(status.outcome)
  }

  /** Persists one completed image message through a default image-capable session. */
  private suspend fun restored(
    vararg images: Pair<UserPart.Image, ByteArray>
  ): Pair<CountingStore, KeyedImageSource> {
    val source = KeyedImageSource(images.associate { (p, b) -> p.ref.id to b })
    val store = store()
    val parts = listOf(UserPart.Text("earlier")) + images.map { it.first }
    assertIs<RunResult.Completed>(session(replies(1), store, source).send(parts))
    return store to source
  }

  @Test
  fun unsupportedFromRestoredHistoryMakesZeroInferenceCalls() = runTest {
    val r1 = part("r1", SMALL, SMALL_SHA256)
    val (store, source) = restored(r1 to SMALL)
    val adapter = replies(1, imageInput = null)

    assertFailed(
      FailureCodes.UNSUPPORTED_INPUT,
      session(adapter, store, source).send("next"),
    )

    assertEquals(0, adapter.requests.size)
    assertEquals(2, source.opens("r1"))
    assertArchivedFailure(store, FailureCodes.UNSUPPORTED_INPUT)
    assertEquals(listOf(r1.ref), imagesOf(store.state()))
    assertEquals(Message.User("next"), store.state().transcript.last())
  }

  @Test
  fun digestMismatchAfterRestore() = runTest {
    val r1 = part("r1", SMALL, SMALL_SHA256)
    val (store, source) = restored(r1 to SMALL)
    val transcriptBefore = store.state().transcript
    source.images["r1"] = OTHER16
    val adapter = replies(1)

    assertFailed(
      FailureCodes.IMAGE_DIGEST_MISMATCH,
      session(adapter, store, source).send("next"),
    )

    assertEquals(0, adapter.requests.size)
    assertEquals(transcriptBefore + Message.User("next"), store.state().transcript)
  }

  @Test
  fun loweredLimitsAfterRestore() = runTest {
    val bytes = Pictures.pattern(2_097_152)
    suspend fun reopenWith(limits: ImageLimits, code: String) {
      val images = (0 until 4).map { part("m$it", bytes, Pictures.MIB2_SHA256) to bytes }
      val (store, source) = restored(*images.toTypedArray())
      val opensBefore = source.opens.toMap()
      val adapter = replies(1)

      assertFailed(code, session(adapter, store, source, limits = limits).send("next"))

      assertEquals(0, adapter.requests.size)
      assertEquals(opensBefore, source.opens.toMap())
      assertEquals(images.map { it.first.ref }, imagesOf(store.state()))
    }

    reopenWith(ImageLimits(maxImagesPerMessage = 2), FailureCodes.IMAGE_LIMIT_EXCEEDED)
    reopenWith(ImageLimits(mediaTypes = setOf("image/jpeg")), FailureCodes.UNSUPPORTED_INPUT)
    reopenWith(ImageLimits(maxBytesPerImage = 1_048_576), FailureCodes.IMAGE_LIMIT_EXCEEDED)
  }

  @Test
  fun adapterLimitsIntersect() = runTest {
    val input = ImageInput(setOf("image/png"), 2, 1_000, 1_500)
    val source =
      KeyedImageSource(
        mapOf("one" to ONE, "b800" to B800, "b1001" to B1001) +
          (0 until 3).associate { "p$it" to ONE }
      )

    // Send time: media type, then the adapter's per-image ceiling; neither opens the source.
    val sendStore = store()
    val sendAdapter = replies(0, imageInput = input)
    val sendSession = session(sendAdapter, sendStore, source)
    assertFailed(
      FailureCodes.UNSUPPORTED_INPUT,
      sendSession.send(listOf(part("one", ONE, ONE_SHA256, mediaType = "image/jpeg"))),
    )
    assertFailed(
      FailureCodes.IMAGE_LIMIT_EXCEEDED,
      sendSession.send(listOf(part("b1001", B1001, B1001_SHA256))),
    )
    assertEquals(0, sendAdapter.requests.size)
    assertEquals(0, sendStore.loadCount)
    assertEquals(0, source.opens("one") + source.opens("b1001"))

    // Build time: the third png across messages exceeds the adapter's two per request.
    val countAdapter = replies(3, imageInput = input)
    val countSession = session(countAdapter, store(), source)
    for (n in 0 until 2) {
      assertIs<RunResult.Completed>(countSession.send(listOf(part("p$n", ONE, ONE_SHA256))))
    }
    assertFailed(
      FailureCodes.IMAGE_LIMIT_EXCEEDED,
      countSession.send(listOf(part("p2", ONE, ONE_SHA256))),
    )
    assertEquals(2, countAdapter.requests.size)

    // Build time: two 800-byte pngs across messages exceed the adapter's 1 500 bytes per request.
    val bytesAdapter = replies(2, imageInput = input)
    val bytesSession = session(bytesAdapter, store(), source)
    assertIs<RunResult.Completed>(bytesSession.send(listOf(part("b800", B800, B800_SHA256))))
    val failed =
      assertFailed(
        FailureCodes.IMAGE_LIMIT_EXCEEDED,
        bytesSession.send(listOf(part("b800", B800, B800_SHA256))),
      )
    assertTrue("1600" in failed.failure.message, failed.failure.message)
    assertEquals(1, bytesAdapter.requests.size)

    // A restored 1 001-byte png fails under this adapter at build, without a read.
    val big = part("b1001", B1001, B1001_SHA256)
    val (restoredStore, restoredSource) = restored(big to B1001)
    val opensBefore = restoredSource.opens("b1001")
    val restoredAdapter = replies(1, imageInput = input)
    assertFailed(
      FailureCodes.IMAGE_LIMIT_EXCEEDED,
      session(restoredAdapter, restoredStore, restoredSource).send("next"),
    )
    assertEquals(0, restoredAdapter.requests.size)
    assertEquals(opensBefore, restoredSource.opens("b1001"))
  }

  @Test
  fun aStalledReadAtBuildEndsAtTheWallDeadline() = runTest {
    val r1 = part("r1", SMALL, SMALL_SHA256)
    // The send-time read completes; the request-build reader stalls until cancelled.
    val source = KeyedImageSource(mapOf("r1" to SMALL), stallFromOpen = 2)
    val adapter = replies(1)
    val store = store()
    val session =
      session(
        adapter,
        store,
        source,
        budgets = Budgets(wallDeadline = 5.seconds),
        timeSource = testScheduler.timeSource,
      )

    val exhausted = assertIs<RunResult.Exhausted>(session.send(listOf(UserPart.Text("look"), r1)))

    assertEquals(BudgetLimit.WALL_DEADLINE, exhausted.limit)
    assertEquals(0, adapter.requests.size)
    assertEquals(2, source.opens("r1"))
    assertEquals(2, source.closes)
    val state = store.state()
    assertNull(state.activeRun)
    assertEquals(RunOutcome.EXHAUSTED, state.lastRun?.outcome)
  }
}
