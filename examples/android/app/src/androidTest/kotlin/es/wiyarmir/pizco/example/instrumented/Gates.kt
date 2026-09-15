package es.wiyarmir.pizco.example.instrumented

import arrow.core.raise.Raise
import es.wiyarmir.pizco.example.domain.AddItemInput
import es.wiyarmir.pizco.example.domain.Item
import es.wiyarmir.pizco.example.domain.ListItemsTool
import es.wiyarmir.pizco.example.domain.NoInput
import es.wiyarmir.pizco.example.domain.ToolHooks
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred

/**
 * A rendezvous a tool suspends on, so a cancellation test cancels at a point it *knows* the tool
 * has reached rather than after a sleep it hopes is long enough.
 *
 * Arrivals are numbered from zero and each gets its own pair of signals: [reached] `(n)` completes
 * when the nth arrival gets here, and completing [release] `(n)` lets that one through. A gate can
 * therefore trap the same tool twice — the shape item 12 needs, where a run is interrupted at the
 * gate and the *same* execution continues after the activity is recreated — without a second gate
 * and without the first release accidentally waving the second arrival past.
 *
 * The signals are created on demand from either side, so a test may complete `release(1)` before
 * the second arrival exists. [releaseAll] opens the gate permanently, which is what teardown wants.
 */
class Gate {
  private val nextArrival = AtomicInteger(0)
  private val opened = AtomicBoolean(false)
  private val reachedSignals = ConcurrentHashMap<Int, CompletableDeferred<Unit>>()
  private val releaseSignals = ConcurrentHashMap<Int, CompletableDeferred<Unit>>()

  /** How many arrivals have entered the gate, released or not. */
  val arrivals: Int
    get() = nextArrival.get()

  /** Completes when arrival [n] (zero-based) reaches the gate. */
  fun reached(n: Int = 0): CompletableDeferred<Unit> =
    reachedSignals.computeIfAbsent(n) { CompletableDeferred() }

  /** Complete this to let arrival [n] through. */
  fun release(n: Int = 0): CompletableDeferred<Unit> =
    releaseSignals.computeIfAbsent(n) { CompletableDeferred() }

  /** Opens the gate for every arrival, present and future. Teardown always calls it. */
  fun releaseAll() {
    opened.set(true)
    releaseSignals.values.forEach { it.complete(Unit) }
  }

  suspend fun pass() {
    val n = nextArrival.getAndIncrement()
    reached(n).complete(Unit)
    val release = release(n)
    // Re-read `opened` after registering the signal: a releaseAll() that ran between the two would
    // otherwise have iterated a map this arrival was not yet in, and it would wait for ever.
    if (opened.get()) release.complete(Unit)
    release.await()
  }
}

/**
 * [ToolHooks] for the instrumented subset: [record] observes core's [ToolContext] on every
 * `add_item` execution (that is how the tests count executions and read the idempotency key), and
 * the two optional gates suspend the tool before it touches the repository and after it has
 * committed.
 */
class GatedHooks(
  private val before: Gate? = null,
  private val after: Gate? = null,
  private val record: (ToolContext) -> Unit = {},
) : ToolHooks {
  override suspend fun beforeCommit(input: AddItemInput, context: ToolContext) {
    record(context)
    before?.pass()
  }

  override suspend fun afterCommit(input: AddItemInput, context: ToolContext) {
    after?.pass()
  }
}

/**
 * `list_items` with a gate, for the READ cancellation item. The READ tool has no hooks of its own —
 * hooks exist for the WRITE tool's commit boundary — so the gate goes in through
 * [es.wiyarmir.pizco.example.session.SessionOwner.Deps.toolsFactory], which is the seam the owner
 * already offers for substituting a registry while still owning it.
 */
class GatedListItemsTool(private val delegate: ListItemsTool, private val gate: Gate) :
  Tool<NoInput, List<Item>> by delegate {

  context(_: Raise<ToolFailure>)
  override suspend fun execute(input: NoInput, context: ToolContext): List<Item> {
    gate.pass()
    return delegate.execute(input, context)
  }
}
