package es.wiyarmir.pizco.model.llama

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Acquisition and release of the native engine across cancellation.
 *
 * `runBlocking` and latches, not `runTest`: both halves are about a real hop to `Dispatchers.IO`
 * around a call that blocks the way the shim blocks, and a virtual-time scheduler would have no
 * such hop to cancel.
 */
class LlamaEngineLifecycleTest {

  private val config = LlamaConfig(modelPath = "/models/pinned.gguf")

  @Test
  fun aLoaderCancelledWhileTheNativeOpenBlocksFreesTheHandleItReturned() = runBlocking {
    val native = FakeNative().apply { blockInOpen = true }

    val loader = launch(Dispatchers.Default) { LlamaEngine.open(native, config, "digest") }
    native.openEntered.await()
    loader.cancel()
    native.openGate.countDown()
    loader.join()

    assertEquals(
      listOf(native.engineHandle),
      native.closedHandles.toList(),
      "the handle pl_engine_open returned must be freed exactly once",
    )
  }

  @Test
  fun aCloseCancelledBeforeItDispatchesStillFreesTheEngine() = runBlocking {
    val native = FakeNative()
    val engine = LlamaEngine.open(native, config, "digest")

    val closer =
      launch(Dispatchers.Default) {
        cancel()
        engine.close()
      }
    closer.join()

    assertEquals(
      listOf(native.engineHandle),
      native.closedHandles.toList(),
      "the slot was claimed as CLOSED, so the native release must have happened",
    )

    // And the claim still stands: nothing frees it a second time.
    engine.close()
    assertEquals(listOf(native.engineHandle), native.closedHandles.toList())
  }
}
