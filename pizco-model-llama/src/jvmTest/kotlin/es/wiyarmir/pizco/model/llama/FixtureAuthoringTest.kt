package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.ActionId
import java.io.File
import kotlin.test.Ignore
import kotlin.test.Test
import kotlinx.coroutines.test.runTest

/**
 * Regenerates the committed fixtures from [FixtureScripts] and the real protocol.
 *
 * Ignored by default, like `pizco-model-http`'s authoring test: it writes into the source tree, and
 * a fixture is reviewed as a committed diff rather than silently rewritten by every build. Run it
 * deliberately after a deliberate change to the protocol, then read the diff.
 */
class FixtureAuthoringTest {

  @Test
  @Ignore
  fun regenerateFixtures() = runTest {
    val root = File(System.getProperty("fixtures.dir") ?: "fixtures")

    FixtureScripts.prepare.forEach { case ->
      write(
        root,
        "prepare",
        case.name,
        PrepareFixture.serializer(),
        PrepareFixture(
          name = case.name,
          description = case.description,
          input = PrepareInput(case.constrained, FixtureRequest.of(case.request)),
          expected = expected(LlamaProtocol.prepare(case.request, case.constrained)),
        ),
      )
    }

    val reopened = FixtureRequest.of(AskUserReopenScript.requestAfterReopen()).withoutDeadline()
    write(
      root,
      "prepare",
      ASK_USER_REOPEN,
      PrepareFixture.serializer(),
      PrepareFixture(
        name = ASK_USER_REOPEN,
        description =
          "Recorded from a real core Session: ASK_USER, reopen, send. The persisted question is " +
            "an actionless assistant message, so it renders as the canonical respond envelope.",
        input = PrepareInput(constrained = true, request = reopened),
        expected = expected(LlamaProtocol.prepare(reopened.toModelRequest(), constrained = true)),
      ),
    )

    FixtureScripts.decode.forEach { case ->
      val ids = case.input.actionIds.iterator()
      val result =
        LlamaProtocol.decode(
          output = case.input.output,
          request =
            FixtureRequest("decode fixture", tools = case.input.tools.map(::toolSpecNamed))
              .toModelRequest(),
          stoppedOnLength = case.input.stoppedOnLength,
          actionIds = { ActionId(ids.next()) },
        )
      write(
        root,
        "decode",
        case.name,
        DecodeFixture.serializer(),
        DecodeFixture(case.name, case.description, case.input, expected(result)),
      )
    }

    FixtureScripts.extract.forEach { case ->
      val extractor = LlamaProtocol.Extractor()
      val emissions = case.chunks.map { extractor.feed(it) }
      write(
        root,
        "extract",
        case.name,
        ExtractFixture.serializer(),
        ExtractFixture(
          name = case.name,
          description = case.description,
          input = ExtractInput(case.chunks),
          expected = ExtractExpected(emissions, extractor.finish()),
        ),
      )
    }
  }

  private fun <T> write(
    root: File,
    group: String,
    name: String,
    serializer: kotlinx.serialization.KSerializer<T>,
    value: T,
  ) {
    val dir = File(root, group).also { it.mkdirs() }
    File(dir, "$name.json").writeText(fixtureJson.encodeToString(serializer, value) + "\n")
  }

  companion object {
    const val ASK_USER_REOPEN: String = "ask-user-reopen-send"

    fun expected(prepared: PreparedRequest): PrepareExpected =
      PrepareExpected(
        messages = prepared.messages,
        grammar = prepared.grammar,
        maxOutputTokens = prepared.maxOutputTokens,
        remainingMillis = prepared.remaining?.inWholeMilliseconds,
        unenforced = prepared.unenforced,
      )

    fun expected(result: DecodeResult): DecodeExpected =
      when (result) {
        is DecodeResult.Response -> DecodeExpected(kind = "response", response = result.response)
        is DecodeResult.Invalid -> DecodeExpected(kind = "invalid", reason = result.reason)
        is DecodeResult.Truncated -> DecodeExpected(kind = "truncated", reason = result.reason)
      }
  }
}
