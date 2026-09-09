package es.wiyarmir.pizco.runtime

import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelIdentity
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

class SessionConfigTest {

  private object StubAdapter : ModelAdapter {
    override val identity: ModelIdentity = ModelIdentity("stub")
    override val capabilities: ModelCapabilities =
      ModelCapabilities(structuredActions = true, streaming = false)

    override fun generate(request: ModelRequest): Flow<ModelEvent> = emptyFlow()
  }

  private fun config(maxTranscriptMessages: Int): SessionConfig =
    SessionConfig(
      adapter = StubAdapter,
      tools = ToolRegistry.build {},
      instructions = "be helpful",
      maxTranscriptMessages = maxTranscriptMessages,
    )

  @Test
  fun maxTranscriptMessagesDefaultsToTwoHundred() {
    assertEquals(
      200,
      SessionConfig(adapter = StubAdapter, tools = ToolRegistry.build {}, instructions = "hi")
        .maxTranscriptMessages,
    )
  }

  @Test
  fun maxTranscriptMessagesBelowFourIsRejected() {
    val failure = assertFailsWith<IllegalArgumentException> { config(3) }
    assertEquals("maxTranscriptMessages must be at least 4", failure.message)
    config(4)
  }
}
