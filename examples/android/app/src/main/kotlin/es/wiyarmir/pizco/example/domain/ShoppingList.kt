package es.wiyarmir.pizco.example.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
 * All state lives in one immutable [Snapshot] held by a [MutableStateFlow], and one coroutine
 * [Mutex] — the single mechanism protecting it — makes a commit's "append the item and its ledger
 * entry" a transaction. Readers therefore always see a consistent snapshot without taking the lock.
 * [items] is a projection of the same value for the UI to collect.
 */
class ShoppingList {
  private val mutex = Mutex()
  private val state = MutableStateFlow(Snapshot(emptyList(), emptyList()))
  private val _items = MutableStateFlow<List<Item>>(emptyList())

  val items: StateFlow<List<Item>> = _items.asStateFlow()

  /** Snapshot of the committed-operation ledger, oldest first. */
  val ledger: List<LedgerEntry>
    get() = state.value.ledger

  suspend fun commit(item: Item, operationKey: String): LedgerEntry = mutex.withLock {
    val current = state.value
    val entry = LedgerEntry(operationKey, item, current.ledger.size + 1)
    val next = Snapshot(items = current.items + item, ledger = current.ledger + entry)
    state.value = next
    _items.value = next.items
    entry
  }

  fun snapshot(): Snapshot = state.value

  data class Snapshot(val items: List<Item>, val ledger: List<LedgerEntry>)
}
