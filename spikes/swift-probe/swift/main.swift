import Foundation
import PizcoProbe

/// Process exit codes the run script propagates: 0 success, 1 assertion failure, 2 timeout.
enum ProbeExit: Int32 {
    case ok = 0
    case assertionFailed = 1
    case timedOut = 2
}

struct TimedOut: Error {}

/// A one-shot main-actor mailbox for a Kotlin callback.
///
/// It exists because the framework's exported classes are not `Sendable` (Kotlin/Native emits no
/// `Sendable` conformance), so under Swift 6 strict concurrency a `ProbeResult` cannot be captured
/// by an `@Sendable` closure or handed to a `CheckedContinuation<ProbeResult, _>`, which is itself
/// `Sendable` only when its value is. Keeping the value main-actor-confined and waiting on a
/// `Void` continuation sidesteps that without weakening the checking.
@MainActor
final class Slot<T> {
    private var value: T?
    private var expired = false
    private var waiter: CheckedContinuation<Void, Never>?

    func fill(_ newValue: T) {
        guard value == nil, !expired else { return }
        value = newValue
        wake()
    }

    private func expire() {
        guard value == nil, !expired else { return }
        expired = true
        wake()
    }

    private func wake() {
        let waiting = waiter
        waiter = nil
        waiting?.resume()
    }

    /// Waits for the callback, racing a timeout `Task`. Nothing blocks the main queue — a
    /// `DispatchSemaphore.wait()` here would deadlock the Kotlin `MainScope` callback it waits for.
    func take(timeout seconds: Double) async throws -> T {
        let timer = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            self?.expire()
        }
        defer { timer.cancel() }
        if value == nil && !expired {
            await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
                waiter = continuation
            }
        }
        guard let value else { throw TimedOut() }
        return value
    }
}

@main
struct Probe {
    @MainActor
    static func main() async {
        let session = ProbeSession()
        let stderr = FileHandle.standardError

        do {
            // The wrapper has already flattened `Either<StoreFailure, SessionSnapshot>` into an
            // optional message, and the `suspend fun` into a callback.
            let openSlot = Slot<String?>()
            session.open { error in MainActor.assumeIsolated { openSlot.fill(error) } }
            if let openError = try await openSlot.take(timeout: 10) {
                stderr.write(Data("probe: open failed: \(openError)\n".utf8))
                session.close()
                exit(ProbeExit.assertionFailed.rawValue)
            }

            let sendSlot = Slot<ProbeResult>()
            session.send(text: "hi") { result in MainActor.assumeIsolated { sendSlot.fill(result) } }
            let result = try await sendSlot.take(timeout: 10)
            print("probe: kind=\(result.kind) text=\(result.text) toolCalls=\(result.toolCalls)")

            var failures: [String] = []
            if result.kind != "completed" {
                failures.append("kind: expected completed, got \(result.kind)")
            }
            if result.text != "Done!" {
                failures.append("text: expected Done!, got \(result.text)")
            }
            if result.toolCalls != 1 {
                failures.append("toolCalls: expected 1, got \(result.toolCalls)")
            }

            session.close()

            guard failures.isEmpty else {
                for failure in failures { stderr.write(Data("probe: \(failure)\n".utf8)) }
                exit(ProbeExit.assertionFailed.rawValue)
            }
            print("probe: OK")
            exit(ProbeExit.ok.rawValue)
        } catch {
            stderr.write(Data("probe: timed out after 10s\n".utf8))
            session.close()
            exit(ProbeExit.timedOut.rawValue)
        }
    }
}
