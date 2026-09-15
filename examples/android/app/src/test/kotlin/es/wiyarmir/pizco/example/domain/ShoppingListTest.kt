package es.wiyarmir.pizco.example.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest

class ShoppingListTest {
  @Test
  fun commitAppendsToItemsAndLedgerWithIncreasingSequence() = runTest {
    val list = ShoppingList()

    val first = list.commit(Item("milk", 1), "add_item:r1")
    val second = list.commit(Item("bread", 2), "add_item:r2")

    assertEquals(listOf(Item("milk", 1), Item("bread", 2)), list.items.value)
    assertEquals(1, first.sequence)
    assertEquals(2, second.sequence)
    assertEquals(listOf(first, second), list.ledger)
    assertEquals(list.ledger, list.snapshot().ledger)
    assertEquals(list.items.value, list.snapshot().items)
  }

  @Test
  fun concurrentCommitsKeepUniqueSequences() = runTest {
    val list = ShoppingList()

    val entries =
      (1..50)
        .map { n -> async { list.commit(Item("item-$n", n % 9 + 1), "add_item:r$n") } }
        .awaitAll()

    assertEquals((1..50).toList(), entries.map { it.sequence }.sorted())
    assertEquals(50, list.items.value.size)
    assertEquals((1..50).toList(), list.ledger.map { it.sequence })
    assertEquals(50, list.ledger.map { it.operationKey }.toSet().size)
  }
}
