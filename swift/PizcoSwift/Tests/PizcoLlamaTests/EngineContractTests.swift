import Foundation
import PizcoSwift
import Testing

@testable import PizcoLlama

//
//  EngineContractTests.swift — the `PizcoLlama` engine against the real shim and the pinned model.
//
//  The C ABI has no injection seam: `pl_engine_open` loads a GGUF and `pl_gen_step` decodes on
//  Metal, and there is no fake to put underneath. The Kotlin adapter can be tested over a `Native`
//  fake because Kotlin's binding is an interface; the Swift one calls the functions directly, which
//  is the point — a second Swift indirection would be tested instead of the thing that ships.
//
//  So these run against the real engine, gated on `PIZCO_LLAMA_MODEL`:
//
//      PIZCO_LLAMA_MODEL=~/models/Qwen3-1.7B-Q4_K_M.gguf swift/PizcoSwift/build.sh
//
//  Without it every test here is **skipped**, never passed, and `LlamaEnv` prints the reason once.
//  They assert the contract, not the model: admission, close, cancellation reaching the native loop
//  and releasing it, context overflow, and the statistics each generation records. Nothing here
//  asserts on generated text.
//
//  macOS only. Nothing that links llama.cpp builds for the iOS Simulator (R-152), and `PizcoLlama`
//  is left out of the `PizcoSwift-Simulator` scheme for that reason.
//

enum LlamaEnv {
  static let modelPath = ProcessInfo.processInfo.environment["PIZCO_LLAMA_MODEL"]

  static let configured: Bool = {
    let ready = !(modelPath ?? "").isEmpty
    announce(ready)
    return ready
  }()

  private static let printed = Announcement()

  private static func announce(_ ready: Bool) {
    guard printed.claim() else { return }
    if ready {
      print("[pizco] llama engine contract tests ENABLED: PIZCO_LLAMA_MODEL=\(modelPath ?? "")")
    } else {
      print(
        "[pizco] llama engine contract tests SKIPPED: set PIZCO_LLAMA_MODEL to the pinned GGUF "
          + "(pizco-model-llama/pinned.properties) to run them")
    }
  }
}

/// Prints the reason exactly once, however many tests ask.
final class Announcement: Sendable {
  private let lock = NSLock()
  nonisolated(unsafe) private var done = false

  func claim() -> Bool {
    lock.lock()
    defer { lock.unlock() }
    if done { return false }
    done = true
    return true
  }
}

enum Emission: Sendable, Equatable {
  case delta(String)
  case complete(String)
  case failure(code: String, message: String, retryable: Bool)
  case cancelled
}

/// Records what the adapter emitted, and lets a test wait for the first emission without sleeping.
actor RecordingEmitter: Emitter {
  private(set) var emissions: [Emission] = []
  private var waiters: [CheckedContinuation<Void, Never>] = []

  /// The terminal emission, or nil — which is what a cancelled generation leaves behind.
  var terminal: Emission? {
    emissions.first { if case .delta = $0 { return false } else { return true } }
  }

  /// Suspends until the adapter has emitted anything at all. Every emission wakes it, terminals
  /// included, so a generation that answers without streaming ends the wait rather than hanging it.
  func awaitFirstEmission() async {
    if !emissions.isEmpty { return }
    await withCheckedContinuation { waiters.append($0) }
  }

  func textDelta(_ text: String) async -> EmitResult { record(.delta(text)) }

  func complete(_ response: ModelResponse) async -> EmitResult { await completeRaw(response.json) }

  func completeRaw(_ responseJson: String) async -> EmitResult { record(.complete(responseJson)) }

  func fail(code: String, message: String, retryable: Bool) async -> EmitResult {
    record(.failure(code: code, message: message, retryable: retryable))
  }

  func cancelled() async -> EmitResult { record(.cancelled) }

  private func record(_ emission: Emission) -> EmitResult {
    emissions.append(emission)
    waiters.forEach { $0.resume() }
    waiters.removeAll()
    return .accepted
  }
}

