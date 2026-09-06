package es.wiyarmir.pizca.session

import es.wiyarmir.pizca.ActionId
import es.wiyarmir.pizca.ActionRequest
import es.wiyarmir.pizca.Message
import es.wiyarmir.pizca.RetryHint
import es.wiyarmir.pizca.ToolOutcome
import es.wiyarmir.pizca.budget.Budgets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObject

class TailContextSelectorTest {
    @Test
    fun keepsTheLastMaxMessages() {
        val transcript = (1..50).map { Message.User("m$it") }
        val selector = TailContextSelector(maxMessages = 10)

        val selected = selector.select(transcript, Budgets())

        assertEquals(10, selected.size)
        assertEquals(transcript.takeLast(10), selected)
    }

    @Test
    fun includesTheAssistantWhenTheCutWouldSplitItFromItsToolResult() {
        // 50 messages total, max 10: the plain cut (index 40) would land exactly on the
        // ToolResult, splitting it from its Assistant at index 39 - so the assistant is kept too.
        val messages = mutableListOf<Message>()
        repeat(39) { messages += Message.User("m$it") }
        val actionId = ActionId("a1")
        val assistant = Message.Assistant("calling tool", actions = listOf(ActionRequest(actionId, "t", JsonObject(emptyMap()))))
        messages += assistant
        val toolResult = Message.ToolResult(actionId, "t", ToolOutcome.Failure("err", "boom", RetryHint.NEVER))
        messages += toolResult
        repeat(9) { messages += Message.User("after$it") }
        check(messages.size == 50)

        val selector = TailContextSelector(maxMessages = 10)
        val selected = selector.select(messages, Budgets())

        assertEquals(11, selected.size)
        assertEquals(assistant, selected[0])
        assertEquals(toolResult, selected[1])
    }

    @Test
    fun includesTheAssistantWhenTheCutLandsOnTheSecondOfTwoToolResults() {
        // 51 messages total, max 10: the plain cut (index 41) would land on the second
        // ToolResult of a two-action Assistant at index 39, leaving the first ToolResult (index
        // 40) dangling - so the whole group (assistant + both tool results) is kept.
        val messages = mutableListOf<Message>()
        repeat(39) { messages += Message.User("m$it") }
        val actionId1 = ActionId("a1")
        val actionId2 = ActionId("a2")
        val assistant =
            Message.Assistant(
                "calling tools",
                actions =
                    listOf(
                        ActionRequest(actionId1, "t", JsonObject(emptyMap())),
                        ActionRequest(actionId2, "t", JsonObject(emptyMap())),
                    ),
            )
        messages += assistant
        val toolResult1 = Message.ToolResult(actionId1, "t", ToolOutcome.Failure("err", "boom", RetryHint.NEVER))
        val toolResult2 = Message.ToolResult(actionId2, "t", ToolOutcome.Failure("err", "boom", RetryHint.NEVER))
        messages += toolResult1
        messages += toolResult2
        repeat(9) { messages += Message.User("after$it") }
        check(messages.size == 51)

        val selector = TailContextSelector(maxMessages = 10)
        val selected = selector.select(messages, Budgets())

        assertEquals(12, selected.size)
        assertEquals(assistant, selected[0])
        assertEquals(toolResult1, selected[1])
        assertEquals(toolResult2, selected[2])
    }
}
