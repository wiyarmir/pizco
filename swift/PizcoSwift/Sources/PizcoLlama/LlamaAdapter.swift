import Foundation
import PizcoKotlin
import PizcoLlamaC
import PizcoSwift

//
//  LlamaAdapter.swift — the `PizcoModelAdapter` over one `LlamaEngine`.
//
//  The protocol is not reimplemented here. `LlamaBridge` in the Kotlin framework is the same
//  `LlamaProtocol` the JVM and Android adapters call, so the prompt shape, the GBNF grammar, the
//  envelope decoder and the incremental extractor are one implementation with one fixture suite
//  (design §3.3). What is Swift is the marshalling and the generation loop's shape, and that shape
//  mirrors the Kotlin `LlamaAdapter` decision for decision: non-queuing admission, a cancel that
//  raises the shim's flag and then *awaits the native loop's exit*, and §2.1's mapping of a
//  repairable envelope violation onto a completion rather than a failure.
//

/// The `ModelFailure` codes the bindings report, identical to Kotlin's `LlamaCodes` so the JVM
/// adapter, this adapter and the evaluation grader name the same thing with the same string.
public enum LlamaCodes {
  /// A generation is already admitted; this engine serves one at a time.
  public static let busy = "llama_busy"
  /// The rendered prompt does not fit in `n_ctx - maxOutputTokens`.
  public static let contextOverflow = "llama_context_overflow"
  /// The run's remaining wall time elapsed during generation.
  public static let deadline = "llama_deadline"
  /// The engine reported a native error.
  public static let nativeError = "llama_native_error"
}

/// What the adapter rejected, and what each generation's decode loop did.
///
/// Core repairs an invalid envelope from the finish reason alone; the reason *why* it was invalid is
/// not part of `ModelResponse`, and the evaluation grader needs it to tell a grammar violation from
/// a truncation. Append-only and thread-safe, per adapter, per design §2.1 and R-174.
public final class LlamaDiagnostics: Sendable {

  /// `output` is the engine's own output, trimmed to 2000 characters.
  public struct Rejection: Sendable, Equatable {
    public let reason: String
    public let output: String
  }

  /// Why one generation's decode loop left, as the shim decided it (R-225).
  ///
  /// `deadline` and `cancelledByHost` are the distinction the shim exists to make: the adapter
  /// raises the shim's cancel flag for a cancellation the host asked for **and** for the one core's
  /// own wall-deadline timer produces when the run's budget runs out, so the flag alone cannot say
  /// which happened. The generation's own deadline can, and the shim tests it first.
  public enum StopCause: String, Sendable, Equatable {
    /// The model emitted an end-of-generation token.
    case eos = "EOS"
    /// `maxOutputTokens`, or the context, was reached.
    case length = "LENGTH"
    /// The generation's own wall deadline had passed. Nobody's cancellation; a budget.
    case deadline = "DEADLINE"
    /// Cancellation was requested while the generation still had wall budget left.
    case cancelledByHost = "CANCELLED_BY_HOST"

    static func of(_ stopReason: Int32) -> StopCause {
      switch stopReason {
      case PL_STOP_LENGTH: return .length
      case PL_STOP_DEADLINE: return .deadline
      case PL_STOP_CANCELLED: return .cancelledByHost
      default: return .eos
      }
    }
  }

  /// What one generation's decode loop did, in the terms design §6.4 measures.
  ///
  /// - `firstTokenNanos`: generate start (the adapter's own entry, before the request is prepared
  ///   or the prompt rendered) to the return of the first `pl_gen_step`, which is prompt processing
  ///   plus the first sampled token.
  /// - `decodeNanos`: that first step's return to the loop's exit — decode wall time, excluding
  ///   prompt processing, which is what a decode rate divides `tokensGenerated` by.
  /// - `stop`: why the loop left, the shim's own verdict.
  public struct GenerationStats: Sendable, Equatable {
    public let promptTokens: Int32
    public let tokensGenerated: Int
    public let firstTokenNanos: Int64?
    public let decodeNanos: Int64?
    public let stop: StopCause

    /// The loop left because a cancellation was **asked for**, so the figures describe a partial
    /// generation.
    ///
    /// A generation that ran out of the run's wall budget is `.deadline` and is **not** cancelled:
    /// reading it as one turned every budget exhaustion into an engine that looked cancelled, which
    /// is the defect R-225 names.
    public var cancelled: Bool { stop == .cancelledByHost }
  }