/// One generation request, as the facade would hand it to a host adapter.
func hostRequest(
  _ text: String,
  instructions: String = "You are a terse assistant. Answer in one short sentence.",
  maxOutputTokens: Int64? = nil,
  deadlineMillis: Int64? = nil
) throws -> HostModelRequest {
  var limits: [String: JSONValue] = [:]
  if let maxOutputTokens { limits["maxOutputTokens"] = .integer(maxOutputTokens) }
  if let deadlineMillis { limits["deadlineMillis"] = .integer(deadlineMillis) }
  return try HostModelRequest(
    json: JSONValue.object([
      "format": .integer(2),
      "instructions": .string(instructions),
      "messages": .array([
        .object([
          "type": .string("user"),
          "content": .array([.object(["type": .string("text"), "text": .string(text)])]),
        ])
      ]),
      "tools": .array([]),
      "limits": .object(limits),
    ]).jsonString)
}

func loadEngine(nCtx: Int32 = 4096) async throws -> LlamaEngine {
  try await LlamaEngine.load(
    LlamaConfig(modelPath: try #require(LlamaEnv.modelPath), nCtx: nCtx))
}

@Suite("PizcoLlama engine contract (real shim, model-gated)")
struct EngineContractTests {

  @Test("a constrained generation completes with a decoded envelope", .enabled(if: LlamaEnv.configured))
  func constrainedGenerationCompletes() async throws {
    let engine = try await loadEngine()
    let adapter = await engine.adapter(constrained: true)
    let emitter = RecordingEmitter()

    await adapter.generate(try hostRequest("Say hello.", maxOutputTokens: 64), emitter: emitter)

    let emissions = await emitter.emissions
    guard case .complete(let json) = await emitter.terminal else {
      Issue.record("the generation did not complete: \(emissions)")
      return
    }
    let finishReason = try JSONValue(jsonString: json)["finishReason"]?.stringValue
    // The grammar admits `respond` and `ask_user`; which one a model picks is not a contract.
    #expect(["STOP", "ASK_USER"].contains(finishReason ?? ""), "finishReason was \(finishReason ?? "nil")")

    let stats = try #require(adapter.diagnostics.lastGeneration)
    #expect(stats.promptTokens > 0)
    #expect(stats.tokensGenerated > 0)
    #expect(stats.firstTokenNanos != nil)
    #expect(stats.decodeNanos != nil)
    #expect(stats.cancelled == false)

    try await engine.close()
  }

  @Test("a second concurrent generation is refused as llama_busy", .enabled(if: LlamaEnv.configured))
  func secondConcurrentGenerationIsBusy() async throws {
    let engine = try await loadEngine()
    let adapter = await engine.adapter(constrained: true)
    let first = RecordingEmitter()
    let running = Task {
      await adapter.generate(try hostRequest("Count to twenty slowly."), emitter: first)
    }
    await first.awaitFirstEmission()

    let second = RecordingEmitter()
    await adapter.generate(try hostRequest("Say hello."), emitter: second)
    #expect(
      await second.terminal
        == .failure(
          code: LlamaCodes.busy, message: "a generation is already admitted", retryable: true))

    running.cancel()
    try await running.value
    try await engine.close()
  }

  @Test("close is refused while a generation is admitted", .enabled(if: LlamaEnv.configured))
  func closeIsRefusedWhileGenerating() async throws {
    let engine = try await loadEngine()
    let adapter = await engine.adapter(constrained: true)
    let emitter = RecordingEmitter()
    let running = Task {
      await adapter.generate(try hostRequest("Count to twenty slowly."), emitter: emitter)
    }
    await emitter.awaitFirstEmission()

    await #expect(throws: LlamaEngineError.busy) { try await engine.close() }

    running.cancel()
    try await running.value
    // And once the generation has left, it is not refused.
    try await engine.close()
  }

  @Test("cancelling during prompt processing stops the native loop", .enabled(if: LlamaEnv.configured))
  func cancelDuringPromptProcessing() async throws {
    let engine = try await loadEngine()
    let adapter = await engine.adapter(constrained: true)
    let emitter = RecordingEmitter()
    // A long prompt, so the cancel the next line raises lands while the prompt batches are being
    // decoded rather than after the first token.
    let prompt = String(repeating: "The shopping list has apples, bread, milk and rice. ", count: 60)
    let running = Task { await adapter.generate(try hostRequest(prompt), emitter: emitter) }
    running.cancel()
    try await running.value

    // A cancelled generation has no terminal emission: the run is being cancelled around it.
    let emissions = await emitter.emissions
    #expect(await emitter.terminal == nil, "\(emissions)")
    let stats = try #require(adapter.diagnostics.lastGeneration)
    #expect(stats.stop == .cancelledByHost, "the shim did not report the stop as cancelled")
    #expect(stats.tokensGenerated == 0, "the cancel arrived after \(stats.tokensGenerated) tokens")

    try await engine.close()
  }

  @Test("cancelling during decode stops the native loop and releases it", .enabled(if: LlamaEnv.configured))
  func cancelDuringDecode() async throws {
    let engine = try await loadEngine()
    let adapter = await engine.adapter(constrained: true)
    let emitter = RecordingEmitter()
    let running = Task {
      await adapter.generate(try hostRequest("Count to twenty slowly."), emitter: emitter)
    }
    await emitter.awaitFirstEmission()
    running.cancel()
    try await running.value

    let emissions = await emitter.emissions
    #expect(await emitter.terminal == nil, "\(emissions)")
    let stats = try #require(adapter.diagnostics.lastGeneration)
    #expect(stats.stop == .cancelledByHost)
    #expect(stats.tokensGenerated > 0, "the cancel arrived before any token was sampled")

    // The engine was released, not merely abandoned: the next generation is admitted and answers.
    let next = RecordingEmitter()
    await adapter.generate(try hostRequest("Say hello.", maxOutputTokens: 64), emitter: next)
    let afterCancel = await next.emissions
    if case .complete = await next.terminal {} else {
      Issue.record("the generation after a cancel did not complete: \(afterCancel)")
    }

    try await engine.close()
  }

  /// The twin of `LlamaSmokeTest.aGenerationStoppedByTheRunsWallDeadlineLeavesTheEngineReusable`.
  ///
  /// Core enforces the run's wall deadline by cancelling the task around the adapter, which raises
  /// the shim's cancel flag — the very same flag a host's `cancel()` raises. The shim's own
  /// deadline is what separates the two, and the statistics carry its verdict: a budget, not
  /// somebody's cancellation, and an engine that answers the next generation (R-225).
  @Test(
    "a generation stopped by the run's wall deadline is not recorded as cancelled",
    .enabled(if: LlamaEnv.configured))
  func deadlineExhaustedGenerationLeavesTheEngineReusable() async throws {
    let engine = try await loadEngine()
    let adapter = await engine.adapter(constrained: true)
    let emitter = RecordingEmitter()
    // No token cap, exactly as `Budgets` left it before R-225: only the deadline can stop this.
    let running = Task {
      await adapter.generate(
        try hostRequest(
          "Tell me a very long story about a lighthouse.",
          instructions: "You are a storyteller.",
          deadlineMillis: 3_000),
        emitter: emitter)
    }
    try? await Task.sleep(for: .milliseconds(3_500))
    running.cancel()
    try await running.value

    let stats = try #require(adapter.diagnostics.lastGeneration)
    #expect(stats.tokensGenerated > 0, "the engine decoded nothing, so this proves nothing")
    #expect(stats.stop == .deadline, "a deadline is a budget, not somebody's cancellation")
    #expect(stats.cancelled == false, "the device reuse probe read exactly this flag")

    // And the engine answers again, which is all the cancellation contract's reuse element asks.
    let next = RecordingEmitter()
    await adapter.generate(try hostRequest("Say hello.", maxOutputTokens: 64), emitter: next)
    if case .complete = await next.terminal {} else {
      Issue.record("the generation after a deadline-cut one did not complete")
    }
    #expect(adapter.diagnostics.generations().count == 2)
    let second = try #require(adapter.diagnostics.lastGeneration)
    #expect(second.tokensGenerated > 0)
    #expect(second.cancelled == false)

    try await engine.close()
  }

  @Test("a prompt larger than the context is a context overflow", .enabled(if: LlamaEnv.configured))
  func promptLargerThanTheContext() async throws {
    let engine = try await loadEngine(nCtx: 512)
    let adapter = await engine.adapter(constrained: true)
    let emitter = RecordingEmitter()
    let prompt = String(repeating: "The shopping list has apples, bread, milk and rice. ", count: 60)

    await adapter.generate(
      try hostRequest(prompt, maxOutputTokens: 400), emitter: emitter)

    let emissions = await emitter.emissions
    guard case .failure(let code, _, let retryable) = await emitter.terminal else {
      Issue.record("the overflowing prompt did not fail: \(emissions)")
      return
    }
    #expect(code == LlamaCodes.contextOverflow)
    #expect(retryable == false)

    try await engine.close()
  }
  //
  //  The first-native-token signal (design §6.3's `after_first_native_token` trigger, R-205).
  //
  //  These mirror the Kotlin `LlamaAdapterContractTest` cases
  //  `theFirstNativeTokenIsAnnouncedEvenForAnEnvelopeThatStreamsNoText` and
  //  `eachGenerationAnnouncesItsOwnFirstNativeToken`. Kotlin drives them over a `Native` fake;
  //  **there is no fake C layer on this side** — see the note at the top of this file — so they run
  //  over the real shim and the pinned model, and are skipped without `PIZCO_LLAMA_MODEL`. The
  //  no-text case is made deterministic by a one-token budget rather than by a scripted `call`
  //  envelope: one sampled token cannot complete an envelope, so the extractor forwards nothing and
  //  a host that waited for visible text would wait forever.
  //

  @Test(
    "the first native token is announced even for a generation that streams no text",
    .enabled(if: LlamaEnv.configured))
  func firstNativeTokenIsAnnouncedWithoutAnyText() async throws {
    let engine = try await loadEngine()
    let adapter = await engine.adapter(constrained: true)
    let emitter = RecordingEmitter()

    let running = Task {
      await adapter.generate(
        try hostRequest("Say hello.", maxOutputTokens: 1), emitter: emitter)
    }
    // Never returns unless the decode loop raised it: no sleep, no polling, no timeout of its own.
    await adapter.diagnostics.awaitFirstToken()
    #expect(adapter.diagnostics.firstTokens == 1)
    try await running.value

    let emissions = await emitter.emissions
    #expect(
      !emissions.contains { if case .delta = $0 { return true } else { return false } },
      "one token cannot complete an envelope, so nothing was streamed: \(emissions)")
    let stats = try #require(adapter.diagnostics.lastGeneration)
    #expect(stats.tokensGenerated == 1)
    #expect(stats.firstTokenNanos != nil, "the loop timed the token it announced")

    try await engine.close()
  }

  @Test(
    "each generation announces its own first native token",
    .enabled(if: LlamaEnv.configured))
  func eachGenerationAnnouncesItsOwnFirstNativeToken() async throws {
    let engine = try await loadEngine()
    let adapter = await engine.adapter(constrained: true)

    await adapter.generate(try hostRequest("Say hello.", maxOutputTokens: 8), emitter: RecordingEmitter())
    await adapter.diagnostics.awaitFirstToken(ordinal: 1)
    await adapter.generate(try hostRequest("Say hello again.", maxOutputTokens: 8), emitter: RecordingEmitter())
    await adapter.diagnostics.awaitFirstToken(ordinal: 2)

    #expect(adapter.diagnostics.firstTokens == 2, "the signal is generation-scoped, not sticky")
    #expect(adapter.diagnostics.generations().count == 2)

    try await engine.close()
  }

  @Test(
    "awaiting the first native token ends when the waiting task is cancelled",
    .enabled(if: LlamaEnv.configured))
  func awaitingTheFirstNativeTokenIsCancellable() async throws {
    let engine = try await loadEngine()
    let adapter = await engine.adapter(constrained: true)

    // No generation has run, so the signal cannot fire; only the cancel can end this wait. That is
    // what lets the device binding bound the wait by racing it instead of polling (R-207).
    let waiting = Task { await adapter.diagnostics.awaitFirstToken() }
    waiting.cancel()
    await waiting.value

    #expect(adapter.diagnostics.firstTokens == 0, "the wait ended without a token, and says so")

    try await engine.close()
  }
}
