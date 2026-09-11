import Foundation
import PizcoKotlin

/// The events of one run, pulled one at a time.
///
/// There is no buffer on the Swift side and none is needed: the facade holds a bounded channel of
/// 64 events, and `next()` takes the next one straight out of it. Consuming slowly applies
/// backpressure to the run; consuming too slowly detaches the stream, which is reported on the
/// outcome as `sinkDetached` and never fails the run.
///
/// Leaving the stream is not cancelling. A consumer that stops early should call `release()` (or
/// let its task be cancelled, which does it) to free the buffer; the run continues and `outcome`
/// still returns. To end the run, call `Session.cancel(_:)`.
public struct RunStream: AsyncSequence, Sendable {
  public typealias Element = Event

  let handle: KotlinRef<KRunHandle>

  init(_ handle: KRunHandle) { self.handle = KotlinRef(handle) }

  /// The run id, or nil if the run was cancelled or refused before core assigned one.
  public var runId: String? { handle.value.runId }

  /// The terminal outcome, however many events were consumed. It never throws: cancellation and
  /// closure are outcomes, not errors (spec §2.2).
  public var outcome: RunOutcome {
    get async {
      await awaitRunOutcome(handle)
    }
  }

  /// Stops event delivery and drops what is buffered, without cancelling the run. Idempotent.
  public func release() { handle.value.releaseEvents() }

  /// Cancels the run. Idempotent; a run that already finished keeps its outcome.
  public func cancel() { handle.value.cancel() }

  public func makeAsyncIterator() -> Iterator { Iterator(handle) }

  public final class Iterator: AsyncIteratorProtocol {
    private let handle: KotlinRef<KRunHandle>
    private var done = false

    init(_ handle: KotlinRef<KRunHandle>) { self.handle = handle }

    /// Best effort only: an iterator dropped without being drained releases the buffer when it is
    /// deinitialised, which is whenever ARC gets to it. A consumer that stops early and wants the
    /// buffer freed at a known moment calls `RunStream.release()`.
    deinit {
      if !done { handle.value.releaseEvents() }
    }

    public func next() async throws -> Event? {
      if done { return nil }
      if Task.isCancelled {
        done = true
        handle.value.releaseEvents()
        return nil
      }
      let handle = self.handle
      let next: KEvent?
      do {
        next = try await withTaskCancellationHandler {
          try await handle.value.nextEvent()
        } onCancel: {
          handle.value.releaseEvents()
        }
      } catch {
        // A Kotlin `CancellationException` arrives as an `NSError`; it means the stream ended,
        // not that the consumer should see a failure. The outcome is still on the handle.
        guard isKotlinCancellation(error) else {
          done = true
          throw error
        }
        done = true
        return nil
      }
      guard let next else {
        done = true
        return nil
      }
      let event = Event.from(next)
      // `RUN_FINISHED` is the last event the facade ever yields.
      if case .runFinished = event.kind { done = true }
      return event
    }
  }
}

/// Awaits a run's outcome, turning a Kotlin cancellation into the outcome it stands for.
///
/// `RunHandle.await()` reports `CANCELLED` and `CLOSED` as outcomes, so a thrown Kotlin
/// `CancellationException` means the deferred itself was cancelled. One retry covers the race in
/// which the outcome is published a moment later; after that the run is reported as cancelled,
/// which is the only thing it can be.
func awaitRunOutcome(_ handle: KotlinRef<KRunHandle>) async -> RunOutcome {
  var unexpected: (any Error)?
  for _ in 0..<2 {
    do {
      return RunOutcome.from(try await handle.value.`await`())
    } catch {
      guard isKotlinCancellation(error) else {
        unexpected = error
        break
      }
    }
  }
  return RunOutcome(
    result: unexpected.map {
      .failed(RunFailure(code: "host_bridge_error", message: String(describing: $0)))
    } ?? .cancelled,
    runId: handle.value.runId,
    usage: nil,
    hostCallbackFailure: nil,
    sinkDetached: nil,
    lateCompletions: 0
  )
}
