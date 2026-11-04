package es.wiyarmir.pizco.examples.dinner

import arrow.core.Either
import es.wiyarmir.pizco.PizcoJson
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

public class RepositoryLockedException(dir: Path) :
  IllegalStateException("plan repository at $dir is locked by another instance")

public class FilePlanRepository
private constructor(
  private val dir: Path,
  private val lockChannel: FileChannel,
  private val lock: FileLock,
) : PlanRepository {

  // A coroutine mutex, not a java.util.concurrent lock: it serialises operations and close()
  // (held across the IO block so a commit and a close cannot interleave) while letting a
  // cancelled caller give up waiting instead of blocking a thread.
  private val mutex = Mutex()
  private var closed = false

  @Serializable
  private data class Document(
    val plans: List<Plan> = emptyList(),
    val ledger: List<CommittedOperation> = emptyList(),
  )

  private val stateFile: Path = dir.resolve(STATE_FILE)

  /**
   * Runs [block] under the instance mutex, refusing to touch a closed repository. The mutex is held
   * across the switch to [Dispatchers.IO] so a commit and a close cannot interleave; only [block]
   * itself is blocking file I/O.
   */
  private suspend fun <T> guarded(block: () -> T): T = mutex.withLock {
    check(!closed) { "plan repository at $dir is closed" }
    withContext(Dispatchers.IO) { block() }
  }

  private fun readDocument(): Document {
    if (!Files.exists(stateFile)) return Document()
    return try {
      PizcoJson.decodeFromString(Document.serializer(), Files.readString(stateFile))
    } catch (e: SerializationException) {
      // Malformed JSON, or JSON that does not match the schema.
      throw IllegalStateException("corrupt $STATE_FILE: ${e.message}", e)
    } catch (e: IllegalArgumentException) {
      // kotlinx.serialization surfaces some decoding problems as IllegalArgumentException.
      throw IllegalStateException("corrupt $STATE_FILE: ${e.message}", e)
    } catch (e: IOException) {
      // Files.readString throws MalformedInputException (an IOException) for invalid UTF-8.
      throw IllegalStateException("corrupt $STATE_FILE: ${e.message}", e)
    }
  }

  private fun writeDocument(document: Document) {
    val tmp = dir.resolve("$STATE_FILE.tmp")
    val bytes = PizcoJson.encodeToString(Document.serializer(), document).encodeToByteArray()
    FileChannel.open(
        tmp,
        StandardOpenOption.CREATE,
        StandardOpenOption.TRUNCATE_EXISTING,
        StandardOpenOption.WRITE,
      )
      .use { channel ->
        channel.write(java.nio.ByteBuffer.wrap(bytes))
        channel.force(true)
      }
    Files.move(
      tmp,
      stateFile,
      StandardCopyOption.ATOMIC_MOVE,
      StandardCopyOption.REPLACE_EXISTING,
    )
  }

  override suspend fun get(planId: String): Plan? = guarded {
    readDocument().plans.firstOrNull { it.planId == planId }
  }

  override suspend fun list(): List<Plan> = guarded { readDocument().plans }

  override suspend fun commit(
    op: SaveOperation,
    idempotencyKey: String?,
    nowMillis: Long,
  ): Either<SaveConflict, CommittedOperation> = guarded {
    val document = readDocument()
    if (idempotencyKey != null) {
      val original = document.ledger.firstOrNull { it.idempotencyKey == idempotencyKey }
      if (original != null) {
        return@guarded if (original.matches(op)) {
          Either.Right(original.copy(recipeIds = original.recipeIds.toList()))
        } else {
          Either.Left(SaveConflict.IdempotencyKeyReused(idempotencyKey, original))
        }
      }
    }
    val current = document.plans.firstOrNull { it.planId == op.planId }?.revision
    if ((current ?: 0) != op.baseRevision) {
      return@guarded Either.Left(SaveConflict.RevisionMismatch(op.planId, current, op.baseRevision))
    }
    // Copy the caller's list: the returned entry and plan must not alias a collection the caller
    // can still mutate.
    val recipeIds = op.recipeIds.toList()
    val entry =
      CommittedOperation(
        op.operationId,
        op.planId,
        op.revision,
        op.servings,
        recipeIds,
        idempotencyKey,
        nowMillis,
      )
    val newPlan = Plan(op.planId, op.servings, recipeIds, op.revision)
    val newPlans = document.plans.filterNot { it.planId == op.planId } + newPlan
    val newLedger = document.ledger + entry
    writeDocument(Document(newPlans, newLedger))
    // Detached copy: the returned entry must not alias the list also placed into newPlan/
    // newLedger above.
    Either.Right(entry.copy(recipeIds = entry.recipeIds.toList()))
  }

  override suspend fun ledger(): List<CommittedOperation> = guarded { readDocument().ledger }

  /**
   * Idempotent: closing an already-closed repository is a no-op. Runs under [NonCancellable]: a
   * close, once requested (typically from a `finally` in a scope that is already cancelled), must
   * release the OS lock and registry entry rather than leave them held forever.
   */
  public suspend fun close(): Unit =
    withContext(NonCancellable) {
      mutex.withLock {
        if (closed) return@withLock
        closed = true
        withContext(Dispatchers.IO) {
          try {
            lock.release()
            lockChannel.close()
          } finally {
            synchronized(registryLock) { openDirectories.remove(dir) }
          }
        }
      }
    }

  public companion object {
    public const val STATE_FILE: String = "dinner-state.json"
    public const val LOCK_FILE: String = "dinner-state.lock"

    // JVM-wide guard: FileLock is scoped to the JVM and the underlying file, not to the
    // channel that acquired it, so closing a *second* channel on the same lock file (e.g.
    // after a same-JVM duplicate open fails) would release the *first* instance's lock too.
    // Reserving the directory in this registry before opening a second channel avoids ever
    // creating one.
    private val registryLock = Any()
    private val openDirectories = mutableSetOf<Path>()

    /**
     * Creates [dir] if needed; throws [RepositoryLockedException] if another live instance (any
     * process) holds the lock.
     */
    public fun open(dir: Path): FilePlanRepository {
      Files.createDirectories(dir)
      val realDir = dir.toRealPath()
      // Check-and-reserve in ONE critical section: two same-JVM threads must not both get past
      // the check and both open a channel on the lock file.
      synchronized(registryLock) {
        if (!openDirectories.add(realDir)) throw RepositoryLockedException(dir)
      }
      var channel: FileChannel? = null
      try {
        channel =
          FileChannel.open(
            realDir.resolve(LOCK_FILE),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
          )
        val lock =
          try {
            channel.tryLock()
          } catch (e: OverlappingFileLockException) {
            // Unreachable with the reservation above: only one thread per JVM can reach tryLock
            // for a given directory, so this JVM never holds an overlapping lock here. Kept as a
            // safety net, and deliberately WITHOUT closing the channel: closing any channel to
            // this file would release every lock this JVM holds on it, including a live one.
            channel = null
            throw RepositoryLockedException(dir)
          }
        // Only this thread's channel is closed, and only because it holds no lock on the file.
        if (lock == null) throw RepositoryLockedException(dir)
        val repository = FilePlanRepository(realDir, channel, lock)
        channel = null
        return repository
      } catch (e: Throwable) {
        synchronized(registryLock) { openDirectories.remove(realDir) }
        channel?.close()
        throw e
      }
    }
  }
}
