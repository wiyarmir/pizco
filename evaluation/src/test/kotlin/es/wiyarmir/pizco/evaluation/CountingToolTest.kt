package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.attemptArgs
import es.wiyarmir.pizco.testing.attemptTool
import es.wiyarmir.pizco.testing.echoArgs
import es.wiyarmir.pizco.testing.echoTool
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.runTest

class CountingToolTest {
  @Test
  fun recordsOneInvocationPerDispatchWithStableIdempotencyKey() = runTest {
    val delegate = echoTool(kind = ToolKind.WRITE)
    val counting = CountingTool(delegate)
    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("echo", echoArgs("hi"), id = "a1"),
          ScriptedModelAdapter.call("echo", echoArgs("hi"), id = "a2"),
          ScriptedModelAdapter.text("done"),
        )
      )
    val session =
      Session(
        SessionId("counting-1"),
        SessionConfig(
          adapter = adapter,
          tools = ToolRegistry.build { add(counting) },
          instructions = "test",
          deduplicateWrites = false,
        ),
      )

    val result = session.send("go")

    assertIs<RunResult.Completed>(result)
    assertEquals(2, counting.invocations.size)
    assertEquals(2, delegate.invocationCount)
    val (first, second) = counting.invocations
    assertEquals(listOf("a1", "a2"), listOf(first.actionId.value, second.actionId.value))
    assertEquals(first.idempotencyKey, second.idempotencyKey)
    assertEquals(first.runId, second.runId)
  }

  @Test
  fun delegatesDescriptorsAndOperationKey() {
    val delegate = attemptTool(operationKeyFn = { "op-${it.attempt}" })
    val counting = CountingTool(delegate)

    assertEquals(delegate.name, counting.name)
    assertEquals(delegate.version, counting.version)
    assertEquals(delegate.description, counting.description)
    assertEquals(ToolKind.WRITE, counting.kind)
    assertEquals(delegate.inputSchema, counting.inputSchema)
    assertEquals(delegate.inputSerializer, counting.inputSerializer)
    assertEquals(delegate.outputSerializer, counting.outputSerializer)
    assertEquals(
      "op-3",
      counting.operationKey(es.wiyarmir.pizco.testing.AttemptInput("x", 3)),
    )
    assertEquals(
      delegate.validate(es.wiyarmir.pizco.testing.AttemptInput("x", 3)),
      counting.validate(es.wiyarmir.pizco.testing.AttemptInput("x", 3)),
    )
    // referenced so the helper import stays meaningful in this test file
    assertEquals(setOf("text", "attempt"), attemptArgs("x", 3).keys)
  }

  @Test
  fun decoratorExposesPerToolCounters() {
    val decorator = CountingDecorator()
    val decorated = decorator.decorate(echoTool(kind = ToolKind.WRITE))

    assertEquals(setOf("echo"), decorator.counters.keys)
    assertEquals(0, decorator.count("echo"))
    assertEquals(emptyList<CountingTool.Invocation>(), decorator.invocations("echo"))
    assertEquals(0, decorator.count("absent"))
    assertEquals("echo", decorated.name)
  }
}
