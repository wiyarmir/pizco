package es.wiyarmir.pizco.model.llama

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * A Kotlin stand-in for [Native] that blocks exactly where the shim blocks.
 *
 * The blocking here is deliberate and is not the concurrency AGENTS.md forbids: these latches
 * emulate a blocking C call on a thread the adapter has put on `Dispatchers.IO`, and no coroutine
 * state hides behind them. They are also what lets the cancellation tests be event-driven instead
 * of sleeping: a test waits on a latch the fake counts down when it has actually entered the call.
 */
internal class FakeNative(private val generations: List<Script> = listOf(Script())) : Native {

  /** One scripted generation: what `genStart` answers and what the step loop then does. */
  internal class Script(
    /** Piece bytes, in the order `genStep` hands them out. */
    val pieces: List<ByteArray> = emptyList(),
    val stopReason: Int = PlCodes.STOP_EOS,
    /** A negative `PL_E_*` to fail `genStart` instead of admitting. */
    val startCode: Long? = null,
    /** `genStart` waits for [startGate] before returning. */
    val blockInStart: Boolean = false,
    /** The step index (0-based) that waits for a cancel before returning "finished". */
    val blockAtStep: Int? = null,
    /** The step index that returns [stepErrorCode] instead of a piece. */
    val stepErrorAt: Int? = null,
    val stepErrorCode: Int = PlCodes.E_NATIVE,
    /** What `pl_gen_prompt_tokens` answers for this generation. */
    val promptTokens: Int = 11,
  ) {
    /** Released by a test to let a blocked `genStart` return. */
    val startGate = CountDownLatch(1)
    /** Counted down when `genStart` has been entered. */
    val startEntered = CountDownLatch(1)
    /** Counted down when the blocking step has been entered. */
    val stepEntered = CountDownLatch(1)
    internal val cancelGate = CountDownLatch(1)
  }

  var renderBytes: ByteArray? = "RENDERED".toByteArray()
  var engineHandle: Long = 7L
  var footprintBytes: LongArray = longArrayOf(100, 200)
  var grammarVerdict: Int = PlCodes.OK

  val rendered: MutableList<Pair<List<String>, List<String>>> = mutableListOf()
  val startedPrompts: MutableList<String> = mutableListOf()
  val startedGrammars: MutableList<String?> = mutableListOf()
  val startedDeadlines: MutableList<Long> = mutableListOf()
  val startedMaxTokens: MutableList<Int> = mutableListOf()
  /**
   * The sampling each generation was started with, so a per-adapter seed is asserted, not hoped.
   */
  val startedSampling: MutableList<LlamaSampling> = mutableListOf()
  val cancels = AtomicInteger()
  val frees = AtomicInteger()

  @Volatile var engineClosed: Boolean = false

  /**
   * `engineOpen` waits for [openGate] before returning, the way blocking C does: a coroutine
   * cancelled meanwhile cannot stop it, which is the whole point of the acquisition test.
   */
  @Volatile var blockInOpen: Boolean = false

  /** Counted down when `engineOpen` has actually been entered. */
  val openEntered: CountDownLatch = CountDownLatch(1)

  /** Released by a test to let a blocked `engineOpen` return. */
  val openGate: CountDownLatch = CountDownLatch(1)

  /**
   * Every handle `engineClose` was called with, in order, so a leak or a double free is visible.
   */
  val closedHandles: ConcurrentLinkedQueue<Long> = ConcurrentLinkedQueue()

  /**
   * Handles whose loop has run to completion; the tests assert a free happened before the flow
   * ends.
   */
  val freedHandles: ConcurrentLinkedQueue<Long> = ConcurrentLinkedQueue()

  private val pending = ConcurrentLinkedQueue(generations)
  private val live = ConcurrentHashMap<Long, Live>()
  private val nextHandle = AtomicLong(100L)

  private class Live(val script: Script) {
    var stepIndex = 0
    var stopReason = PlCodes.STOP_EOS
  }

  fun script(index: Int): Script = generations[index]

  override fun engineOpen(
    modelPath: ByteArray,
    nCtx: Int,
    nBatch: Int,
    nThreads: Int,
    nGpuLayers: Int,
    vocabOnly: Boolean,
  ): Long {
    openEntered.countDown()
    if (blockInOpen) openGate.await()
    return engineHandle
  }

  override fun engineClose(engine: Long) {
    engineClosed = true
    closedHandles.add(engine)
  }

  override fun render(
    engine: Long,
    roles: Array<ByteArray>,
    contents: Array<ByteArray>,
  ): ByteArray? {
    rendered.add(roles.map { it.decodeToString() } to contents.map { it.decodeToString() })
    return renderBytes
  }

  override fun nowNanos(): Long = 1_000_000_000L

  override fun genStart(
    engine: Long,
    prompt: ByteArray,
    grammar: ByteArray?,
    maxTokens: Int,
    deadlineNanos: Long,
    temperature: Float,
    topP: Float,
    seed: Int,
  ): Long {
    val script = pending.poll() ?: Script()
    startedPrompts.add(prompt.decodeToString())
    startedGrammars.add(grammar?.decodeToString())
    startedDeadlines.add(deadlineNanos)
    startedMaxTokens.add(maxTokens)
    startedSampling.add(LlamaSampling(temperature, topP, seed))
    script.startEntered.countDown()
    if (script.blockInStart) script.startGate.await()
    script.startCode?.let {
      return it
    }
    val handle = nextHandle.getAndIncrement()
    live[handle] = Live(script)
    return handle
  }

  override fun genStep(gen: Long, piece: ByteArray): Int {
    val state = live.getValue(gen)
    val script = state.script
    val index = state.stepIndex++
    if (script.stepErrorAt == index) return script.stepErrorCode
    if (script.blockAtStep == index) {
      script.stepEntered.countDown()
      script.cancelGate.await()
      state.stopReason = PlCodes.STOP_CANCELLED
      return PlCodes.STEP_FINISHED
    }
    if (index >= script.pieces.size) {
      state.stopReason = script.stopReason
      return PlCodes.STEP_FINISHED
    }
    val bytes = script.pieces[index]
    bytes.copyInto(piece)
    return bytes.size
  }

  override fun genCancel(gen: Long) {
    cancels.incrementAndGet()
    live[gen]?.script?.cancelGate?.countDown()
  }

  override fun genStopReason(gen: Long): Int = live.getValue(gen).stopReason

  override fun genPromptTokens(gen: Long): Int = live.getValue(gen).script.promptTokens

  override fun genFree(gen: Long) {
    frees.incrementAndGet()
    freedHandles.add(gen)
    live.remove(gen)
  }

  override fun footprint(): LongArray = footprintBytes

  override fun grammarAccepts(engine: Long, grammar: ByteArray, candidate: ByteArray): Int =
    grammarVerdict
}

/** One scripted generation that streams [output] as a single piece and stops on end-of-turn. */
internal fun scriptOf(
  output: String,
  stopReason: Int = PlCodes.STOP_EOS,
  chunkBytes: Int = Int.MAX_VALUE,
): FakeNative.Script =
  FakeNative.Script(
    pieces = output.encodeToByteArray().chunkedBy(chunkBytes),
    stopReason = stopReason,
  )

internal fun ByteArray.chunkedBy(size: Int): List<ByteArray> =
  if (size >= this.size) listOf(this)
  else (indices step size).map { copyOfRange(it, minOf(it + size, this.size)) }
