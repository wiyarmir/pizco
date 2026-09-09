package es.wiyarmir.pizco.evaluation

import arrow.core.raise.Raise
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.examples.dinner.ToolDecorator
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ValidationResult
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer

/**
 * Wraps a tool and records one [Invocation] per dispatched execution. Everything else delegates
 * verbatim, so the runtime sees the same tool contract it would without the counter.
 *
 * Only dispatched actions reach [execute]: actions rejected before dispatch (policy, schema,
 * validation) and actions deduplicated against a committed record never appear here, which is
 * exactly the "how many times did the side effect run" signal the evaluation report needs.
 */
class CountingTool<I, O>(private val delegate: Tool<I, O>) : Tool<I, O> {
  data class Invocation(val runId: RunId, val actionId: ActionId, val idempotencyKey: String)

  private val mutex = Mutex()
  private val recorded = CopyOnWriteArrayList<Invocation>()

  /** Backed by a [CopyOnWriteArrayList]; safe to iterate while further executions record. */
  val invocations: List<Invocation>
    get() = recorded.toList()

  override val name: String = delegate.name
  override val version: Int = delegate.version
  override val description: String = delegate.description
  override val kind: ToolKind = delegate.kind
  override val inputSerializer: KSerializer<I> = delegate.inputSerializer
  override val outputSerializer: KSerializer<O> = delegate.outputSerializer
  override val inputSchema: Schema.Obj = delegate.inputSchema

  override fun validate(input: I): ValidationResult = delegate.validate(input)

  override fun operationKey(input: I): String? = delegate.operationKey(input)

  context(_: Raise<ToolFailure>)
  override suspend fun execute(input: I, context: ToolContext): O {
    mutex.withLock {
      recorded.add(Invocation(context.runId, context.actionId, context.idempotencyKey))
    }
    return delegate.execute(input, context)
  }
}

/** Wraps every registered tool in a [CountingTool] and exposes the counters by tool name. */
class CountingDecorator : ToolDecorator {
  private val wrapped = LinkedHashMap<String, CountingTool<*, *>>()

  val counters: Map<String, CountingTool<*, *>>
    get() = wrapped.toMap()

  override fun <I, O> decorate(tool: Tool<I, O>): Tool<I, O> =
    CountingTool(tool).also { wrapped[tool.name] = it }

  fun count(toolName: String): Int = invocations(toolName).size

  fun invocations(toolName: String): List<CountingTool.Invocation> =
    wrapped[toolName]?.invocations ?: emptyList()
}
