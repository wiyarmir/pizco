package es.wiyarmir.pizco.interop.apple

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.RetryHint as CoreRetryHint
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.Tool as CoreTool
import es.wiyarmir.pizco.tool.ToolContext as CoreToolContext
import es.wiyarmir.pizco.tool.ToolFailure as CoreToolFailure
import es.wiyarmir.pizco.tool.ToolKind as CoreToolKind
import es.wiyarmir.pizco.tool.ToolRegistry as CoreToolRegistry
import es.wiyarmir.pizco.tool.ValidationResult as CoreValidationResult
import es.wiyarmir.pizco.tool.canonicalString
import kotlinx.serialization.json.JsonElement

/**
 * Tools authored in Swift (spec §2.4).
 *
 * Every exported class here is final, has no generic parameters, no default arguments and no
 * `pizco-core` type in any signature; core names are reached through `Core…` aliases. Work that may
 * take time is expressed as start / completion / cancel token ([ToolHandler.start],
 * [ToolCompletion], [HostCancelToken]) rather than a `suspend` method Swift cannot cancel.
 */
public enum class ToolKind {
  READ,
  WRITE,
}

/**
 * [inputSchemaJson] is the JSON Schema the model is shown and core validates arguments against. It
 * must be in the subset core's own `Schema.toJsonSchema()` emits; anything else is a
 * [RegistrationError] at registration, never a surprise at run time.
 */
public class ToolDefinition(
  public val name: String,
  public val version: Int,
  public val description: String,
  public val kind: ToolKind,
  public val inputSchemaJson: String,
)

public class ToolBinding(public val definition: ToolDefinition, public val handler: ToolHandler)

/**
 * Business validation, after core has already checked the arguments against the declared schema.
 * [message] is shown to the model when [valid] is false and is ignored otherwise.
 */
public class ValidationOutcome(public val valid: Boolean, public val message: String?)

/**
 * Core's [CoreToolContext], flattened for export: ids are their `String` values and the remaining
 * wall budget is whole milliseconds. [idempotencyKey] is core's, unchanged — `"name@version:key"`,
 * stable across retries and across later model turns requesting the same logical action.
 */
public class ToolContext(
  public val sessionId: String,
  public val runId: String,
  public val actionId: String,
  public val idempotencyKey: String,
  public val remainingTurns: Int,
  public val remainingToolCalls: Int,
  public val remainingWallMillis: Long,
)

/** The shape of a finished tool call, for hosts that model the outcome before reporting it. */
public enum class ToolResultKind {
  SUCCESS,
  FAILURE,
  UNCERTAIN,
}

public enum class RetryHint {
  NEVER,
  ADJUST_ARGUMENTS,
  LATER,
}

/**
 * How a host finishes one tool call. Exactly one method decides the call; every later invocation is
 * counted as a late completion and otherwise ignored, so a Swift write that commits after the run
 * was cancelled cannot change what core recorded.
 *
 * [cancelled] means the host itself abandoned the call: the run sees a genuine cancellation, which
 * for a WRITE tool leaves the unresolved-write barrier core would leave for any other cancellation.
 */
public interface ToolCompletion {
  public fun succeed(outputJson: String)

  public fun fail(code: String, message: String, retry: RetryHint)

  public fun uncertain(message: String)

  public fun cancelled()
}

public interface ToolHandler {
  /** Synchronous business validation of the canonical arguments JSON. */
  public fun validate(inputJson: String): ValidationOutcome

  /**
   * The application-level operation these arguments identify, for idempotency; `null` falls back to
   * the canonical arguments JSON, exactly as in core.
   */
  public fun operationKey(inputJson: String): String?

  /**
   * Starts the call and returns immediately. The returned token, if any, is invoked when the run is
   * cancelled — including when the cancellation happened before this method returned.
   */
  public fun start(
    inputJson: String,
    context: ToolContext,
    completion: ToolCompletion,
  ): HostCancelToken?
}

/** [path] is a JSON pointer into the offending `inputSchemaJson`, or null for a naming error. */
public class RegistrationError(
  public val name: String,
  public val path: String?,
  public val message: String,
)

/** Exactly one of [registry] and a non-empty [errors] is present. */
public class RegistrationOutcome(
  public val registry: ToolRegistryHandle?,
  public val errors: List<RegistrationError>,
)

/**
 * An opaque, already-validated tool registry. Reserved names are deliberately not checked here:
 * they belong to the model adapter, so a registry built once can be reused with another adapter.
 */
