import Foundation
import PizcoKotlin

//
//  Bridges.swift — Swift objects the Kotlin facade calls.
//
//  ## Cancellation, both ways
//
//  *Kotlin cancels Swift.* Every host call follows the facade's handshake: `start…` returns
//  promptly with a `HostCancelToken`, and the answer arrives later through a completion object.
//  Each bridge runs the Swift work in a `Task` and hands back a token whose `cancel()` cancels
//  that task. The facade guarantees the token is cancelled at most once and that a completion
//  arriving after a cancellation is counted, not delivered.
//
//  *Swift cancels Kotlin.* `Session.cancel(stream)` and `RunHandle.cancel()` cancel the run's
//  coroutine, which cancels every host call under it, which cancels these tasks.
//
//  ## Sendability
//
//  A Kotlin/Native object imported through the Objective-C export is not `Sendable`, and marking
//  one `@unchecked Sendable` would claim something about every use of the type. Instead each
//  bridge keeps its Kotlin object behind a `nonisolated(unsafe)` stored property of a class that
//  *is* `Sendable`, and reaches it either immutably (the object is a Kotlin object with no Swift
//  state, safe to call from any thread — that is the facade's own contract) or under the
//  `NSLock` in `OnceBox`, which also gives the "complete exactly once" the handshake needs.
//

/// Holds a value until someone takes it, then holds nothing. The lock makes "exactly once" real:
/// a completion delivered by two racing paths is delivered by the first one only.
final class OnceBox<Value>: Sendable {
  private let lock = NSLock()
  nonisolated(unsafe) private var stored: Value?

  init(_ value: Value) {
    nonisolated(unsafe) let value = value
    stored = value
  }

  func take() -> Value? {
    lock.lock()
    defer { lock.unlock() }
    let value = stored
    stored = nil
    return value
  }
}

/// Immutable holder for a Kotlin object that is safe to call from any thread.
///
/// `Value` is constrained to a class because the only things held here are Kotlin/Native objects
/// imported through the Objective-C export: a `RunHandle` (`RunStream`), a `ModelAdapterHandle`
/// and its bridge (`ModelAdapter`), and a `ModelEmitter` (`KotlinEmitter`). The facade documents
/// each of those as callable from any thread — they are atomics and channels underneath — so
/// there is nothing to serialise and the reference is `let`. Anything that needs mutation goes in
/// `OnceBox` or `SendableSlot` instead, which have a lock.
final class KotlinRef<Value: AnyObject>: Sendable {
  nonisolated(unsafe) let value: Value

  init(_ value: Value) {
    nonisolated(unsafe) let value = value
    self.value = value
  }
}

/// The token the facade cancels. Cancelling a `Task` is idempotent.
final class SwiftCancelToken: NSObject, KHostCancelToken {
  private let task: Task<Void, Never>

  init(_ task: Task<Void, Never>) { self.task = task }

  func cancel() { task.cancel() }
}

// MARK: - Tools

final class ToolHandlerBridge: NSObject, KToolHandler {
  private let tool: any PizcoTool

  init(_ tool: any PizcoTool) { self.tool = tool }

  func validate(inputJson: String) -> KValidationOutcome {
    guard let input = try? JSONValue(jsonString: inputJson) else {
      return KValidationOutcome(valid: false, message: "arguments are not JSON")
    }
    switch tool.validate(input) {
    case .valid: return KValidationOutcome(valid: true, message: nil)
    case .invalid(let message): return KValidationOutcome(valid: false, message: message)
    }
  }

  func operationKey(inputJson: String) -> String? {
    guard let input = try? JSONValue(jsonString: inputJson) else { return nil }
    return tool.operationKey(input)
  }

  func start(
    inputJson: String,
    context: KToolContext,
    completion: any KToolCompletion
  ) -> (any KHostCancelToken)? {
    let once = OnceBox(completion)
    let swiftContext = ToolContext(
      sessionId: context.sessionId,
      runId: context.runId,
      actionId: context.actionId,
      idempotencyKey: context.idempotencyKey,
      remainingTurns: Int(context.remainingTurns),
      remainingToolCalls: Int(context.remainingToolCalls),
      remainingWallMillis: context.remainingWallMillis
    )
    let input = try? JSONValue(jsonString: inputJson)
    let tool = self.tool
    let task = Task {
      guard let input else {
        once.take()?.fail(
          code: "host_error", message: "arguments are not JSON", retry: KRetryHint.never)
        return
      }
      do {
        let output = try await tool.execute(input, context: swiftContext)
        once.take()?.succeed(outputJson: output.jsonString)
      } catch is CancellationError {
        once.take()?.cancelled()
      } catch let error as ToolError {
        switch error {
        case .failure(let code, let message, let retry):
          once.take()?.fail(code: code, message: message, retry: retry.kotlin)
        case .uncertain(let message):
          once.take()?.uncertain(message: message)
        }
      } catch {
        once.take()?.fail(
          code: "host_error", message: String(describing: error), retry: KRetryHint.never)
      }
    }
    return SwiftCancelToken(task)
  }
}

