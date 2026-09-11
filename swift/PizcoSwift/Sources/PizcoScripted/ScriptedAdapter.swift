import Foundation
import PizcoSwift

/// One turn of a scripted conversation.
public enum ScriptedStep: Sendable, Equatable {
  /// Emits `deltas` in order, then completes. `finishReason` is `TOOL_CALLS` when `calls` is
  /// non-empty and `STOP` otherwise.
  case respond(text: String, calls: [ModelAction] = [], deltas: [String] = [])
  /// A terminal model failure. The run ends `.failed` with `model_error`.
  case fail(code: String, message: String)
  /// Completes with text the facade cannot decode.
  case malformed
  /// Emits nothing and waits to be cancelled.
  case hang
}

/// What a scripted run did, recorded for the assertions.
public actor ScriptedRecorder {
  private var steps: [ScriptedStep]
  private var cursor = 0

  /// Every request the facade handed the adapter, decoded.
  public private(set) var requests: [HostModelRequest] = []
  /// Emissions the facade accepted.
  public private(set) var accepted = 0
  /// The reason of every emission the facade refused, in order.
  public private(set) var rejections: [String] = []
  /// Generations that reached their end without being cancelled.
  public private(set) var finished = 0
  /// Generations whose task was cancelled.
  public private(set) var cancelled = 0

  init(steps: [ScriptedStep]) { self.steps = steps }

  public var stepsTaken: Int { cursor }

  func take(_ request: HostModelRequest) -> ScriptedStep? {
    requests.append(request)
    guard cursor < steps.count else { return nil }
    defer { cursor += 1 }
    return steps[cursor]
  }

  func record(_ result: EmitResult) {
    switch result {
    case .accepted: accepted += 1
    case .rejected(let reason): rejections.append(reason)
    }
  }

  func recordFinished() { finished += 1 }

  func recordCancelled() { cancelled += 1 }
}

/// A model adapter that answers from a script, so a consumer test is deterministic and needs no
/// server. It awaits every acknowledgement, which is what makes the facade's backpressure and its
/// emitter contract observable from Swift.
public final class ScriptedAdapter: PizcoModelAdapter {
  public let recorder: ScriptedRecorder

  public init(_ steps: [ScriptedStep]) {
    recorder = ScriptedRecorder(steps: steps)
  }

  /// The adapter as a `Session` takes it. Reserves nothing, so a registry may use any name.
  public func makeAdapter(
    identity: String = "scripted",
    reservedToolNames: [String] = []
  ) -> ModelAdapter {
    ModelAdapter.host(
      self, identity: identity, structuredActions: true, streaming: true,
      reservedToolNames: reservedToolNames)
  }

  public func generate(_ request: HostModelRequest, emitter: any Emitter) async {
    guard let step = await recorder.take(request) else {
      await emit(emitter.fail(code: "scripted_exhausted", message: "the script ran out", retryable: false))
      await recorder.recordFinished()
      return
    }
    switch step {
    case .respond(let text, let calls, let deltas):
      for delta in deltas {
        if Task.isCancelled { await recorder.recordCancelled(); return }
        await emit(emitter.textDelta(delta))
      }
      if Task.isCancelled { await recorder.recordCancelled(); return }
      await emit(
        emitter.complete(
          ModelResponse(
            text: text,
            actions: calls,
            finishReason: calls.isEmpty ? .stop : .toolCalls)))
    case .fail(let code, let message):
      await emit(emitter.fail(code: code, message: message, retryable: false))
    case .malformed:
      await emit(emitter.completeRaw("{\"text\": "))
    case .hang:
      // Sleeps until the facade cancels this task, which is what a cancellation test suspends on.
      while !Task.isCancelled {
        try? await Task.sleep(nanoseconds: 20_000_000)
      }
      await recorder.recordCancelled()
      return
    }
    if Task.isCancelled {
      await recorder.recordCancelled()
    } else {
      await recorder.recordFinished()
    }
  }

  private func emit(_ result: EmitResult) async {
    await recorder.record(result)
  }
}
