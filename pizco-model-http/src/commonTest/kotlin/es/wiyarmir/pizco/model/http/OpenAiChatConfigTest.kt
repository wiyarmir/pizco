package es.wiyarmir.pizco.model.http

import es.wiyarmir.pizco.model.ImageInput
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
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

  @Test
  fun imageInputDefaultsToNullAndReachesCapabilities() {
    val client = HttpClient(MockEngine { respond("") })
    val plain = OpenAiChatConfig(baseUrl = "http://x/v1", model = "m")
    assertEquals(null, plain.imageInput)
    assertEquals(null, OpenAiChatAdapter(client, plain).capabilities.imageInput)

    val declared =
      ImageInput(
        mediaTypes = setOf("image/png"),
        maxImagesPerRequest = 2,
        maxBytesPerImage = 1_000_000,
        maxBytesPerRequest = 2_000_000,
      )
    val config = plain.copy(imageInput = declared)
    assertEquals(declared, OpenAiChatAdapter(client, config).capabilities.imageInput)
  }
}