// MARK: - Session store

final class SessionStoreBridge: NSObject, KSessionStoreHandler {
  private let store: any PizcoSessionStore

  init(_ store: any PizcoSessionStore) { self.store = store }

  func startLoad(
    sessionId: String,
    completion: any KLoadCompletion
  ) -> (any KHostCancelToken)? {
    let once = OnceBox(completion)
    let store = self.store
    let task = Task {
      do {
        switch try await store.load(sessionId) {
        case .found(let revision, let stateJson):
          once.take()?.found(revision: revision, stateJson: stateJson)
        case .missing:
          once.take()?.missing()
        case .incompatibleFormat(let found, let expected):
          once.take()?.incompatibleFormat(found: Int32(found), expected: Int32(expected))
        }
      } catch is CancellationError {
        once.take()?.cancelled()
      } catch let failure as StoreFailure {
        once.take()?.io(message: failure.message)
      } catch {
        once.take()?.io(message: String(describing: error))
      }
    }
    return SwiftCancelToken(task)
  }

  func startCompareAndSet(
    sessionId: String,
    expectedRevision: KLong?,
    stateJson: String,
    completion: any KCasCompletion
  ) -> (any KHostCancelToken)? {
    let once = OnceBox(completion)
    let store = self.store
    let expected = expectedRevision?.int64Value
    let task = Task {
      do {
        switch try await store.compareAndSet(
          sessionId, expectedRevision: expected, state: stateJson)
        {
        case .stored(let newRevision):
          once.take()?.stored(newRevision: newRevision)
        case .conflict(let currentRevision, let currentStateJson):
          once.take()?.conflict(
            currentRevision: currentRevision.map { KLong(longLong: $0) },
            currentStateJson: currentStateJson)
        case .incompatibleFormat(let found, let expected):
          once.take()?.incompatibleFormat(found: Int32(found), expected: Int32(expected))
        }
      } catch is CancellationError {
        once.take()?.cancelled()
      } catch let failure as StoreFailure {
        once.take()?.io(message: failure.message)
      } catch {
        once.take()?.io(message: String(describing: error))
      }
    }
    return SwiftCancelToken(task)
  }
}

// MARK: - Images

final class ImageSourceBridge: NSObject, KImageSourceHandler {
  private let source: any ImageSource

  init(_ source: any ImageSource) { self.source = source }

  func startOpen(id: String, completion: any KImageOpenCompletion) -> (any KHostCancelToken)? {
    let once = OnceBox(completion)
    let source = self.source
    let task = Task {
      do {
        if let reader = try await source.open(id: id) {
          // Handed over even when this task was cancelled meanwhile: the facade then closes it.
          once.take()?.opened(reader: ImageReaderBridge(reader))
        } else {
          once.take()?.missing()
        }
      } catch is CancellationError {
        once.take()?.cancelled()
      } catch {
        once.take()?.io(message: String(describing: error))
      }
    }
    return SwiftCancelToken(task)
  }
}

/// One open Swift reader. Each `startRead` runs the read in a task the facade's token cancels;
/// `close` waits for the last read's task to end before it closes the reader, so a cancelled read
/// is never overlapped by its own reader's `close()`.
final class ImageReaderBridge: NSObject, KImageReaderHandler {
  private let reader: any ImageReader
  private let lastRead = SendableSlot<Task<Void, Never>>()

  init(_ reader: any ImageReader) { self.reader = reader }

  func startRead(maxBytes: Int64, completion: any KImageChunkCompletion) -> (any KHostCancelToken)?
  {
    let once = OnceBox(completion)
    let reader = self.reader
    let task = Task {
      do {
        if let data = try await reader.read(maxBytes: Int(maxBytes)) {
          once.take()?.chunk(data: data)
        } else {
          once.take()?.end()
        }
      } catch is CancellationError {
        once.take()?.cancelled()
      } catch {
        once.take()?.io(message: String(describing: error))
      }
    }
    lastRead.put(task)
    return SwiftCancelToken(task)
  }

  func close() {
    let reader = self.reader
    let read = lastRead.take()
    Task {
      await read?.value
      await reader.close()
    }
  }
}

// MARK: - Policy

final class PolicyBridge: NSObject, KPolicyHandler {
  private let policy: any PizcoPolicy

  init(_ policy: any PizcoPolicy) { self.policy = policy }

  func allowedTools(
    sessionId: String,
    runId: String,
    turn: Int32,
    registered: [String]
  ) -> [String] {
    policy.allowedTools(
      registered: registered,
      context: PolicyContext(sessionId: sessionId, runId: runId, turn: Int(turn)))
  }