  private let lock = NSLock()
  nonisolated(unsafe) private var recorded: [Rejection] = []
  nonisolated(unsafe) private var recordedGenerations: [GenerationStats] = []
  nonisolated(unsafe) private var firstTokenCount = 0
  nonisolated(unsafe) private var waiters:
    [(id: UUID, ordinal: Int, continuation: CheckedContinuation<Void, Never>)] = []

  public init() {}

  /// How many generations of this adapter have returned their **first sampled native token**
  /// (design §6.3's `after_first_native_token` trigger).
  ///
  /// It is raised inside the decode loop, at the return of the first `pl_gen_step`, before any
  /// envelope has been parsed and whatever the envelope turns out to be: a `call` or an `ask_user`
  /// response never produces a text delta, so a host that waits for visible text is not waiting for
  /// native progress at all. The count is generation-scoped — a host awaits `>= n` for the n-th
  /// generation of this adapter — which needs no buffering, no replay and no subscription race.
  public var firstTokens: Int {
    lock.lock()
    defer { lock.unlock() }
    return firstTokenCount
  }

  /// Suspends until the `ordinal`-th generation of this adapter has sampled its first native
  /// token. Returns at once when it already has, so there is no race with starting the wait.
  ///
  /// Cancelling the calling task ends the wait too, so a host can bound it by racing it against a
  /// deadline instead of polling `firstTokens` (R-207). Read `firstTokens` afterwards to tell the
  /// two apart: the wait ending is not by itself the token arriving.
  public func awaitFirstToken(ordinal: Int = 1) async {
    let id = UUID()
    await withTaskCancellationHandler {
      await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
        lock.lock()
        if firstTokenCount >= ordinal || Task.isCancelled {
          lock.unlock()
          continuation.resume()
          return
        }
        waiters.append((id, ordinal, continuation))
        lock.unlock()
      }
    } onCancel: {
      release { $0.id == id }
    }
  }

  func recordFirstToken() {
    lock.lock()
    firstTokenCount += 1
    let count = firstTokenCount
    lock.unlock()
    release { $0.ordinal <= count }
  }

  /// Resumes and removes every waiter the predicate matches, outside the lock.
  private func release(_ matches: (_ waiter: (id: UUID, ordinal: Int, continuation: CheckedContinuation<Void, Never>)) -> Bool) {
    lock.lock()
    let ready = waiters.filter(matches)
    waiters.removeAll(where: matches)
    lock.unlock()
    for waiter in ready { waiter.continuation.resume() }
  }

  public func rejections() -> [Rejection] {
    lock.lock()
    defer { lock.unlock() }
    return recorded
  }

  /// Every generation this adapter ran, oldest first.
  public func generations() -> [GenerationStats] {
    lock.lock()
    defer { lock.unlock() }
    return recordedGenerations
  }

  /// The most recent generation's statistics, or nil before the first one finished its loop.
  public var lastGeneration: GenerationStats? { generations().last }

  func record(reason: String, output: String) {
    lock.lock()
    defer { lock.unlock() }
    recorded.append(Rejection(reason: reason, output: String(output.prefix(2000))))
  }

  func record(_ stats: GenerationStats) {
    lock.lock()
    defer { lock.unlock() }
    recordedGenerations.append(stats)
  }
}

/// Inference over one `LlamaEngine`.
///
/// Build one with `LlamaEngine.adapter(constrained:sampling:)` and hand `modelAdapter()` to a
/// `Session`. The engine is caller-owned and outlives the adapter; nothing here closes it.
public final class LlamaAdapter: PizcoModelAdapter {

  private let engine: LlamaEngine
  private let constrained: Bool
  private let sampling: LlamaSampling

  /// The decode reasons behind this adapter's `LENGTH` and `ERROR` completions, and the
  /// per-generation statistics design §6.4 measures.
  public let diagnostics = LlamaDiagnostics()

  /// `llama:<model sha-256 prefix 12>:<constrained|unconstrained>`.
  public let identity: String

  init(engine: LlamaEngine, constrained: Bool, sampling: LlamaSampling) {
    self.engine = engine
    self.constrained = constrained
    self.sampling = sampling
    identity =
      "llama:\(engine.modelDigest.prefix(12)):\(constrained ? "constrained" : "unconstrained")"
  }

  /// This adapter as a `Session` takes it. Reserves no tool names: the action envelope carries
  /// `ask_user` itself, so no tool stands in for it.
  public func modelAdapter() -> ModelAdapter {
    ModelAdapter.host(
      self,
      identity: identity,
      structuredActions: true,
      streaming: true,
      reservedToolNames: [])
  }

