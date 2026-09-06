package es.wiyarmir.pizco.testing

import arrow.core.raise.Raise
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ValidationResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.serialization.KSerializer

/**
 * A single-use rendezvous point for driving the six ordering points from the testing strategy
 * (write execution starts / domain write commits / tool returns / persistence begins / persistence
 * commits / result event delivered) without sleeps.
 *
 * [arrive] always completes [arrived] first, then suspends until [release] is called - from either
 * side of the race: a test that calls [release] before the arriving coroutine reaches [arrive]
 * leaves a permit behind, so that [arrive] returns immediately (never deadlocking on a release that
 * already happened). Not safe for more than one concurrent [arrive] caller; every barrier in this
 * file is consumed at most once per predicate match. Assumes a single-threaded test dispatcher
 * (e.g. `runTest`'s): the internal permit/waiter state is plain `var`s with no synchronization,
 * which is safe only because a coroutine test dispatcher runs one coroutine's code at a time.
 */
public class Barrier {
  private val _arrived = CompletableDeferred<Unit>()
  private var permitAvailable = false
  private var waiter: CompletableDeferred<Unit>? = null

  public val arrived: Deferred<Unit>
    get() = _arrived

  public suspend fun arrive() {
    _arrived.complete(Unit)
    if (permitAvailable) {
      permitAvailable = false
      return
    }
    val gate = CompletableDeferred<Unit>()
    waiter = gate
    gate.await()
  }

  public fun release() {
    val gate = waiter
    if (gate != null) {
      waiter = null
      gate.complete(Unit)
    } else {
      permitAvailable = true
    }
  }
}

/**
 * Wraps a [RecordingTool] with barriers at the three points a single tool call passes through:
 * [beforeExecute] (write execution starts, before the delegate runs at all), [afterDomainCommit]
 * (domain write commits - the delegate's own behaviour lambda calls [domainCommitted] at the point
 * it considers its effect committed) and [beforeReturn] (tool returns, right before [execute] hands
 * the result back to the runtime).
 */
public class BarrierTool<I, O>(private val delegate: RecordingTool<I, O>) : Tool<I, O> {
  public val beforeExecute: Barrier = Barrier()
  public val afterDomainCommit: Barrier = Barrier()
  public val beforeReturn: Barrier = Barrier()

  override val name: String
    get() = delegate.name

  override val version: Int
    get() = delegate.version

  override val description: String
    get() = delegate.description

  override val kind: ToolKind
    get() = delegate.kind

  override val inputSerializer: KSerializer<I>
    get() = delegate.inputSerializer

  override val outputSerializer: KSerializer<O>
    get() = delegate.outputSerializer

  override val inputSchema: Schema.Obj
    get() = delegate.inputSchema

  public val invocations: List<Pair<I, ToolContext>>
    get() = delegate.invocations

  public val invocationCount: Int
    get() = delegate.invocationCount

  override fun validate(input: I): ValidationResult = delegate.validate(input)

  override fun operationKey(input: I): String? = delegate.operationKey(input)

  /** Called by the wrapped tool's own behaviour lambda at the point its domain write commits. */
  public suspend fun domainCommitted() {
    afterDomainCommit.arrive()
  }

  context(_: Raise<ToolFailure>)
  override suspend fun execute(input: I, context: ToolContext): O {
    beforeExecute.arrive()
    val result = delegate.execute(input, context)
    beforeReturn.arrive()
    return result
  }
}

/**
 * Wraps a [SessionStore]; each registered predicate is matched against the *new* [SessionState] of
 * a `compareAndSet` call. The first CAS whose state satisfies a given predicate arrives at (and
 * suspends on) that predicate's barrier, either just before delegating the write ([beforePersist] -
 * persistence begins) or just after it returns ([afterPersist] - persistence commits). Later CAS
 * calls matching the same predicate pass straight through: each barrier is a one-shot rendezvous,
 * not a repeating gate.
 */
public class BarrierStore(private val delegate: SessionStore) : SessionStore {
  private class Entry(val predicate: (SessionState) -> Boolean, val barrier: Barrier) {
    var consumed: Boolean = false
  }

  private val beforeEntries = mutableListOf<Entry>()
  private val afterEntries = mutableListOf<Entry>()

  public fun beforePersist(predicate: (SessionState) -> Boolean): Barrier =
    Barrier().also { beforeEntries.add(Entry(predicate, it)) }

  public fun afterPersist(predicate: (SessionState) -> Boolean): Barrier =
    Barrier().also { afterEntries.add(Entry(predicate, it)) }

  context(_: Raise<StoreFailure>)
  override suspend fun load(id: SessionId): Versioned<SessionState>? = delegate.load(id)

  context(_: Raise<StoreFailure>)
  override suspend fun compareAndSet(
    id: SessionId,
    expectedRevision: Long?,
    state: SessionState,
  ): Long {
    beforeEntries
      .firstOrNull { !it.consumed && it.predicate(state) }
      ?.let {
        it.consumed = true
        it.barrier.arrive()
      }
    val revision = delegate.compareAndSet(id, expectedRevision, state)
    afterEntries
      .firstOrNull { !it.consumed && it.predicate(state) }
      ?.let {
        it.consumed = true
        it.barrier.arrive()
      }
    return revision
  }
}

/**
 * Wraps an optional [EventSink]; the first emitted event matching a registered predicate arrives at
 * (and suspends on) that predicate's barrier before the event is forwarded to [delegate]. Later
 * events matching the same predicate pass straight through - one-shot, like [BarrierStore].
 */
public class BarrierSink(private val delegate: EventSink? = null) : EventSink {
  private class Entry(val predicate: (RunEvent) -> Boolean, val barrier: Barrier) {
    var consumed: Boolean = false
  }

  private val entries = mutableListOf<Entry>()

  public fun beforeEvent(predicate: (RunEvent) -> Boolean): Barrier =
    Barrier().also { entries.add(Entry(predicate, it)) }

  override suspend fun emit(event: RunEvent) {
    entries
      .firstOrNull { !it.consumed && it.predicate(event) }
      ?.let {
        it.consumed = true
        it.barrier.arrive()
      }
    delegate?.emit(event)
  }
}
