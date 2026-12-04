package es.wiyarmir.pizco.testing

import es.wiyarmir.pizco.ImageSource
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.ContextSelector
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.TailContextSelector
import es.wiyarmir.pizco.testing.Pictures.KEEP_ALL
import es.wiyarmir.pizco.testing.Pictures.ONE
import es.wiyarmir.pizco.testing.Pictures.ONE_SHA256
import es.wiyarmir.pizco.testing.Pictures.OTHER16
import es.wiyarmir.pizco.testing.Pictures.OTHER16_SHA256
import es.wiyarmir.pizco.testing.Pictures.SMALL
import es.wiyarmir.pizco.testing.Pictures.SMALL_SHA256
import es.wiyarmir.pizco.testing.Pictures.part
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/**
 * History under image failures (P-18, P-19): a failure never removes, rewrites or strips a message
 * or part, retention stays the configured cap, and host context selection recovers from a context
 * over the image limits.
 */
class ImageHistoryTest {
  private val id = SessionId("image-history")

  private fun session(
    adapter: ScriptedModelAdapter,
    store: CountingStore,
    source: ImageSource?,
    selector: ContextSelector = KEEP_ALL,
    cap: Int = 200,
  ) =
    Session(
      id,
      SessionConfig(
        adapter = adapter,
        tools = ToolRegistry.build {},
        instructions = "describe images",
        store = store,
        contextSelector = selector,
        budgets = Budgets(maxTurns = 4, maxToolCalls = 4),
        maxTranscriptMessages = cap,
        imageSource = source,
      ),
    )

  private suspend fun CountingStore.state(): SessionState = assertNotNull(durable(id)).value

  @Test
  fun anImageFailureKeepsHistoryUnderTheConfiguredRetention() = runTest {
    val i1 = part("i1", SMALL, SMALL_SHA256)
    val i2 = part("i2", OTHER16, OTHER16_SHA256)
    val i3 = part("i3", ONE, ONE_SHA256)
    val failingImage = listOf(UserPart.Text("t4"), i3)
    val failingText = listOf<UserPart>(UserPart.Text("t4"))

    /**
     * Runs the same five sends under a cap of 6. The fourth fails: with an image in its message and
     * [i2] gone from the source when [imageFailure], else text-only with a model failure.
     */
    suspend fun history(imageFailure: Boolean): Pair<SessionState, RunResult> {
      val source = KeyedImageSource(mapOf("i1" to SMALL, "i2" to OTHER16, "i3" to ONE))
      val fourth =
        if (imageFailure) ScriptedModelAdapter.text("unused")
        else ScriptedStep.Fail(ModelFailure("model_down", "model down"))
      val replies =
        listOf(
          ScriptedModelAdapter.text("a1"),
          ScriptedModelAdapter.text("a2"),
          ScriptedModelAdapter.text("a3"),
          fourth,
          ScriptedModelAdapter.text("a5"),
        )
      val adapter =
        ScriptedModelAdapter(
          if (imageFailure) replies - fourth else replies,
          capabilities = Pictures.capabilities(),
        )
      val store = CountingStore(InMemorySessionStore())
      val session = session(adapter, store, source, cap = 6)
      assertIs<RunResult.Completed>(session.send(listOf(UserPart.Text("t1"), i1)))
      assertIs<RunResult.Completed>(session.send("t2"))
      assertIs<RunResult.Completed>(session.send(listOf(UserPart.Text("t3"), i2)))
      val failed =
        if (imageFailure) {
          source.images.remove("i2")
          session.send(failingImage).also { source.images["i2"] = OTHER16 }
        } else {
          session.send(failingText)
        }
      assertIs<RunResult.Completed>(session.send("t5"))
      return store.state() to failed
    }

    val (withImage, imageResult) = history(imageFailure = true)
    val (textOnly, textResult) = history(imageFailure = false)

    assertEquals(
      FailureCodes.IMAGE_UNAVAILABLE,
      assertIs<RunResult.Failed>(imageResult).failure.code,
    )
    assertEquals(FailureCodes.MODEL_ERROR, assertIs<RunResult.Failed>(textResult).failure.code)
    // Same trimming: same size, same number dropped, every message other than the failing user
    // message equal at the same position.
    assertEquals(textOnly.transcript.size, withImage.transcript.size)
    assertTrue(withImage.transcript.size <= 6, "${withImage.transcript.size} messages")
    assertEquals(textOnly.droppedMessages, withImage.droppedMessages)
    assertTrue(withImage.droppedMessages > 0, "nothing trimmed")
    val failingAt = withImage.transcript.indexOf(Message.User(failingImage))
    assertTrue(failingAt >= 0, "failing message ${withImage.transcript}")
    assertEquals(Message.User(failingText), textOnly.transcript[failingAt])
    withImage.transcript.indices
      .filter { it != failingAt }
      .forEach { assertEquals(textOnly.transcript[it], withImage.transcript[it], "message $it") }
    // Every image part still in the window is present and unmodified.
    assertTrue(Message.User(listOf(UserPart.Text("t3"), i2)) in withImage.transcript)
    val remaining =
      withImage.transcript.filterIsInstance<Message.User>().flatMap {
        it.content.filterIsInstance<UserPart.Image>()
      }
    assertEquals(listOf(i2, i3), remaining)
  }

  @Test
  fun hostContextSelectionRecoversFromAnOverLimitContext() = runTest {
    val big = Pictures.pattern(5_242_880)
    val bigParts = (0 until 4).map { part("b$it", big, Pictures.MIB5_SHA256) }
    val one = part("one", ONE, ONE_SHA256)
    val source = KeyedImageSource((0 until 4).associate { "b$it" to big } + ("one" to ONE))
    val store = CountingStore(InMemorySessionStore())
    val first =
      ScriptedModelAdapter(
        listOf(ScriptedModelAdapter.text("four")),
        capabilities = Pictures.capabilities(),
      )
    val keepAll = session(first, store, source)
    assertIs<RunResult.Completed>(keepAll.send(bigParts))
    assertEquals(
      FailureCodes.IMAGE_LIMIT_EXCEEDED,
      assertIs<RunResult.Failed>(keepAll.send(listOf(UserPart.Text("and"), one))).failure.code,
    )
    assertEquals(1, first.requests.size)

    val adapter =
      ScriptedModelAdapter(
        listOf(ScriptedModelAdapter.text("recovered")),
        capabilities = Pictures.capabilities(),
      )
    val reopened = session(adapter, store, source, selector = TailContextSelector(maxMessages = 2))

    assertIs<RunResult.Completed>(reopened.send("next"))

    val request = adapter.requests.single()
    val selectedRefs =
      request.messages.filterIsInstance<Message.User>().flatMap { user ->
        user.content.filterIsInstance<UserPart.Image>().map { it.ref }
      }
    assertEquals(selectedRefs.toSet(), request.images.keys)
    assertEquals(setOf(one.ref), request.images.keys)
    assertTrue(selectedRefs.size <= 8)
    assertTrue(selectedRefs.sumOf { it.byteCount } <= 20_971_520)
    val stored = store.state().transcript
    assertEquals(Message.User(bigParts), stored.first())
    assertTrue(Message.User(listOf(UserPart.Text("and"), one)) in stored)
  }
}