  public func generate(_ request: HostModelRequest, emitter: any Emitter) async {
    // Generate start, as design §6.4 defines it: the adapter's own entry, before the request is
    // prepared or the prompt rendered. Every timing below is relative to it, and it is the shim's
    // own clock so the deadline is built in the epoch the shim compares against.
    let startedAt = pl_now_ns()
    let hostRequestJson = request.raw.jsonString
    let answer = KLlamaBridge.shared.prepare(
      hostRequestJson: hostRequestJson, constrained: constrained)
    guard let prepared = PreparedRequest(bridgeAnswer: answer) else {
      _ = await emitter.fail(
        code: LlamaCodes.nativeError,
        message: "the request could not be prepared: \(answer)",
        retryable: false)
      return
    }

    let generation = Generation()
    switch await engine.admit(generation) {
    case .busy:
      _ = await emitter.fail(
        code: LlamaCodes.busy, message: "a generation is already admitted", retryable: true)
      return
    case .closed:
      _ = await emitter.fail(
        code: LlamaCodes.nativeError, message: "the engine is closed", retryable: false)
      return
    case .admitted:
      break
    }

    let handle = await engine.handle
    let config = engine.config
    let sampling = self.sampling
    let diagnostics = self.diagnostics
    let (stream, continuation) = AsyncStream<LoopEvent>.makeStream()
    // Detached, not a child: the loop is blocking native code and must be left alone to leave on
    // its own when cancelled, rather than being abandoned with the native context still live.
    let loop = Task.detached(priority: .userInitiated) {
      LlamaAdapter.run(
        engine: handle.pointer,
        prepared: prepared,
        hostRequestJson: hostRequestJson,
        generation: generation,
        config: config,
        sampling: sampling,
        diagnostics: diagnostics,
        startedAt: startedAt
      ) { continuation.yield($0) }
      continuation.finish()
    }

    await withTaskCancellationHandler {
      for await event in stream {
        switch event {
        case .delta(let text):
          _ = await emitter.textDelta(text)
        case .completeRaw(let json):
          _ = await emitter.completeRaw(json)
        case .failure(let code, let message, let retryable):
          _ = await emitter.fail(code: code, message: message, retryable: retryable)
        }
        // A cancelled generation has no terminal emission: the run is being cancelled around it,
        // exactly as the Kotlin flow completes without one.
        if Task.isCancelled { break }
      }
    } onCancel: {
      generation.requestCancel()
    }

    // Reached on cancellation as well as on normal completion. Waiting for the native loop is the
    // whole point: this must not return while the shim still holds the context.
    await loop.value
    await engine.release(generation)
  }

  // MARK: - The decode loop

  enum LoopEvent: Sendable {
    case delta(String)
    case completeRaw(String)
    case failure(code: String, message: String, retryable: Bool)
  }

  /// llama.cpp's own piece buffer is 512 bytes; no token piece exceeds it.
  private static let pieceBytes = 512