  func startDecide(
    action: KActionToDecide,
    sessionId: String,
    runId: String,
    turn: Int32,
    completion: any KDecisionCompletion
  ) -> (any KHostCancelToken)? {
    let once = OnceBox(completion)
    let swiftAction = ActionToDecide(
      toolName: action.toolName,
      toolVersion: Int(action.toolVersion),
      kind: ToolKind.from(action.kind),
      argumentsJson: action.argumentsJson,
      operationKey: action.operationKey
    )
    let context = PolicyContext(sessionId: sessionId, runId: runId, turn: Int(turn))
    let policy = self.policy
    let task = Task {
      let decision = await policy.decide(swiftAction, context: context)
      if Task.isCancelled {
        once.take()?.cancelled()
        return
      }
      switch decision {
      case .allow: once.take()?.allow()
      case .deny(let reason): once.take()?.deny(reason: reason)
      case .requireConfirmation(let prompt, let ttl):
        once.take()?.requireConfirmation(
          prompt: prompt, ttlMillis: ttl.map { KLong(longLong: $0) })
      }
    }
    return SwiftCancelToken(task)
  }
}

// MARK: - Model adapter

/// One acknowledgement, resumed exactly once.
final class EmitAckBridge: NSObject, KEmitAck {
  private let once: OnceBox<CheckedContinuation<EmitResult, Never>>

  init(_ continuation: CheckedContinuation<EmitResult, Never>) {
    once = OnceBox(continuation)
  }

  func accepted() { once.take()?.resume(returning: .accepted) }

  func rejected(reason: String) { once.take()?.resume(returning: .rejected(reason: reason)) }
}

/// The Swift face of the facade's acknowledged emitter.
final class KotlinEmitter: Emitter {
  private let emitter: KotlinRef<any KModelEmitter>

  init(_ emitter: any KModelEmitter) { self.emitter = KotlinRef(emitter) }

  func textDelta(_ text: String) async -> EmitResult {
    await withCheckedContinuation { continuation in
      emitter.value.textDelta(text: text, ack: EmitAckBridge(continuation))
    }
  }

  func complete(_ response: ModelResponse) async -> EmitResult {
    await completeRaw(response.json)
  }

  func completeRaw(_ responseJson: String) async -> EmitResult {
    await withCheckedContinuation { continuation in
      emitter.value.complete(responseJson: responseJson, ack: EmitAckBridge(continuation))
    }
  }

  func fail(code: String, message: String, retryable: Bool) async -> EmitResult {
    await withCheckedContinuation { continuation in
      emitter.value.fail(
        code: code, message: message, retryable: retryable, ack: EmitAckBridge(continuation))
    }
  }

  func cancelled() async -> EmitResult {
    await withCheckedContinuation { continuation in
      emitter.value.cancelled(ack: EmitAckBridge(continuation))
    }
  }
}

final class ModelAdapterBridge: NSObject, KModelAdapterHandler {
  private let adapter: any PizcoModelAdapter

  init(_ adapter: any PizcoModelAdapter) { self.adapter = adapter }

  func startGenerate(
    requestJson: String,
    emitter: any KModelEmitter
  ) -> (any KHostCancelToken)? {
    let swiftEmitter = KotlinEmitter(emitter)
    let adapter = self.adapter
    let task = Task {
      guard let request = try? HostModelRequest(json: requestJson) else {
        _ = await swiftEmitter.fail(
          code: "host_error", message: "request JSON is not readable", retryable: false)
        return
      }
      await adapter.generate(request, emitter: swiftEmitter)
    }
    return SwiftCancelToken(task)
  }
}

// MARK: - Events and snapshots

/// Push delivery. `onEvent` must return promptly: the facade calls it one event at a time and a
/// sink that blocks its thread is detached, the run finishing without it.
final class EventSinkBridge: NSObject, KEventSink {
  private let onEvent: @Sendable (Event) -> Void

  init(_ onEvent: @escaping @Sendable (Event) -> Void) { self.onEvent = onEvent }

  func onEvent(event: KEvent) { onEvent(Event.from(event)) }
}

final class SnapshotObserverBridge: NSObject, KSnapshotObserver {
  private let onSnapshot: @Sendable (SessionSnapshot?) -> Void
  private let onFinished: @Sendable () -> Void

  init(
    onSnapshot: @escaping @Sendable (SessionSnapshot?) -> Void,
    onFinished: @escaping @Sendable () -> Void
  ) {
    self.onSnapshot = onSnapshot
    self.onFinished = onFinished
  }

  func onSnapshot(snapshot: KSessionSnapshot?) {
    onSnapshot(snapshot.map(SessionSnapshot.from))
  }

  func onCompleted() { onFinished() }
}

/// A slot filled after the fact, taken at most once. Same shape as `OnceBox`, without a value at
/// construction: an `AsyncStream`'s `onTermination` is installed before the subscription it must
/// cancel exists.
final class SendableSlot<Value>: Sendable {
  private let lock = NSLock()
  nonisolated(unsafe) private var stored: Value?

  func put(_ value: Value) {
    nonisolated(unsafe) let value = value
    lock.lock()
    defer { lock.unlock() }
    stored = value
  }

  func take() -> Value? {
    lock.lock()
    defer { lock.unlock() }
    let value = stored
    stored = nil
    return value
  }
}
