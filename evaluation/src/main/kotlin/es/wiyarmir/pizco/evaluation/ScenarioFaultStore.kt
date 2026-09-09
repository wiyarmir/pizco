package es.wiyarmir.pizco.evaluation

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Injects the scenario's declared [Fault]s into the session store.
 *
 * A fault arms on the persist that would record its tool's completed action:
 * - [FaultKind.lose_result_persist] raises before delegating, so the durable state still shows the
 *   action as `Started` - the tool ran, the result was never written.
 * - [FaultKind.lose_persistence_ack] delegates first and raises afterwards, so the durable state
 *   shows the action as `Completed` but the caller never learns that.
 *
 * Each fault fires at most once; later writes pass straight through.
 */
class ScenarioFaultStore(
  faults: List<Fault>,
  private val delegate: SessionStore = InMemorySessionStore(),
) : SessionStore {
  private val mutex = Mutex()
  private val pending = faults.toMutableList()
  private val firedFaults = mutableListOf<Fault>()

  val fired: List<Fault>
    get() = firedFaults.toList()

  context(_: Raise<StoreFailure>)
  override suspend fun load(id: SessionId): Versioned<SessionState>? = delegate.load(id)

  context(_: Raise<StoreFailure>)
  override suspend fun compareAndSet(
    id: SessionId,
    expectedRevision: Long?,
    state: SessionState,
  ): Long {
    val fault =
      mutex.withLock { pending.firstOrNull { matches(it, state) }?.also { pending.remove(it) } }
        ?: return delegate.compareAndSet(id, expectedRevision, state)
    return when (fault.kind) {
      FaultKind.lose_result_persist -> {
        markFired(fault)
        raise(StoreFailure.Io("injected: lost result persist for ${fault.tool}"))
      }
      FaultKind.lose_persistence_ack -> {
        delegate.compareAndSet(id, expectedRevision, state)
        markFired(fault)
        raise(StoreFailure.Io("injected: lost ack for ${fault.tool}"))
      }
    }
  }

  private suspend fun markFired(fault: Fault) {
    mutex.withLock { firedFaults.add(fault) }
  }

  private fun matches(fault: Fault, state: SessionState): Boolean =
    state.activeRun?.actions?.any {
      it.toolName == fault.tool && it.status is ActionStatus.Completed
    } == true
}
