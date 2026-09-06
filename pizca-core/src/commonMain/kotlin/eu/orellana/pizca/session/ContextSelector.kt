package eu.orellana.pizca.session

import eu.orellana.pizca.Message
import eu.orellana.pizca.budget.Budgets

public fun interface ContextSelector {
    public fun select(transcript: List<Message>, budgets: Budgets): List<Message>
}

/** Keeps the last maxMessages messages, never splitting an Assistant(actions) from its ToolResult (if the cut would land between them, include the assistant). */
public class TailContextSelector(private val maxMessages: Int = 40) : ContextSelector {
    override fun select(transcript: List<Message>, budgets: Budgets): List<Message> {
        if (transcript.size <= maxMessages) return transcript
        var cutIndex = transcript.size - maxMessages
        val previous = transcript[cutIndex - 1]
        val atCut = transcript[cutIndex]
        if (previous is Message.Assistant && previous.actions.isNotEmpty() && atCut is Message.ToolResult) {
            cutIndex -= 1
        }
        return transcript.subList(cutIndex, transcript.size)
    }
}
