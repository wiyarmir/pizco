#if PERF

  import Foundation
  import PizcoSwift

  /// The model taken out of the bridged runtime cases: a Swift `PizcoModelAdapter` that answers from
  /// a fixed script at once, handed to core through `ModelAdapter.host` exactly as any Swift host's
  /// adapter is. What the cases measure is therefore core **plus** the Apple facade and the Swift
  /// bridge, which is why their figures carry the `bridged` prefix and are never compared with
  /// Android's core-only ones.
  ///
  /// It times itself: each generation's adapter time is the time spent deciding the response, up to
  /// the `complete` call. The `await` on the emitter is not adapter time — the emitter is the
  /// bridge into core, and its acknowledgement waits on the runtime's handling of the event — so it
  /// stays on the harness side of the subtraction, as Android's `TimedAdapter` keeps the runtime's
  /// handling of events outside the adapter's clock.
  final class ScriptedHostAdapter: PizcoModelAdapter {
    enum Script: Sendable {
      /// Every generation answers `text` and stops.
      case text(String)
      /// One call of the READ tool `toolName` per generation, with empty arguments, until the
      /// request holds `calls` tool results; then `text`. Decided from the request alone, so the
      /// adapter holds no cursor.
      case readCallsThenText(calls: Int, toolName: String, text: String)
    }

    private let script: Script
    private let timings: AsyncStream<Int64>.Continuation
    private let recorded: AsyncStream<Int64>

    init(_ script: Script) {
      self.script = script
      (recorded, timings) = AsyncStream<Int64>.makeStream()
    }

    /// The adapter as a `Session` takes it. Build it once and keep it for the session's lifetime.
    func makeAdapter() -> ModelAdapter {
      ModelAdapter.host(self, identity: "perf-scripted")
    }

    func generate(_ request: HostModelRequest, emitter: any Emitter) async {
      let started = ContinuousClock.now
      let response = respond(to: request)
      timings.yield((ContinuousClock.now - started).nanoseconds)
      _ = await emitter.complete(response)
    }

    /// Ends the recording and returns each generation's adapter time in nanoseconds, in order.
    /// Its count is the number of requests the facade handed this adapter.
    func finish() async -> [Int64] {
      timings.finish()
      var out: [Int64] = []
      for await nanos in recorded { out.append(nanos) }
      return out
    }

    private func respond(to request: HostModelRequest) -> ModelResponse {
      switch script {
      case .text(let text):
        return ModelResponse(text: text, finishReason: .stop)
      case .readCallsThenText(let calls, let toolName, let text):
        let made = request.messages.filter { $0["type"]?.stringValue == "tool_result" }.count
        guard made < calls else { return ModelResponse(text: text, finishReason: .stop) }
        return ModelResponse(
          text: "",
          actions: [ModelAction(id: "call-\(made)", toolName: toolName, arguments: .object([:]))],
          finishReason: .toolCalls)
      }
    }
  }

#endif
