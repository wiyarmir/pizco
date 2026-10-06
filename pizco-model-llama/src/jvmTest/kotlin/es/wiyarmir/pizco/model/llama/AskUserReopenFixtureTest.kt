package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.Message
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.runTest

/**
 * The `ask-user-reopen-send` fixture is not hand-written: it records a `ModelRequest` a real core
 * `Session` produced after a question, a reopen and a send. This test re-drives that sequence and
 * asserts the committed fixture still matches, so the fixture cannot drift from what core actually
 * supplies.
 */
class AskUserReopenFixtureTest {

  @Test
  fun theCommittedFixtureIsTheRequestCoreProduces() = runTest {
    val request = AskUserReopenScript.requestAfterReopen()

    val file =
      File(
        File(System.getProperty("fixtures.dir") ?: "fixtures"),
        "prepare/${FixtureAuthoringTest.ASK_USER_REOPEN}.json",
      )
    val fixture = fixtureJson.decodeFromString(PrepareFixture.serializer(), file.readText())

    assertEquals(FixtureRequest.of(request).withoutDeadline(), fixture.input.request, file.path)
  }

  @Test
  fun corePersistsTheQuestionAsAnActionlessAssistantMessage() = runTest {
    val messages = AskUserReopenScript.requestAfterReopen().messages

    assertEquals(3, messages.size, messages.toString())
    assertEquals(Message.User("add apples"), messages[0])
    val question = assertIs<Message.Assistant>(messages[1])
    assertEquals("How many do you want?", question.text)
    assertEquals(
      emptyList(),
      question.actions,
      "the ASK_USER finish reason is not persisted: the history is ambiguous by construction",
    )
    assertEquals(Message.User("two"), messages[2])
  }

  @Test
  fun thatHistoryRendersAsRespondThenUser() = runTest {
    val prepared =
      LlamaProtocol.prepare(AskUserReopenScript.requestAfterReopen(), constrained = true)

    assertEquals(
      listOf("system", "user", "assistant", "user"),
      prepared.messages.map { it.role },
    )
    assertEquals(
      """{"action":"respond","text":"How many do you want?"}""",
      prepared.messages[2].content,
    )
  }
}
