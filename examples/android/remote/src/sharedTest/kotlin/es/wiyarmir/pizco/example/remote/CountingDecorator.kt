package es.wiyarmir.pizco.example.remote

import arrow.core.raise.Raise
import es.wiyarmir.pizco.examples.dinner.ToolDecorator
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ValidationResult
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.KSerializer

/**
 * Counts each tool's dispatched executions by tool name. Only a dispatched action reaches
 * `execute`: one rejected before dispatch, or deduplicated against a committed write, never counts.
 */
class CountingDecorator : ToolDecorator {
  private val executions = ConcurrentHashMap<String, AtomicInteger>()

  /** Tool name to executions so far; tools never executed are absent. */
  val counts: Map<String, Int>
    get() = executions.mapValues { it.value.get() }.filterValues { it > 0 }

  override fun <I, O> decorate(tool: Tool<I, O>): Tool<I, O> {
    val counter = executions.computeIfAbsent(tool.name) { AtomicInteger() }
    return object : Tool<I, O> {
      override val name: String = tool.name
      override val version: Int = tool.version
      override val description: String = tool.description
      override val kind: ToolKind = tool.kind
      override val inputSerializer: KSerializer<I> = tool.inputSerializer
      override val outputSerializer: KSerializer<O> = tool.outputSerializer
      override val inputSchema: Schema.Obj = tool.inputSchema

      override fun validate(input: I): ValidationResult = tool.validate(input)

      override fun operationKey(input: I): String? = tool.operationKey(input)

      context(_: Raise<ToolFailure>)
      override suspend fun execute(input: I, context: ToolContext): O {
        counter.incrementAndGet()
        return tool.execute(input, context)
      }
    }
  }
}
