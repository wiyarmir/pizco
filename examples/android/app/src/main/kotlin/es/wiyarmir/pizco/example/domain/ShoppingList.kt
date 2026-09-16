package es.wiyarmir.pizco.example.domain

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

@Serializable data class Item(val name: String, val quantity: Int)

/**
 * One committed addition. [sequence] is 1-based and assigned under the repository's lock, so the
 * ledger is a total order of the commits this repository performed, across process lifetimes.
 *
 * [output] is the tool's own success output, stored verbatim, so a host resolving an uncertain
 * write can answer `RecoveryResolution.Succeeded(entry.output)` with the *original* result rather
 * than a placeholder it minted (design §4.1, R-133).
 */
@Serializable
data class LedgerEntry(
  val operationKey: String,
  val item: Item,
  val sequence: Int,
  val output: JsonElement = JsonNull,
)

/**
 * Storage exists but does not hold a readable document. Nothing is reset silently (design §4.1).
 */
class CorruptRepository(path: String, cause: Throwable?) :
  IllegalStateException("$path is not a readable shopping list document", cause)

/** The document could not be published. The in-memory state is unchanged when this is raised. */
class RepositoryWriteFailed(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * The app's own file-backed repository, owned by the ViewModel and retained across activity and
 * session recreation.
 *
 * All state is one immutable [Snapshot] in a single [MutableStateFlow], and one coroutine [Mutex] —
 * the only mechanism protecting it — makes a commit's "write the document, then append the item and
 * its ledger entry" a transaction. Readers therefore always see a consistent snapshot without
 * taking the lock, and [items] is a *view* of that same value rather than a second flow, so the two
 * can never disagree.
 *
 * ## The durable contract (design §4.1)
 *
 * - The domain effect and its ledger entry are **one** document write: a temp file, `fsync`, then a
 *   rename over the target.
 * - In-memory state is published **only after** that write succeeds, and under [NonCancellable]
 *   together with the write, so a cancellation can never land between the two. Ledger absence
 *   therefore proves `DidNotHappen` and presence proves the effect, because the two commit
 *   atomically here.
 * - Missing storage initialises an empty repository; unreadable storage raises [CorruptRepository].
 *
 * File I/O runs on the injected dispatcher ([Dispatchers.IO] in the app), inside the lock: the
 * critical section is the whole transaction, not the memory update alone.
 */
class ShoppingList
internal constructor(
  private val file: File,
  private val io: CoroutineDispatcher,
  /**
   * How a written temp file becomes the live document. The app always uses `File.renameTo`; the
   * publish-after-write test substitutes a rename that fails, which is the only way to observe "the
   * file commit failed, so memory was left alone" without corrupting a real filesystem.
   */
  private val rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
) {
  private val mutex = Mutex()
  private val state = MutableStateFlow(Snapshot(emptyList(), emptyList()))
  private var opened = false

  val snapshots: StateFlow<Snapshot> = state.asStateFlow()

  val items: StateFlow<List<Item>> = MappedStateFlow(state) { it.items }

  /** Snapshot of the committed-operation ledger, oldest first. */
  val ledger: List<LedgerEntry>
    get() = state.value.ledger

  /**
   * Commits [item] under [operationKey] together with the tool's success [output], as one document
   * write. Raises [RepositoryWriteFailed] if the document could not be published, leaving the
   * in-memory state exactly as it was.
   */
  suspend fun commit(item: Item, operationKey: String, output: JsonElement): LedgerEntry =
    mutex.withLock {
      check(opened) { "the repository was never opened; call ShoppingList.open(dir, io) first" }
      val current = state.value
      val entry = LedgerEntry(operationKey, item, current.ledger.size + 1, output)
      val next = Snapshot(items = current.items + item, ledger = current.ledger + entry)
      // The file commit and its publication to memory are one indivisible step. `withContext`
      // throws on the way back from the io dispatcher when the caller has been cancelled, so
      // without this a rename that already succeeded would leave the live repository holding a
      // ledger the document has moved past — and `SessionOwner.resolveFromLedger` would read that
      // stale ledger and answer `DidNotHappen` for a committed operation.
      withContext(NonCancellable) {
        publish(next)
        state.value = next
      }
      entry
    }

  fun snapshot(): Snapshot = state.value

  /**
   * Reads the document, or starts empty when there is none. Called exactly once, before any commit:
   * [SessionOwner][es.wiyarmir.pizco.example.session.SessionOwner] constructs the repository in its
   * constructor — which cannot suspend — and loads it in the same job that opens the session.
   */
  internal suspend fun load() = mutex.withLock {
    check(!opened) { "the repository is already open" }
    state.value = read()
    opened = true
  }

  private suspend fun read(): Snapshot =
    withContext(io) {
      if (!file.exists()) return@withContext Snapshot(emptyList(), emptyList())
      val text =
        try {
          file.readText()
        } catch (e: IOException) {
          throw CorruptRepository(file.path, e)
        }
      val document =
        try {
          DOCUMENT_JSON.decodeFromString(Document.serializer(), text)
        } catch (e: IllegalArgumentException) {
          throw CorruptRepository(file.path, e)
        }
      if (document.formatVersion != FORMAT_VERSION) {
        throw CorruptRepository(file.path, null)
      }
      Snapshot(document.items, document.ledger)
    }

  /** Temp file, `fsync`, rename over the target. Raises rather than returning a flag. */
  private suspend fun publish(snapshot: Snapshot) =
    withContext(io) {
      val directory =
        file.parentFile
          ?: throw RepositoryWriteFailed("${file.path} has no parent directory to write into")
      if (!directory.isDirectory && !directory.mkdirs()) {
        throw RepositoryWriteFailed("could not create ${directory.path}")
      }
      val temp = File(directory, "${file.name}.tmp")
      val bytes =
        DOCUMENT_JSON.encodeToString(
            Document.serializer(),
            Document(items = snapshot.items, ledger = snapshot.ledger),
          )
          .encodeToByteArray()
      try {
        FileOutputStream(temp).use { out ->
          out.write(bytes)
          // The one durability primitive the JVM exposes here. The rename that follows is atomic
          // on POSIX, so a reader sees either the previous document or this one, never a partial.
          out.fd.sync()
        }
      } catch (e: IOException) {
        temp.delete()
        throw RepositoryWriteFailed("could not write ${temp.path}", e)
      }
      if (!rename(temp, file)) {
        temp.delete()
        throw RepositoryWriteFailed("could not publish ${temp.path} over ${file.path}")
      }
    }

  data class Snapshot(val items: List<Item>, val ledger: List<LedgerEntry>)

  /** The on-disk shape. One document holds both the items and the ledger, by design §4.1. */
  @Serializable
  private data class Document(
    val formatVersion: Int = FORMAT_VERSION,
    val items: List<Item>,
    val ledger: List<LedgerEntry>,
  )

  companion object {
    /** Where the document lives, relative to the directory handed to [open]. */
    const val DOCUMENT_PATH: String = "shopping/list.json"

    const val FORMAT_VERSION: Int = 1

    private val DOCUMENT_JSON = Json { encodeDefaults = true }

    /**
     * Opens the repository under [dir], loading `shopping/list.json` when it exists and starting
     * empty when it does not. Raises [CorruptRepository] when it exists and cannot be read.
     */
    suspend fun open(dir: File, io: CoroutineDispatcher): ShoppingList =
      ShoppingList(File(dir, DOCUMENT_PATH), io).also { it.load() }
  }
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
