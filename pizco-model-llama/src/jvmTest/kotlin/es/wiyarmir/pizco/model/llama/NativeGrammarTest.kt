package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Assume.assumeTrue

/**
 * Every grammar this module emits, through llama.cpp's own GBNF parser and sampler.
 *
 * `GrammarTest` in `commonTest` checks the text this module produces; this checks that llama.cpp
 * agrees. The model is loaded *vocab-only*: parsing a grammar and walking its stacks needs a
 * vocabulary, not weights and not a context, so the suite costs a fraction of a second.
 *
 * Model-gated: set `PIZCO_LLAMA_MODEL` to the pinned GGUF. Unset, every test here is reported as
 * skipped with the reason printed, never as passed.
 */
class NativeGrammarTest {

  private val addItem =
    ToolSpec(
      name = "add_item",
      version = 1,
      description = "add an item",
      inputSchema =
        Schema.Obj(
          properties = mapOf("name" to Schema.Str(), "quantity" to Schema.Int()),
          required = setOf("name"),
        ),
    )

  @Test
  fun everyCommittedGrammarParsesThroughLlamaCpp() = withVocab { engine ->
    val grammars = committedGrammars()
    assumeTrue("no prepare fixture carries a grammar", grammars.isNotEmpty())
    grammars.forEach { (file, grammar) ->
      // A grammar the parser rejects reports PL_E_GRAMMAR; anything else means it parsed.
      val verdict = accepts(engine, grammar, """{"action":"respond","text":"hi"}""")
      assertEquals(PlCodes.OK, verdict, "$file did not parse or did not accept a respond envelope")
    }
  }

  @Test
  fun theGrammarAcceptsEveryEnvelopeItMustAccept() = withVocab { engine ->
    val grammar = GrammarBuilder.build(listOf(addItem)).text
    listOf(
        """{"action":"respond","text":"hello"}""",
        """{"action":"respond","text":"a \"quoted\" word and a \n newline"}""",
        """{"action":"ask_user","question":"which shop?"}""",
        """{"action":"call","tool":"add_item","arguments":{"name":"milk"}}""",
        """{"action":"call","tool":"add_item","arguments":{"name":"milk","quantity":2}}""",
        """{ "action" : "respond" , "text" : "spaced out" }""",
      )
      .forEach { candidate ->
        assertEquals(PlCodes.OK, accepts(engine, grammar, candidate), "rejected: $candidate")
      }
  }

  @Test
  fun theGrammarRejectsEveryEnvelopeItMustReject() = withVocab { engine ->
    val grammar = GrammarBuilder.build(listOf(addItem)).text
    mapOf(
        "a tool outside the request's list" to
          """{"action":"call","tool":"ghost","arguments":{"name":"milk"}}""",
        "a missing required key" to """{"action":"call","tool":"add_item","arguments":{}}""",
        "an extra key" to """{"action":"respond","text":"hi","extra":1}""",
        "a wrong argument type" to """{"action":"call","tool":"add_item","arguments":{"name":7}}""",
        "an unescaped quote" to """{"action":"respond","text":"he said "hi""}""",
        "an unknown action" to """{"action":"sing","text":"hi"}""",
        "trailing text" to """{"action":"respond","text":"hi"} and more""",
      )
      .forEach { (what, candidate) ->
        assertEquals(
          PlCodes.GRAMMAR_REJECTED,
          accepts(engine, grammar, candidate),
          "accepted $what",
        )
      }
  }

  @Test
  fun anEmptyToolSetHasNoCallBranchAtAll() = withVocab { engine ->
    val grammar = GrammarBuilder.build(emptyList()).text
    assertEquals(PlCodes.OK, accepts(engine, grammar, """{"action":"respond","text":"hi"}"""))
    assertEquals(
      PlCodes.GRAMMAR_REJECTED,
      accepts(engine, grammar, """{"action":"call","tool":"add_item","arguments":{}}"""),
      "a call was accepted with no tools offered",
    )
  }

  private fun accepts(engine: Long, grammar: String, candidate: String): Int =
    JniNative.grammarAccepts(engine, grammar.encodeToByteArray(), candidate.encodeToByteArray())

  /** The grammar text of every committed `prepare` fixture that has one. */
  private fun committedGrammars(): List<Pair<String, String>> =
    File(System.getProperty("fixtures.dir"), "prepare")
      .listFiles()
      .orEmpty()
      .filter { it.name.endsWith(".json") }
      .sortedBy { it.name }
      .mapNotNull { file ->
        val fixture = fixtureJson.decodeFromString(PrepareFixture.serializer(), file.readText())
        fixture.expected.grammar?.let { file.name to it }
      }

  /** Opens the pinned model vocabulary-only, or skips the test with the reason printed. */
  private fun withVocab(body: (Long) -> Unit) {
    val path = System.getenv(MODEL_ENVIRONMENT_VARIABLE)
    if (path == null) {
      println(SKIP_REASON)
      assumeTrue(SKIP_REASON, false)
      return
    }
    val status = IntArray(1)
    val handle =
      JniNative.engineOpen(
        path.encodeToByteArray(),
        nCtx = 0,
        nBatch = 0,
        nThreads = 0,
        nGpuLayers = 0,
        vocabOnly = true,
        status,
      )
    check(status[0] == PlCodes.OK && handle != 0L) {
      "could not load the vocabulary of $path (pl_engine_open returned ${status[0]})"
    }
    try {
      body(handle)
    } finally {
      JniNative.engineClose(handle)
    }
  }

  internal companion object {
    const val MODEL_ENVIRONMENT_VARIABLE = "PIZCO_LLAMA_MODEL"
    const val SKIP_REASON =
      "skipped: $MODEL_ENVIRONMENT_VARIABLE is not set. Point it at the GGUF named in " +
        "pizco-model-llama/pinned.properties to run the model-gated suites."
  }
}
