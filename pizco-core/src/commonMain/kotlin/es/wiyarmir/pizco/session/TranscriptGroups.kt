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
 * result for that `actionId`; if there is none it is an ownerless group of one. Ownerless results
 * are defensive: the engine does not produce them now that orphan pairing inserts every fabricated
 * result inside its owner's own group. A group stays open until every one of its actions has a
 * result or a later `User`/`Assistant` message appears. Provider action ids repeat across runs, so
 * a result belonging to an earlier, complete group never resolves a later call that reuses the same
 * id.
 */
public fun transcriptGroups(transcript: List<Message>): List<TranscriptGroup> =
  indexedTranscriptGroups(transcript).map { it.group }

/**
 * A [TranscriptGroup] with the indices its messages occupy in the transcript it was partitioned
 * from, ascending. A rebuild that must preserve the original message order (transcript retention's)
 * filters the original list by these indices instead of concatenating group messages, which would
 * move a defensive ownerless [Message.ToolResult] sitting between an assistant call and its result.
 */
internal data class IndexedTranscriptGroup(val indices: List<Int>, val group: TranscriptGroup)

/** [transcriptGroups], keeping each group's transcript indices. */
internal fun indexedTranscriptGroups(transcript: List<Message>): List<IndexedTranscriptGroup> {
  val groups = mutableListOf<MutableGroup>()
  var open: MutableGroup? = null
  for ((index, message) in transcript.withIndex()) {
    when (message) {
      is Message.User -> {
        open = null
        groups += MutableGroup(mutableListOf(message), mutableListOf(index))
      }
      is Message.Assistant -> {
        val group =
          MutableGroup(
            mutableListOf(message),
            mutableListOf(index),
            message.actions.mapTo(mutableListOf()) { it.id },
          )
        groups += group
        open = if (group.unanswered.isEmpty()) null else group
      }
      is Message.ToolResult -> {
        val owner = open
        val unansweredIndex = owner?.unanswered?.indexOf(message.actionId) ?: -1
        if (owner != null && unansweredIndex >= 0) {
          owner.messages += message
          owner.indices += index
          owner.unanswered.removeAt(unansweredIndex)
          if (owner.unanswered.isEmpty()) open = null
        } else {
          groups += MutableGroup(mutableListOf(message), mutableListOf(index))
        }
      }
    }
  }
  return groups.map {
    IndexedTranscriptGroup(
      it.indices.toList(),
      TranscriptGroup(it.messages.toList(), it.unanswered.isNotEmpty()),
    )
  }
}

/**
 * The assistant actions of this group that no result in the same group answers - the calls that
 * make it [TranscriptGroup.protected], in transcript order. Empty for a user or ownerless-result
 * group.
 */
internal fun TranscriptGroup.unansweredActions(): List<ActionRequest> = partitionActions().second

/**
 * The assistant actions of this group that a result in the same group answers, in transcript order
 * - the complement of [unansweredActions]. Orphan pairing counts these to decide whether a
 *   historical `Completed` record is already accounted for by an answered call occurrence.
 */
internal fun TranscriptGroup.answeredActions(): List<ActionRequest> = partitionActions().first

/** Splits the group's assistant actions into (answered, unanswered), both in transcript order. */
private fun TranscriptGroup.partitionActions(): Pair<List<ActionRequest>, List<ActionRequest>> {
  val assistant =
    messages.firstOrNull() as? Message.Assistant ?: return emptyList<ActionRequest>() to emptyList()
  val results =
    messages.filterIsInstance<Message.ToolResult>().mapTo(mutableListOf()) { it.actionId }
  val answered = mutableListOf<ActionRequest>()
  val unanswered = mutableListOf<ActionRequest>()
  for (action in assistant.actions) {
    if (results.remove(action.id)) answered += action else unanswered += action
  }
  return answered to unanswered
}

private class MutableGroup(
  val messages: MutableList<Message>,
  val indices: MutableList<Int>,
  val unanswered: MutableList<ActionId> = mutableListOf(),
)
