package es.wiyarmir.pizco.example.domain

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * The durable repository's contract (design §4.1): what a missing, a written and an unreadable
 * document do, that the item, its ledger entry and the tool's output commit as one file write, and
 * that in-memory state is published **only after** that write succeeds.
 */
class ShoppingListTest {
  private lateinit var dir: File

  @BeforeTest
  fun setUp() {
    dir = File.createTempFile("pizco-list", "").apply { delete() }.also { it.mkdirs() }
  }

  @AfterTest
  fun tearDown() {
    dir.deleteRecursively()
  }

  @Test
  fun openingADirectoryWithNoDocumentStartsEmpty() = runTest {
    val list = ShoppingList.open(dir, UnconfinedTestDispatcher(testScheduler))

    assertEquals(emptyList(), list.items.value)
    assertEquals(emptyList(), list.ledger)
    assertTrue(!File(dir, ShoppingList.DOCUMENT_PATH).exists(), "opening writes nothing")
  }

  @Test
  fun commitAppendsToItemsAndLedgerWithIncreasingSequence() = runTest {
    val list = ShoppingList.open(dir, UnconfinedTestDispatcher(testScheduler))

    val first = list.commit(Item("milk", 1), "add_item:r1", output("one"))
    val second = list.commit(Item("bread", 2), "add_item:r2", output("two"))

    assertEquals(listOf(Item("milk", 1), Item("bread", 2)), list.items.value)
    assertEquals(1, first.sequence)
    assertEquals(2, second.sequence)
    assertEquals(listOf(first, second), list.ledger)
    assertEquals(list.ledger, list.snapshot().ledger)
    assertEquals(list.items.value, list.snapshot().items)
  }

  @Test
  fun aLedgerEntryStoresTheToolsOwnSuccessOutput() = runTest {
    val list = ShoppingList.open(dir, UnconfinedTestDispatcher(testScheduler))

    val entry = list.commit(Item("milk", 1), "add_item:r1", output("accepted"))

    assertEquals(output("accepted"), entry.output)
    // And it survives the round trip, which is what makes recover(Succeeded(output)) possible
    // after the process that produced it is gone.
    val reopened = ShoppingList.open(dir, UnconfinedTestDispatcher(testScheduler))
    assertEquals(output("accepted"), reopened.ledger.single().output)
  }

  @Test
  fun openingADirectoryWithAPersistedDocumentRestoresItemsAndLedger() = runTest {
    val first = ShoppingList.open(dir, UnconfinedTestDispatcher(testScheduler))
    first.commit(Item("milk", 1), "add_item:r1", output("one"))
    first.commit(Item("bread", 2), "add_item:r2", output("two"))

    val second = ShoppingList.open(dir, UnconfinedTestDispatcher(testScheduler))

    assertEquals(listOf(Item("milk", 1), Item("bread", 2)), second.items.value)
    assertEquals(listOf("add_item:r1", "add_item:r2"), second.ledger.map { it.operationKey })
    assertEquals(listOf(1, 2), second.ledger.map { it.sequence })
    // The sequence continues the persisted ledger rather than restarting at 1.
    assertEquals(3, second.commit(Item("eggs", 6), "add_item:r3", output("three")).sequence)
  }

  @Test
  fun unreadableStorageFailsConstructionAndIsNotReset() = runTest {
    val file = File(dir, ShoppingList.DOCUMENT_PATH).apply { parentFile!!.mkdirs() }
    file.writeText("{ not json")

    assertFailsWith<CorruptRepository> {
      ShoppingList.open(dir, UnconfinedTestDispatcher(testScheduler))
    }
    assertEquals("{ not json", file.readText(), "nothing is reset silently")
  }

  @Test
  fun aDocumentAtAnUnknownFormatVersionIsCorruptRatherThanIgnored() = runTest {
    val file = File(dir, ShoppingList.DOCUMENT_PATH).apply { parentFile!!.mkdirs() }
    file.writeText("""{"formatVersion":2,"items":[],"ledger":[]}""")

    assertFailsWith<CorruptRepository> {
      ShoppingList.open(dir, UnconfinedTestDispatcher(testScheduler))
    }
  }

