package es.wiyarmir.pizco.session

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.budget.Budgets

/**
 * Chooses the messages sent to the model for one turn. Receives the retained transcript (see
 * `SessionConfig.maxTranscriptMessages`); a selector bounds model context, retention bounds
 * storage.
 */
public fun interface ContextSelector {
  public fun select(transcript: List<Message>, budgets: Budgets): List<Message>
}

/**
 * Keeps the last maxMessages messages (or up to maxMessages plus the size of the split group, if a
 * plain cut would separate an Assistant(actions) from any of its ToolResults - the whole group is
 * restored instead of leaving a dangling ToolResult).
 */
public class TailContextSelector(private val maxMessages: Int = 40) : ContextSelector {
  override fun select(transcript: List<Message>, budgets: Budgets): List<Message> {
    if (transcript.size <= maxMessages) return transcript
    var cutIndex = transcript.size - maxMessages
    if (transcript[cutIndex] is Message.ToolResult) {
      var i = cutIndex - 1
      while (i > 0 && transcript[i] is Message.ToolResult) {
        i -= 1
      }
      val candidate = transcript[i]
      if (candidate is Message.Assistant && candidate.actions.isNotEmpty()) {
        cutIndex = i
      }
    }
    return transcript.subList(cutIndex, transcript.size).toList()
  }
}
