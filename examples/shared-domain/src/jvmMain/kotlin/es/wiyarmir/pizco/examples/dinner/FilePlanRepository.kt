package es.wiyarmir.pizco.examples.dinner

import arrow.core.Either
import es.wiyarmir.pizco.PizcoJson
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

public class RepositoryLockedException(dir: Path) :
  IllegalStateException("plan repository at $dir is locked by another instance")

public class FilePlanRepository
private constructor(
  private val dir: Path,
  private val lockChannel: FileChannel,
  private val lock: FileLock,
) : PlanRepository, AutoCloseable {

  private val mutex = Mutex()
  private var closed = false

  @Serializable
  private data class Document(
    val plans: List<Plan> = emptyList(),
    val ledger: List<CommittedOperation> = emptyList(),
  )

  private val stateFile: Path = dir.resolve(STATE_FILE)

  private fun readDocument(): Document {
    if (!Files.exists(stateFile)) return Document()
    val text = Files.readString(stateFile)
    return try {
      PizcoJson.decodeFromString(Document.serializer(), text)
    } catch (e: Exception) {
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

  override suspend fun get(planId: String): Plan? =
    withContext(Dispatchers.IO) {
      mutex.withLock { readDocument().plans.firstOrNull { it.planId == planId } }
    }

  override suspend fun list(): List<Plan> =
    withContext(Dispatchers.IO) { mutex.withLock { readDocument().plans } }

  override suspend fun commit(
    op: SaveOperation,
    idempotencyKey: String?,
    nowMillis: Long,
  ): Either<SaveConflict, CommittedOperation> =
    withContext(Dispatchers.IO) {
      mutex.withLock {
        val document = readDocument()
        val current = document.plans.firstOrNull { it.planId == op.planId }?.revision
        if ((current ?: 0) != op.baseRevision) {
          return@withLock Either.Left(
            SaveConflict.RevisionMismatch(op.planId, current, op.baseRevision)
          )
        }
        val entry =
          CommittedOperation(
            op.operationId,
            op.planId,
            op.revision,
            op.servings,
            op.recipeIds,
            idempotencyKey,
            nowMillis,
          )
        val newPlan = Plan(op.planId, op.servings, op.recipeIds, op.revision)
        val newPlans = document.plans.filterNot { it.planId == op.planId } + newPlan
        val newLedger = document.ledger + entry
        writeDocument(Document(newPlans, newLedger))
        Either.Right(entry)
      }
    }

  override suspend fun ledger(): List<CommittedOperation> =
    withContext(Dispatchers.IO) { mutex.withLock { readDocument().ledger } }

  override fun close() {
    if (closed) return
    closed = true
    try {
      lock.release()
      lockChannel.close()
    } finally {
      synchronized(registryLock) { openDirectories.remove(dir) }
    }
  }

  public companion object {
    public const val STATE_FILE: String = "dinner-state.json"
    public const val LOCK_FILE: String = "dinner-state.lock"

    // JVM-wide guard: FileLock is scoped to the JVM and the underlying file, not to the
    // channel that acquired it, so closing a *second* channel on the same lock file (e.g.
    // after a same-JVM duplicate open fails) would release the *first* instance's lock too.
    // Consulting this registry before opening a second channel avoids ever creating one.
    private val registryLock = Any()
    private val openDirectories = mutableSetOf<Path>()

    /**
     * Creates [dir] if needed; throws [RepositoryLockedException] if another live instance (any
     * process) holds the lock.
     */
    public fun open(dir: Path): FilePlanRepository {
      Files.createDirectories(dir)
      val realDir = dir.toRealPath()
      synchronized(registryLock) {
        if (realDir in openDirectories) throw RepositoryLockedException(dir)
      }
      val channel =
        FileChannel.open(
          realDir.resolve(LOCK_FILE),
          StandardOpenOption.CREATE,
          StandardOpenOption.WRITE,
        )
      val lock =
        try {
          channel.tryLock()
        } catch (e: OverlappingFileLockException) {
          // Safety net only: do NOT close the channel here. Closing it would release every
          // lock this JVM holds on the underlying file, including the first instance's.
          throw RepositoryLockedException(dir)
        }
      if (lock == null) {
        channel.close()
        throw RepositoryLockedException(dir)
      }
      synchronized(registryLock) { openDirectories.add(realDir) }
      return FilePlanRepository(realDir, channel, lock)
    }
  }
}
