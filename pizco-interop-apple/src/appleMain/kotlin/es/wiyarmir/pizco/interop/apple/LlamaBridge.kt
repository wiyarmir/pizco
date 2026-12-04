package es.wiyarmir.pizco.interop.apple

import arrow.core.Either
import arrow.core.getOrElse
import arrow.core.raise.either
import arrow.core.raise.ensure
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelRequest as CoreModelRequest
import es.wiyarmir.pizco.model.llama.ChatMessage
import es.wiyarmir.pizco.model.llama.DecodeResult
import es.wiyarmir.pizco.model.llama.LlamaProtocol
import es.wiyarmir.pizco.model.llama.Unenforced
import es.wiyarmir.pizco.tool.ToolSpec
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.Serializable

/**
 * The shared llama.cpp action protocol, as a string bridge for Swift (design §3.3).
 *
 * `pizco-model-llama`'s common code — the prompt shape, the GBNF grammar, the envelope decoder and
 * the incremental extractor — is Kotlin, and there is **one** Kotlin framework (the Decisions
 * section): rather than a second XCFramework that would duplicate core and the Kotlin runtime, the
 * protocol is exported here, as two deliberate additions to `exported-symbols.txt`.
 *
 * Only JSON and primitives cross: no `pizco-core` and no `pizco-model-llama` type reaches the
 * generated header. The engine itself is **not** here — `PizcoLlama` owns the native model and
 * calls this object between the C ABI and the emitter.
 *
 * Nothing throws. A Kotlin exception thrown from a function that is not `@Throws` terminates the
 * Swift process, so every failure is a value: `{"invalid": <reason>}`.
 *
 * `hostRequestJson` is the very `HostModelRequest` the facade hands a host adapter
 * ([ModelAdapterHandler.startGenerate]), so `PizcoLlama` passes on what it was given and builds
 * nothing itself.
 */
@OptIn(ExperimentalAtomicApi::class)
public object LlamaBridge {

  /**
   * Prepares one generation.
   *
   * Returns `{"prepared": {messages, grammar, maxOutputTokens, remainingMillis, unenforced}}` —
   * exactly the shape a `fixtures/prepare` file's `expected` holds, so the Swift parity suite
   * compares against the committed fixtures rather than against a second corpus (R-153) — or
   * `{"invalid": <reason>}` when [hostRequestJson] is not a request this facade can read.
   *
   * `grammar` is absent in unconstrained mode; `remainingMillis` is core's deadline as whole
   * milliseconds, which the binding turns into a host monotonic deadline at generate start.
   */
  public fun prepare(hostRequestJson: String, constrained: Boolean): String {
    val request =
      requestOf(hostRequestJson).getOrElse {
        return invalid(it)
      }
    val prepared = LlamaProtocol.prepare(request, constrained)
    return PizcoJson.encodeToString(
      BridgeResult.serializer(),
      BridgeResult(
        prepared =
          PreparedJson(
            messages = prepared.messages,
            grammar = prepared.grammar,
            maxOutputTokens = prepared.maxOutputTokens,
            remainingMillis = prepared.remaining?.inWholeMilliseconds,
            unenforced = prepared.unenforced,
          )
      ),
    )
  }

  /**
   * Decodes one complete engine output against the request that produced it.
   *
   * Returns `{"response": <ModelResponse>}`, `{"invalid": <reason>}` or `{"truncated": <reason>}`.
   * The §2.1 mapping — truncated becomes a `LENGTH` completion, invalid an `ERROR` completion, and
   * neither is a failure — is the **caller's**, as it is in the Kotlin adapter: this returns what
   * was decoded and the reason, which is what a diagnostics collector records.
   *
   * [stoppedOnLength] says the engine stopped on the output-token limit rather than on an
   * end-of-turn token; only then is an unfinished object `truncated` rather than `invalid`.
   *
   * A `call` envelope's `ActionId` is minted here, from a per-process prefix and a counter, so two
   * adapters over one framework never mint the same id.
   */
  public fun decode(output: String, hostRequestJson: String, stoppedOnLength: Boolean): String {
    val request =
      requestOf(hostRequestJson).getOrElse {
        return invalid(it)
      }
    val result = LlamaProtocol.decode(output, request, stoppedOnLength, ::mintActionId)
    val bridged =
      when (result) {
        is DecodeResult.Response -> BridgeResult(response = result.response)
        is DecodeResult.Invalid -> BridgeResult(invalid = result.reason)
        is DecodeResult.Truncated -> BridgeResult(truncated = result.reason)
      }
    return PizcoJson.encodeToString(BridgeResult.serializer(), bridged)
  }

