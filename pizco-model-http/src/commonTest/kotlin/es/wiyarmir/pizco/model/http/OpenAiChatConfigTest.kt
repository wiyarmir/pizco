package es.wiyarmir.pizco.model.http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class OpenAiChatConfigTest {

  @Test
  fun defaultsAreApplied() {
    val config = OpenAiChatConfig(baseUrl = "http://localhost:8080/v1", model = "gpt-test")
    assertEquals("ask_user", config.askUserToolName)
    assertEquals(1_048_576, config.maxEventBytes)
    assertEquals(262_144, config.maxToolArgumentBytes)
    assertEquals(null, config.apiKey)
  }

  @Test
  fun blankBaseUrlRejected() {
    assertFailsWith<IllegalArgumentException> { OpenAiChatConfig(baseUrl = "  ", model = "m") }
  }

  @Test
  fun blankModelRejected() {
    assertFailsWith<IllegalArgumentException> {
      OpenAiChatConfig(baseUrl = "http://x/v1", model = "")
    }
  }

  @Test
  fun badAskUserToolNamesRejected() {
    for (name in listOf("", "ask user", "ask.user", "a".repeat(65), "ask/user")) {
      assertFailsWith<IllegalArgumentException>(message = "accepted '$name'") {
        OpenAiChatConfig(baseUrl = "http://x/v1", model = "m", askUserToolName = name)
      }
    }
  }

  @Test
  fun goodAskUserToolNamesAccepted() {
    for (name in listOf("ask_user", "ask-user", "AskUser42", "a".repeat(64))) {
      assertEquals(
        name,
        OpenAiChatConfig(baseUrl = "http://x/v1", model = "m", askUserToolName = name)
          .askUserToolName,
      )
    }
  }

  @Test
  fun nonPositiveByteLimitsRejected() {
    assertFailsWith<IllegalArgumentException> {
      OpenAiChatConfig(baseUrl = "http://x/v1", model = "m", maxEventBytes = 0)
    }
    assertFailsWith<IllegalArgumentException> {
      OpenAiChatConfig(baseUrl = "http://x/v1", model = "m", maxToolArgumentBytes = -1)
    }
  }
}
