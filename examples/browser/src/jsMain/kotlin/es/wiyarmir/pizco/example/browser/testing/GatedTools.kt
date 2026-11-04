package es.wiyarmir.pizco.example.browser.testing

import arrow.core.raise.Raise
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.ToolDecorator
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import kotlinx.coroutines.CompletableDeferred

object PassThrough : ToolDecorator {
  override fun <I, O> decorate(tool: Tool<I, O>): Tool<I, O> = tool
}

/**
 * The browser's equivalent of Android's `ToolHooks.afterCommit` (spec §5.2): `save_plan` suspends
 * after its domain commit completed and before it returns to core, so the tool result is never
 * persisted while held. [onHeld] runs when the hold begins; the page uses it to publish
 * `data-ready="committed"`.
 */
class AfterCommitGate(private val onHeld: () -> Unit) : ToolDecorator {
  private val release = CompletableDeferred<Unit>()

  fun release() {
    release.complete(Unit)
  }

  override fun <I, O> decorate(tool: Tool<I, O>): Tool<I, O> {
    if (tool.name != DinnerToolNames.SAVE_PLAN) return tool
    return object : Tool<I, O> by tool {
      context(_: Raise<ToolFailure>)
      override suspend fun execute(input: I, context: ToolContext): O {
        val out = tool.execute(input, context)
        onHeld()
        release.await()
        return out
      }
    }
  }
}