  private val instance = Random.nextInt().toUInt().toString(16).padStart(8, '0')

  private val actions = AtomicLong(0)

  private fun mintActionId(): ActionId = ActionId("act_${instance}_${actions.addAndFetch(1)}")

  /**
   * The facade's own `HostModelRequest`, back as core's `ModelRequest`.
   *
   * The tool schemas arrive as the JSON Schema text `Schema.toJsonSchema()` renders, which is what
   * every other host adapter is shown; [SchemaSubset] is the same closed reader the tool registry
   * uses, so a schema the registry accepts is a schema the grammar builder can constrain.
   *
   * A request carrying images — resolved bytes, or an image part in any user message — is refused
   * here, before `LlamaProtocol.prepare` sees it: the llama adapter takes no image input (P-12),
   * and `prepare` reports one by throwing, which must never cross into Swift.
   */
  private fun requestOf(hostRequestJson: String): Either<String, CoreModelRequest> = either {
    val host = decodeHostRequest(hostRequestJson).bind()
    ensure(host.images.isEmpty()) {
      "$NO_IMAGE_INPUT: the request carries ${host.images.size} images"
    }
    ensure(
      host.messages.none { it is Message.User && it.content.any { p -> p is UserPart.Image } }
    ) {
      "$NO_IMAGE_INPUT: a user message holds an image part"
    }
    CoreModelRequest(
      instructions = host.instructions,
      messages = host.messages,
      tools =
        host.tools.map { spec ->
          val schema =
            SchemaSubset.parse(spec.inputSchemaJson).getOrElse { error ->
              raise(
                "tool ${spec.name}: inputSchemaJson is outside the schema subset at " +
                  "\"${error.path}\": ${error.message}"
              )
            }
          ToolSpec(spec.name, spec.version, spec.description, schema)
        },
      limits =
        GenerationLimits(
          maxOutputTokens = host.limits.maxOutputTokens,
          deadline = host.limits.deadlineMillis?.milliseconds,
        ),
      repairHint = host.repairHint,
    )
  }

  private const val NO_IMAGE_INPUT: String = "the llama adapter does not accept image input"

  private fun invalid(reason: String): String =
    PizcoJson.encodeToString(BridgeResult.serializer(), BridgeResult(invalid = reason))
}

/**
 * Incremental extraction of `respond.text` from the engine's token stream (spec §2.4), one instance
 * per generation.
 *
 * **The binding owns UTF-8 reassembly** (R-157): [feed] takes a Swift `String`, so it can only see
 * whole code points. `pl_gen_step` returns raw piece bytes that do split a character across two
 * tokens, and `PizcoLlama` buffers an incomplete sequence before it calls this.
 */
public class LlamaExtractor {
  private val extractor = LlamaProtocol.Extractor()

  /** The visible text this chunk added, or null when it added none. */
  public fun feed(text: String): String? = extractor.feed(text)

  /**
   * Ends the stream. Returns any withheld text that is still valid, or null: an unterminated escape
   * or an unpaired surrogate at the end of generation is dropped rather than emitted.
   */
  public fun finish(): String? = extractor.finish()
}

/**
 * One bridge answer. Exactly one member is ever set, and `PizcoJson` writes neither nulls nor
 * defaults, so the JSON carries exactly one key.
 */
@Serializable
private data class BridgeResult(
  val prepared: PreparedJson? = null,
  val response: HostModelResponse? = null,
  val invalid: String? = null,
  val truncated: String? = null,
)

/** `PreparedRequest` on the wire. Member order is `fixtures/prepare`'s `expected` order. */
@Serializable
private data class PreparedJson(
  val messages: List<ChatMessage>,
  val grammar: String? = null,
  val maxOutputTokens: Int? = null,
  val remainingMillis: Long? = null,
  val unenforced: List<Unenforced> = emptyList(),
)
