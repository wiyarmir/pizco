import Foundation
import PizcoLlamaC

/// One generation's native handle and its cancel state.
///
/// The awaiting task and the detached decode loop run on different threads, and a cancel can arrive
/// before `pl_gen_start` has even returned a handle. One lock guards the three short transitions —
/// publish, cancel, free — so a cancel never reaches a freed handle and a cancel raised before the
/// handle existed is applied the moment it does. The decode loop itself runs outside the lock,
/// which is the whole point: `pl_gen_cancel` must be able to reach it while it is blocked in
/// `pl_gen_step`.
///
/// This is the same shape as the Kotlin adapter's `Generation`, whose coroutine `Mutex` guards the
/// same three transitions.
final class Generation: Sendable {
  private let lock = NSLock()
  nonisolated(unsafe) private var handle: OpaquePointer?
  nonisolated(unsafe) private var cancelled = false
  nonisolated(unsafe) private var freed = false

  /// Publishes the handle `pl_gen_start` returned, applying a cancel that arrived before it.
  func publish(_ value: OpaquePointer) {
    lock.lock()
    defer { lock.unlock() }
    handle = value
    if cancelled { pl_gen_cancel(value) }
  }

  func requestCancel() {
    lock.lock()
    defer { lock.unlock() }
    cancelled = true
    if let handle, !freed { pl_gen_cancel(handle) }
  }

  var cancelRequested: Bool {
    lock.lock()
    defer { lock.unlock() }
    return cancelled
  }

  func free() {
    lock.lock()
    defer { lock.unlock() }
    if let handle, !freed {
      freed = true
      pl_gen_free(handle)
    }
  }
}
