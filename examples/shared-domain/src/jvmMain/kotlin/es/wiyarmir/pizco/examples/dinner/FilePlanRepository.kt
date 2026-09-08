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
    lock.release()
    lockChannel.close()
  }

  public companion object {
    public const val STATE_FILE: String = "dinner-state.json"
    public const val LOCK_FILE: String = "dinner-state.lock"

    /**
     * Creates [dir] if needed; throws [RepositoryLockedException] if another live instance (any
     * process) holds the lock.
     */
    public fun open(dir: Path): FilePlanRepository {
      Files.createDirectories(dir)
      val channel =
        FileChannel.open(
          dir.resolve(LOCK_FILE),
          StandardOpenOption.CREATE,
          StandardOpenOption.WRITE,
        )
      val lock =
        try {
          channel.tryLock()
        } catch (e: OverlappingFileLockException) {
          channel.close()
          throw RepositoryLockedException(dir)
        }
      if (lock == null) {
        channel.close()
        throw RepositoryLockedException(dir)
      }
      return FilePlanRepository(dir, channel, lock)
    }
  }
}