  /**
   * Publish-after-write: the file commit is what makes the effect real, so a rename that fails must
   * leave items, ledger and the published snapshot exactly as they were. This is the property that
   * lets ledger absence stand as proof of `DidNotHappen`.
   */
  @Test
  fun aFailingRenameLeavesTheInMemoryStateUnchanged() = runTest {
    val io = UnconfinedTestDispatcher(testScheduler)
    val file = File(dir, ShoppingList.DOCUMENT_PATH)
    val list = ShoppingList(file, io, rename = { _, _ -> false }).also { it.load() }

    assertFailsWith<RepositoryWriteFailed> {
      list.commit(Item("milk", 1), "add_item:r1", output("one"))
    }

    assertEquals(emptyList(), list.items.value)
    assertEquals(emptyList(), list.ledger)
    assertEquals(emptyList(), list.snapshot().items)
    assertTrue(!file.exists(), "no document was published")
    assertTrue(
      file.parentFile!!.listFiles().orEmpty().none { it.name.endsWith(".tmp") },
      "the temp file is cleaned up",
    )
    // And the repository still works once publishing does: nothing was left half-committed.
    val working = ShoppingList(file, io).also { it.load() }
    assertEquals(1, working.commit(Item("milk", 1), "add_item:r1", output("one")).sequence)
  }

  /**
   * The other half of publish-after-write: a rename that *succeeded* must reach memory even if the
   * caller is cancelled at that exact instant. The injected rename publishes the document and then
   * cancels the committing job, which is where `withContext`'s return from the io dispatcher used
   * to throw — leaving the live repository one entry behind the document, so
   * `SessionOwner.resolveFromLedger` would read a stale ledger and answer `DidNotHappen` for an
   * operation that had committed, and the next commit would overwrite the file from that snapshot.
   */
  @Test
  fun aCancellationAtThePublishBoundaryLeavesMemoryAndDiskAgreeing() = runTest {
    val io = UnconfinedTestDispatcher(testScheduler)
    val file = File(dir, ShoppingList.DOCUMENT_PATH)
    lateinit var writer: Job
    val list =
      ShoppingList(file, io, rename = { from, to -> from.renameTo(to).also { writer.cancel() } })
        .also { it.load() }

    writer = launch { list.commit(Item("milk", 1), "add_item:r1", output("one")) }
    writer.join()

    val reopened = ShoppingList.open(dir, io)
    assertEquals(reopened.ledger, list.ledger, "the live ledger is what the document holds")
    assertEquals(reopened.items.value, list.items.value)
    assertEquals(1, list.ledger.size)

    // And the committed entry survives the next commit rather than being overwritten from a stale
    // snapshot.
    val second = list.commit(Item("bread", 2), "add_item:r2", output("two"))
    assertEquals(2, second.sequence)
    assertEquals(
      listOf("add_item:r1", "add_item:r2"),
      ShoppingList.open(dir, io).ledger.map { it.operationKey },
    )
  }

  @Test
  fun concurrentCommitsKeepUniqueSequences() = runTest {
    val list = ShoppingList.open(dir, UnconfinedTestDispatcher(testScheduler))

    val entries =
      (1..50)
        .map { n -> async { list.commit(Item("item-$n", n % 9 + 1), "add_item:r$n", JsonNull) } }
        .awaitAll()

    assertEquals((1..50).toList(), entries.map { it.sequence }.sorted())
    assertEquals(50, list.items.value.size)
    assertEquals((1..50).toList(), list.ledger.map { it.sequence })
    assertEquals(50, list.ledger.map { it.operationKey }.toSet().size)
    // Every one of them is on disk, in order, as one document.
    assertEquals(
      (1..50).toList(),
      ShoppingList.open(dir, UnconfinedTestDispatcher(testScheduler)).ledger.map { it.sequence },
    )
  }

  private fun output(text: String): JsonElement = JsonPrimitive(text)
}
