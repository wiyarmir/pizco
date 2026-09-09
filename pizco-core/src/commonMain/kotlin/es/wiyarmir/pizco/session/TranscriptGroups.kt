package es.wiyarmir.pizco.session

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.Message

/**
 * One transcript group: a [Message.User], or a [Message.Assistant] with the [Message.ToolResult]s
 * assigned to it, or an ownerless [Message.ToolResult].
 *
 * [protected] is true iff one of the group's assistant actions has no result assigned to *this*
 * group - an unresolved call (awaiting confirmation, started, uncertain, or simply not answered
 * yet). Nothing else is protected.
 */
public data class TranscriptGroup(val messages: List<Message>, val protected: Boolean)

/**
 * Partitions [transcript] into groups, in order, and marks the protected ones. This is the single
 * definition of assistant-call/tool-result pairing in the runtime: both transcript retention
 * ([es.wiyarmir.pizco.runtime.RunStateTransitions] `retainTranscript`) and reopen normalisation's
 * orphan pairing decide from it.
 *
 * Ownership rule: a [Message.ToolResult] belongs to the nearest preceding *open*
 * [Message.Assistant] group whose `actions` contain its `actionId` and which has not yet received a
 * result for that `actionId`; if there is none it is an ownerless group of one (defensive - the
 * engine never produces one). A group stays open until every one of its actions has a result or a
 * later `User`/`Assistant` message appears. Provider action ids repeat across runs, so a result
 * belonging to an earlier, complete group never resolves a later call that reuses the same id.
 */
public fun transcriptGroups(transcript: List<Message>): List<TranscriptGroup> {
  val groups = mutableListOf<MutableGroup>()
  var open: MutableGroup? = null
  for (message in transcript) {
    when (message) {
      is Message.User -> {
        open = null
        groups += MutableGroup(mutableListOf(message))
      }
      is Message.Assistant -> {
        val group =
          MutableGroup(mutableListOf(message), message.actions.mapTo(mutableListOf()) { it.id })
        groups += group
        open = if (group.unanswered.isEmpty()) null else group
      }
      is Message.ToolResult -> {
        val owner = open
        val index = owner?.unanswered?.indexOf(message.actionId) ?: -1
        if (owner != null && index >= 0) {
          owner.messages += message
          owner.unanswered.removeAt(index)
          if (owner.unanswered.isEmpty()) open = null
        } else {
          groups += MutableGroup(mutableListOf(message))
        }
      }
    }
  }
  return groups.map { TranscriptGroup(it.messages.toList(), it.unanswered.isNotEmpty()) }
}

/**
 * The assistant actions of [group] that no result in the same group answers - the calls that make
 * it [TranscriptGroup.protected], in transcript order. Empty for a user or ownerless-result group.
 */
internal fun TranscriptGroup.unansweredActions(): List<ActionRequest> {
  val assistant = messages.firstOrNull() as? Message.Assistant ?: return emptyList()
  val answered =
    messages.filterIsInstance<Message.ToolResult>().mapTo(mutableListOf()) { it.actionId }
  return assistant.actions.filter { !answered.remove(it.id) }
}

private class MutableGroup(
  val messages: MutableList<Message>,
  val unanswered: MutableList<ActionId> = mutableListOf(),
)