  private static func run(
    engine: OpaquePointer,
    prepared: PreparedRequest,
    hostRequestJson: String,
    generation: Generation,
    config: LlamaConfig,
    sampling: LlamaSampling,
    diagnostics: LlamaDiagnostics,
    startedAt: Int64,
    emit: (LoopEvent) -> Void
  ) {
    defer { generation.free() }

    guard let rendered = render(engine: engine, messages: prepared.messages) else {
      emit(.failure(
        code: LlamaCodes.nativeError,
        message: "the chat template did not render",
        retryable: false))
      return
    }
    let prompt = String(decoding: rendered, as: UTF8.self) + config.thinkingSuppressionPrefix

    // Anchored at the adapter's own entry, not here: `remainingMillis` is what remained of the
    // run's wall budget when core handed the request over, and the prepare and render that follow
    // are spent inside that budget. Anchoring after them displaced the shim's deadline past core's
    // own wall-deadline timer, so the shim's deadline could never fire first and PL_STOP_DEADLINE
    // was unreachable in an agentic run (R-225).
    let deadline = prepared.remainingMillis.map { startedAt + $0 * 1_000_000 } ?? 0
    var started: OpaquePointer?
    let code = start(
      engine: engine,
      prompt: prompt,
      grammar: prepared.grammar,
      maxTokens: prepared.maxOutputTokens,
      deadline: deadline,
      sampling: sampling,
      into: &started)
    guard code == PL_OK, let gen = started else {
      emit(startFailure(code))
      return
    }
    generation.publish(gen)

    let extractor = KLlamaExtractor()
    var assembler = Utf8Assembler()
    var output = ""
    var piece = [UInt8](repeating: 0, count: pieceBytes)
    var firstTokenAt: Int64 = 0
    var tokens = 0
    var failure: LoopEvent?

    while true {
      var length = Int32(pieceBytes)
      let step = piece.withUnsafeMutableBufferPointer { buffer in
        buffer.baseAddress!.withMemoryRebound(to: CChar.self, capacity: pieceBytes) {
          pl_gen_step(gen, $0, &length)
        }
      }
      if step == 0 { break }
      if step < 0 {
        failure = .failure(
          code: LlamaCodes.nativeError,
          message: "pl_gen_step returned \(step)",
          retryable: false)
        break
      }
      // One returned step is one sampled token; the first also processed the prompt.
      if firstTokenAt == 0 {
        firstTokenAt = pl_now_ns()
        // Native progress, announced where it happens: this is the only moment the shim has
        // actually decoded something, and it is what design §6.3's cancellation trigger names.
        diagnostics.recordFirstToken()
      }
      tokens += 1
      // length == 0 is a token that rendered as nothing, not the end of the stream.
      if length > 0 {
        emitText(assembler.feed(piece[0..<Int(length)]), &output, extractor, emit)
      }
    }

    // Recorded on every exit, including the error break above and a cancelled loop: a record that
    // says nothing about a generation that happened would be the wrong kind of silence.
    diagnostics.record(
      LlamaDiagnostics.GenerationStats(
        promptTokens: pl_gen_prompt_tokens(gen),
        tokensGenerated: tokens,
        firstTokenNanos: firstTokenAt == 0 ? nil : firstTokenAt - startedAt,
        decodeNanos: firstTokenAt == 0 ? nil : pl_now_ns() - firstTokenAt,
        stop: LlamaDiagnostics.StopCause.of(pl_gen_stop_reason(gen))))

    if let failure {
      emit(failure)
      return
    }
    emitText(assembler.finish(), &output, extractor, emit)
    _ = extractor.finish()

    let reason = pl_gen_stop_reason(gen)
    if reason == PL_STOP_CANCELLED || generation.cancelRequested { return }
    if reason == PL_STOP_DEADLINE {
      emit(.failure(
        code: LlamaCodes.deadline,
        message: "the run's remaining wall time elapsed",
        retryable: false))
      return
    }
    emit(terminal(
      output: output,
      hostRequestJson: hostRequestJson,
      stoppedOnLength: reason == PL_STOP_LENGTH,
      diagnostics: diagnostics))
  }

  private static func emitText(
    _ text: String,
    _ output: inout String,
    _ extractor: KLlamaExtractor,
    _ emit: (LoopEvent) -> Void
  ) {
    if text.isEmpty { return }
    output += text
    if let visible = extractor.feed(text: text) { emit(.delta(visible)) }
  }

  /// The §2.1 mapping: a repairable envelope violation is a completion, never a failure. Core
  /// repairs it through its own budgeted loop from the finish reason; the reason is recorded on the
  /// diagnostics, which is the only place it survives.
  private static func terminal(
    output: String,
    hostRequestJson: String,
    stoppedOnLength: Bool,
    diagnostics: LlamaDiagnostics
  ) -> LoopEvent {
    let answer = KLlamaBridge.shared.decode(
      output: output, hostRequestJson: hostRequestJson, stoppedOnLength: stoppedOnLength)
    guard let value = try? JSONValue(jsonString: answer) else {
      return .failure(
        code: LlamaCodes.nativeError,
        message: "the bridge did not answer with JSON: \(answer)",
        retryable: false)
    }
    if let response = value["response"] {
      return .completeRaw(response.jsonString)
    }
    if let reason = value["truncated"]?.stringValue {
      diagnostics.record(reason: reason, output: output)
      return .completeRaw(ModelResponse(text: "", finishReason: .length).json)
    }
    if let reason = value["invalid"]?.stringValue {
      diagnostics.record(reason: reason, output: output)
      return .completeRaw(ModelResponse(text: "", finishReason: .error).json)
    }
    return .failure(
      code: LlamaCodes.nativeError,
      message: "the bridge answered \(answer)",
      retryable: false)
  }