public class ToolRegistryHandle
internal constructor(
  internal val core: CoreToolRegistry,
  internal val lateCompletions: LateCompletionCounter,
) {
  internal val names: Set<String>
    get() = core.names

  public companion object {
    public fun build(bindings: List<ToolBinding>): RegistrationOutcome {
      val errors = mutableListOf<RegistrationError>()
      val seen = mutableSetOf<String>()
      val parsed = mutableListOf<Pair<ToolBinding, Schema.Obj>>()
      for (binding in bindings) {
        val definition = binding.definition
        if (definition.name.isBlank()) {
          errors += RegistrationError(definition.name, null, "tool name must not be empty")
        } else if (!seen.add(definition.name)) {
          errors += RegistrationError(definition.name, null, "duplicate tool name")
        }
        if (definition.version < 1) {
          errors +=
            RegistrationError(
              definition.name,
              null,
              "tool version must be at least 1, was ${definition.version}",
            )
        }
        when (val schema = SchemaSubset.parse(definition.inputSchemaJson)) {
          is Either.Left ->
            errors += RegistrationError(definition.name, schema.value.path, schema.value.message)
          is Either.Right -> parsed += binding to schema.value
        }
      }
      if (errors.isNotEmpty()) return RegistrationOutcome(null, errors)
      val counter = LateCompletionCounter()
      val core = CoreToolRegistry.build {
        parsed.forEach { (binding, schema) ->
          add(HostTool(binding.definition, binding.handler, schema, counter))
        }
      }
      return RegistrationOutcome(ToolRegistryHandle(core, counter), emptyList())
    }
  }
}

/** What a [ToolCompletion] decided, before it is turned into a core return or a `raise`. */
private sealed interface HostToolOutcome {
  class Succeeded(val output: JsonElement) : HostToolOutcome

  class Failed(val code: String, val message: String, val retry: RetryHint) : HostToolOutcome

  class Uncertain(val message: String) : HostToolOutcome
}

/**
 * The core tool a Swift [ToolHandler] is seen as. Input and output are `JsonElement`: the host
 * speaks JSON text, so the bridge neither knows nor invents a typed shape.
 *
 * `validate` runs the host's business validation only — core has already validated the arguments
 * against [inputSchema] in `RegisteredToolImpl.validateSchema`, before `decode` calls this, and
 * running the same check twice would only produce a second wording for the same rejection.
 */
private class HostTool(
  private val definition: ToolDefinition,
  private val handler: ToolHandler,
  override val inputSchema: Schema.Obj,
  private val lateCompletions: LateCompletionCounter,
) : CoreTool<JsonElement, JsonElement> {
  override val name: String = definition.name
  override val version: Int = definition.version
  override val description: String = definition.description
  override val kind: CoreToolKind =
    when (definition.kind) {
      ToolKind.READ -> CoreToolKind.READ
      ToolKind.WRITE -> CoreToolKind.WRITE
    }
  override val inputSerializer = JsonElement.serializer()
  override val outputSerializer = JsonElement.serializer()

  override fun validate(input: JsonElement): CoreValidationResult {
    val outcome = handler.validate(input.canonicalString())
    return if (outcome.valid) {
      CoreValidationResult.Valid
    } else {
      CoreValidationResult.Invalid(outcome.message ?: "invalid arguments")
    }
  }

  override fun operationKey(input: JsonElement): String? =
    handler.operationKey(input.canonicalString())

  context(_: Raise<CoreToolFailure>)
  override suspend fun execute(input: JsonElement, context: CoreToolContext): JsonElement {
    val outcome =
      hostCall<HostToolOutcome>(lateCompletions) { resume ->
        handler.start(input.canonicalString(), context.toFacade(), HostCompletion(resume))
      }
    return when (outcome) {
      is HostToolOutcome.Succeeded -> outcome.output
      is HostToolOutcome.Failed ->
        raise(CoreToolFailure.Failure(outcome.code, outcome.message, outcome.retry.toCore()))
      is HostToolOutcome.Uncertain -> raise(CoreToolFailure.Uncertain(outcome.message))
    }
  }
}

/**
 * Adapts the four exported completion methods onto one [hostCall] resume. Unparseable output JSON
 * is a [HostResult.Failure]: core then applies its own kind-dependent rule (`tool_error` for a
 * READ, `Uncertain` for a WRITE), rather than the bridge inventing an outcome for a write it cannot
 * describe.
 */
private class HostCompletion(private val resume: (HostResult<HostToolOutcome>) -> Unit) :
  ToolCompletion {
  override fun succeed(outputJson: String) {
    val output =
      try {
        PizcoJson.parseToJsonElement(outputJson)
      } catch (e: IllegalArgumentException) {
        resume(
          HostResult.Failure(
            IllegalArgumentException("tool output is not valid JSON: ${e.message}", e)
          )
        )
        return
      }
    resume(HostResult.Value(HostToolOutcome.Succeeded(output)))
  }

  override fun fail(code: String, message: String, retry: RetryHint) {
    resume(HostResult.Value(HostToolOutcome.Failed(code, message, retry)))
  }

  override fun uncertain(message: String) {
    resume(HostResult.Value(HostToolOutcome.Uncertain(message)))
  }

  override fun cancelled() {
    resume(HostResult.Cancelled)
  }
}

private fun RetryHint.toCore(): CoreRetryHint =
  when (this) {
    RetryHint.NEVER -> CoreRetryHint.NEVER
    RetryHint.ADJUST_ARGUMENTS -> CoreRetryHint.ADJUST_ARGUMENTS
    RetryHint.LATER -> CoreRetryHint.LATER
  }

private fun CoreToolContext.toFacade(): ToolContext =
  ToolContext(
    sessionId = sessionId.value,
    runId = runId.value,
    actionId = actionId.value,
    idempotencyKey = idempotencyKey,
    remainingTurns = budget.remainingTurns,
    remainingToolCalls = budget.remainingToolCalls,
    remainingWallMillis = budget.remainingWall.inWholeMilliseconds,
  )
