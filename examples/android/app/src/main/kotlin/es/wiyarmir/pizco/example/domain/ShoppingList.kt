package es.wiyarmir.pizco.example.domain

import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable data class Item(val name: String, val quantity: Int)

/**
 * One committed addition. [sequence] is 1-based and assigned under the repository's lock, so the
 * ledger is a total order of the commits this process performed.
 */
data class LedgerEntry(val operationKey: String, val item: Item, val sequence: Int)

/**
 * The app's own in-memory repository, owned by the ViewModel and retained across activity and
 * session recreation.
 *
 * All state is one immutable [Snapshot] in a single [MutableStateFlow], and one coroutine [Mutex] —
 * the only mechanism protecting it — makes a commit's "append the item and its ledger entry" a
 * transaction. Readers therefore always see a consistent snapshot without taking the lock, and
 * [items] is a *view* of that same value rather than a second flow, so the two can never disagree.
 */
class ShoppingList {
  private val mutex = Mutex()
  private val state = MutableStateFlow(Snapshot(emptyList(), emptyList()))

  val snapshots: StateFlow<Snapshot> = state.asStateFlow()

  val items: StateFlow<List<Item>> = MappedStateFlow(state) { it.items }

  /** Snapshot of the committed-operation ledger, oldest first. */
  val ledger: List<LedgerEntry>
    get() = state.value.ledger

  suspend fun commit(item: Item, operationKey: String): LedgerEntry = mutex.withLock {
    val current = state.value
    val entry = LedgerEntry(operationKey, item, current.ledger.size + 1)
    state.value = Snapshot(items = current.items + item, ledger = current.ledger + entry)
    entry
  }

  fun snapshot(): Snapshot = state.value

  data class Snapshot(val items: List<Item>, val ledger: List<LedgerEntry>)
}

/**
 * A read-only projection of one [StateFlow]. `kotlinx.coroutines` has no `StateFlow.map`, and
 * `stateIn` would need a scope the repository does not own; this keeps the repository's state in
 * exactly one place.
 */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
private class MappedStateFlow<T, R>(
  private val source: StateFlow<T>,
  private val transform: (T) -> R,
) : StateFlow<R> {
  override val value: R
    get() = transform(source.value)

  override val replayCache: List<R>
    get() = listOf(value)

  override suspend fun collect(collector: FlowCollector<R>): Nothing {
    source.map(transform).distinctUntilChanged().collect(collector)
    error("a StateFlow never completes")
  }
}