  private static func startFailure(_ code: Int32) -> LoopEvent {
    switch code {
    case PL_E_BUSY:
      return .failure(
        code: LlamaCodes.busy, message: "the shim is already generating", retryable: true)
    case PL_E_CONTEXT_OVERFLOW:
      return .failure(
        code: LlamaCodes.contextOverflow,
        message: "the rendered prompt does not fit in n_ctx minus maxOutputTokens",
        retryable: false)
    case PL_E_GRAMMAR:
      return .failure(
        code: LlamaCodes.nativeError, message: "llama.cpp rejected the grammar", retryable: false)
    default:
      return .failure(
        code: LlamaCodes.nativeError,
        message: "pl_gen_start returned \(code)",
        retryable: false)
    }
  }

  // MARK: - The C ABI

  /// The rendered prompt's UTF-8 bytes, not NUL-terminated, or nil when the shim could not render.
  private static func render(
    engine: OpaquePointer,
    messages: [PreparedRequest.Message]
  ) -> [UInt8]? {
    // `strdup`ed rather than nested `withCString` calls: the message count is the conversation's,
    // and one closure per message is not something that can be written.
    let owned = messages.flatMap { [strdup($0.role), strdup($0.content)] }
    defer { owned.forEach { free($0) } }
    var roles: [UnsafePointer<CChar>?] = stride(from: 0, to: owned.count, by: 2).map {
      UnsafePointer(owned[$0])
    }
    var contents: [UnsafePointer<CChar>?] = stride(from: 1, to: owned.count, by: 2).map {
      UnsafePointer(owned[$0])
    }
    let count = Int32(messages.count)

    func apply(_ buffer: UnsafeMutablePointer<CChar>?, _ length: inout Int32) -> Int32 {
      roles.withUnsafeMutableBufferPointer { roleArgument in
        contents.withUnsafeMutableBufferPointer { contentArgument in
          pl_render(
            engine, roleArgument.baseAddress, contentArgument.baseAddress, count, buffer, &length)
        }
      }
    }

    // Asked with a zero-length buffer first: the shim then reports the capacity the rendering
    // needs, which is the only way to size it without guessing.
    var length: Int32 = 0
    guard apply(nil, &length) == PL_E_BUFFER_TOO_SMALL, length > 0 else { return nil }
    var rendered = [UInt8](repeating: 0, count: Int(length))
    let capacity = Int(length)
    let written = rendered.withUnsafeMutableBufferPointer { buffer in
      buffer.baseAddress!.withMemoryRebound(to: CChar.self, capacity: capacity) {
        apply($0, &length)
      }
    }
    guard written == PL_OK else { return nil }
    return Array(rendered[0..<Int(length)])
  }

  private static func start(
    engine: OpaquePointer,
    prompt: String,
    grammar: String?,
    maxTokens: Int32,
    deadline: Int64,
    sampling: LlamaSampling,
    into out: inout OpaquePointer?
  ) -> Int32 {
    func withGrammar<R>(_ body: (UnsafePointer<CChar>?) -> R) -> R {
      guard let grammar else { return body(nil) }
      return grammar.withCString { body($0) }
    }
    return prompt.withCString { promptPointer in
      withGrammar { grammarPointer in
        let params = pl_gen_params(
          prompt: promptPointer,
          grammar: grammarPointer,
          max_tokens: maxTokens,
          deadline_ns_monotonic: deadline,
          temperature: sampling.temperature,
          top_p: sampling.topP,
          seed: sampling.seed)
        return pl_gen_start(engine, params, &out)
      }
    }
  }
}

/// `LlamaBridge.prepare`'s answer, decoded. Nothing is rebuilt here: the fields are what the shared
/// Kotlin protocol produced, which is what `fixtures/prepare` records.
struct PreparedRequest: Sendable {
  struct Message: Sendable {
    let role: String
    let content: String
  }

  let messages: [Message]
  /// nil in unconstrained mode; nothing else differs between the two modes.
  let grammar: String?
  /// 0 means "whatever the context allows", which is what the shim reads.
  let maxOutputTokens: Int32
  /// Core's deadline as whole milliseconds, turned into a monotonic deadline at generate start.
  let remainingMillis: Int64?

  init?(bridgeAnswer: String) {
    guard let value = try? JSONValue(jsonString: bridgeAnswer),
      let prepared = value["prepared"],
      let rendered = prepared["messages"]?.arrayValue
    else { return nil }
    messages = rendered.compactMap { message in
      guard let role = message["role"]?.stringValue,
        let content = message["content"]?.stringValue
      else { return nil }
      return Message(role: role, content: content)
    }
    guard messages.count == rendered.count else { return nil }
    grammar = prepared["grammar"]?.stringValue
    maxOutputTokens = Int32(prepared["maxOutputTokens"]?.integerValue ?? 0)
    remainingMillis = prepared["remainingMillis"]?.integerValue
  }
}
