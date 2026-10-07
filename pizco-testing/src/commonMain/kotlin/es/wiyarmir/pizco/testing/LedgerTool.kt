package es.wiyarmir.pizco.testing

import arrow.core.raise.Raise
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ValidationResult
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable public data class LedgerInput(val op: String, val payload: Int)

@Serializable public data class LedgerOutput(val op: String, val ordinal: Int)

public val LEDGER_SCHEMA: Schema.Obj =
  Schema.Obj(mapOf("op" to Schema.Str(maxLength = 8), "payload" to Schema.Int()))

public fun ledgerArgs(op: String, payload: Int): JsonObject = buildJsonObject {
  put("op", op)
  put("payload", payload)
}

public enum class LedgerFault {
  FAILURE_BEFORE_COMMIT,
  THROW_BEFORE_COMMIT,
  THROW_AFTER_COMMIT,
}

/** Thrown by [LedgerTool] for the two `THROW_*` slots; the runtime converts it to `Uncertain`. */
public class LedgerFaultException(public val op: String, public val ordinal: Int) :
  RuntimeException("ledger fault on $op#$ordinal")

public sealed interface LedgerEvent {
  public val op: String
  public val ordinal: Int
  public val actionId: ActionId
  public val runId: RunId

  public data class Entry(
    override val op: String,
    override val ordinal: Int,
    override val actionId: ActionId,
    override val runId: RunId,
    val payload: Int,
  ) : LedgerEvent

  public data class Commit(
    override val op: String,
    override val ordinal: Int,
    override val actionId: ActionId,
    override val runId: RunId,
    val payload: Int,
  ) : LedgerEvent

  public data class Return(
    override val op: String,
    override val ordinal: Int,
    override val actionId: ActionId,
    override val runId: RunId,
  ) : LedgerEvent

  public data class Fault(
    override val op: String,
    override val ordinal: Int,
    override val actionId: ActionId,
    override val runId: RunId,
    val fault: LedgerFault,
  ) : LedgerEvent
}

/**
 * A WRITE tool whose domain effect is an append-only commit log. Per execution it records Entry,
 * then fires a scheduled before-commit fault, then Commit, then a scheduled after-commit fault,
 * then Return. Nothing is keyed, overwritten or deduplicated, so a duplicate runtime write is
 * visible as two Commit events for one `op`. Operation identity is `op` alone (via [operationKey]);
 * the payload varies freely. Assumes the single-threaded `runTest` dispatcher, like [Barrier].
 */
public class LedgerTool : Tool<LedgerInput, LedgerOutput> {
  override val name: String = "ledger_write"
  override val version: Int = 1
  override val description: String = "appends to the test ledger"
  override val kind: ToolKind = ToolKind.WRITE
  override val inputSerializer: KSerializer<LedgerInput> = LedgerInput.serializer()
  override val outputSerializer: KSerializer<LedgerOutput> = LedgerOutput.serializer()
  override val inputSchema: Schema.Obj = LEDGER_SCHEMA

  private val _events = mutableListOf<LedgerEvent>()
  private val slots = HashMap<Pair<String, Int>, LedgerFault>()
  private val firedSlots = HashSet<Pair<String, Int>>()
  private val entryBarriers = HashMap<Pair<String, Int>, Barrier>()
  private val commitBarriers = HashMap<Pair<String, Int>, Barrier>()
  private val returnBarriers = HashMap<Pair<String, Int>, Barrier>()

  public val events: List<LedgerEvent>
    get() = _events

  public val entries: List<LedgerEvent.Entry>
    get() = _events.filterIsInstance<LedgerEvent.Entry>()

  public val commits: List<LedgerEvent.Commit>
    get() = _events.filterIsInstance<LedgerEvent.Commit>()

  public val returns: List<LedgerEvent.Return>
    get() = _events.filterIsInstance<LedgerEvent.Return>()

  /** Number of handler entries recorded for [op] so far; the next entry gets this ordinal. */
  public fun ordinalOf(op: String): Int = entries.count { it.op == op }

  public fun schedule(op: String, ordinal: Int, fault: LedgerFault) {
    slots[op to ordinal] = fault
  }

  /** Removes the slot scheduled for [op]#[ordinal] unless it has already fired. */
  public fun unschedule(op: String, ordinal: Int) {
    if ((op to ordinal) !in firedSlots) slots.remove(op to ordinal)
  }

  public fun fired(op: String, ordinal: Int): Boolean = (op to ordinal) in firedSlots

  public fun onEntry(op: String, ordinal: Int): Barrier =
    Barrier().also { entryBarriers[op to ordinal] = it }

  public fun afterCommit(op: String, ordinal: Int): Barrier =
    Barrier().also { commitBarriers[op to ordinal] = it }

  public fun beforeReturn(op: String, ordinal: Int): Barrier =
    Barrier().also { returnBarriers[op to ordinal] = it }

  override fun validate(input: LedgerInput): ValidationResult = ValidationResult.Valid

  override fun operationKey(input: LedgerInput): String = input.op

  context(raise: Raise<ToolFailure>)
  override suspend fun execute(input: LedgerInput, context: ToolContext): LedgerOutput {
    val op = input.op
    val ordinal = ordinalOf(op)
    val slot = op to ordinal
    _events += LedgerEvent.Entry(op, ordinal, context.actionId, context.runId, input.payload)
    entryBarriers.remove(slot)?.arrive()
    val fault = slots[slot]
    if (fault == LedgerFault.FAILURE_BEFORE_COMMIT) {
      fire(slot, fault, context)
      raise.raise(
        ToolFailure.Failure(code = "ledger_refused", message = "scheduled failure before commit")
      )
    }
    if (fault == LedgerFault.THROW_BEFORE_COMMIT) {
      fire(slot, fault, context)
      throw LedgerFaultException(op, ordinal)
    }
    _events += LedgerEvent.Commit(op, ordinal, context.actionId, context.runId, input.payload)
    commitBarriers.remove(slot)?.arrive()
    if (fault == LedgerFault.THROW_AFTER_COMMIT) {
      fire(slot, fault, context)
      throw LedgerFaultException(op, ordinal)
    }
    returnBarriers.remove(slot)?.arrive()
    _events += LedgerEvent.Return(op, ordinal, context.actionId, context.runId)
    return LedgerOutput(op, ordinal)
  }

  private fun fire(slot: Pair<String, Int>, fault: LedgerFault, context: ToolContext) {
    firedSlots += slot
    _events += LedgerEvent.Fault(slot.first, slot.second, context.actionId, context.runId, fault)
  }
}
