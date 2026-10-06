import CryptoKit
import Foundation
import PizcoLlamaC

//
//  LlamaEngine.swift — one loaded llama.cpp model, and who is allowed to generate on it.
//
//  The generation logic is not here and not in Swift: `pizco-model-llama/native/pizco_llama.c` is
//  the one native implementation (design §3.1), shared with the JNI binding, and this file is the
//  same thin marshalling layer `Native.kt` is on the Kotlin side.
//

/// Sampling for one adapter. The defaults are the pinned values of `pinned.properties` (R-150).
public struct LlamaSampling: Sendable, Equatable {
  public var temperature: Float
  public var topP: Float
  public var seed: UInt32

  public init(temperature: Float = 0.2, topP: Float = 0.95, seed: UInt32 = 20_260_915) {
    self.temperature = temperature
    self.topP = topP
    self.seed = seed
  }
}

/// Everything the engine needs to open a model. The defaults are `pinned.properties` (R-150).
public struct LlamaConfig: Sendable, Equatable {
  public var modelPath: String
  public var nCtx: Int32
  public var nBatch: Int32
  /// 0 leaves llama.cpp's own default.
  public var threads: Int32
  /// Metal offload; the pinned Apple backend.
  public var gpuLayers: Int32
  public var sampling: LlamaSampling
  /// Appended to the rendered prompt to suppress Qwen's thinking block.
  public var thinkingSuppressionPrefix: String

  public init(
    modelPath: String,
    nCtx: Int32 = 4096,
    nBatch: Int32 = 512,
    threads: Int32 = 0,
    gpuLayers: Int32 = 999,
    sampling: LlamaSampling = LlamaSampling(),
    thinkingSuppressionPrefix: String = "<think>\n\n</think>\n\n"
  ) {
    self.modelPath = modelPath
    self.nCtx = nCtx
    self.nBatch = nBatch
    self.threads = threads
    self.gpuLayers = gpuLayers
    self.sampling = sampling
    self.thinkingSuppressionPrefix = thinkingSuppressionPrefix
  }
}

/// An owned native handle, across a task boundary.
///
/// `OpaquePointer` is deliberately not `Sendable`, and rightly so in general. These two handles are
/// the exception the shim documents: `pl_engine` is created once and used by the one admitted
/// generation, and `pl_gen`'s cancel flag is an atomic explicitly safe from any thread. The
/// `@unchecked` therefore claims exactly what `pizco_llama.h` promises, and nothing wider.
struct NativeHandle: @unchecked Sendable {
  let pointer: OpaquePointer

  init(_ pointer: OpaquePointer) { self.pointer = pointer }
}

/// Process memory, not engine memory: `current` is what the process holds now, `highWater` the
/// lifetime peak. Either is -1 where the host does not expose it.
public struct Footprint: Sendable, Equatable {
  public let rssCurrentBytes: Int64
  public let rssHighWaterBytes: Int64
}

public enum LlamaEngineError: Error, Sendable, Equatable {
  /// `pl_engine_open` refused the model file; `code` is its `PL_E_*`.
  case couldNotOpen(path: String, code: Int)
  /// The model file could not be read to be digested.
  case couldNotRead(path: String, message: String)
  /// `close()` while a generation is admitted. An engine freed underneath a live decode loop is a
  /// native crash, not an error, so it is refused rather than waited for.
  case busy
}

/// One loaded llama.cpp model and its context.
///
/// Admission is non-queuing and is the actor's own state: `admit` checks and claims the slot in one
/// isolated call, so a second concurrent generation is refused immediately with `llama_busy` rather
/// than waiting, and `close()` is refused while a generation holds the slot and lets none start
/// after it (design §3.2).
///
/// The decode loop is blocking C and therefore never runs on this actor: `LlamaAdapter` runs it on
/// a detached task and touches the actor only for admission and release, which are short.
public actor LlamaEngine {

  private let engine: OpaquePointer
  public nonisolated let config: LlamaConfig
  /// SHA-256 of the model file, hex; the adapter's identity carries its first twelve characters.
  public nonisolated let modelDigest: String

  private enum Slot {
    case idle
    case generating(ObjectIdentifier)
    case closed
  }

  private var slot: Slot = .idle

  private init(engine: OpaquePointer, config: LlamaConfig, modelDigest: String) {
    self.engine = engine
    self.config = config
    self.modelDigest = modelDigest
  }

  /// Loads `config`'s model, digesting the file on the way so the adapter's identity names exactly
  /// the weights that answered. Both steps are blocking and run off the caller's executor.
  public static func load(_ config: LlamaConfig) async throws -> LlamaEngine {
    let digest = try await Task.detached(priority: .userInitiated) {
      try LlamaEngine.digestOf(config.modelPath)
    }.value
    let engine = try await Task.detached(priority: .userInitiated) {
      NativeHandle(try LlamaEngine.openNative(config))
    }.value
    return LlamaEngine(engine: engine.pointer, config: config, modelDigest: digest)
  }

  /// An adapter over this engine. `constrained` chooses grammar-constrained or free generation and
  /// nothing else; both modes share the engine and the prompt.
  ///
  /// `sampling` defaults to the engine's own and is a parameter because a run set loads the model
  /// once and then wants one seed per attempt (R-168).
  public func adapter(constrained: Bool, sampling: LlamaSampling? = nil) -> LlamaAdapter {
    LlamaAdapter(
      engine: self,
      constrained: constrained,
      sampling: sampling ?? config.sampling
    )
  }

  /// Process memory as the shim reads it. Cheap, thread-safe and safe during a generation, so it is
  /// `nonisolated`: a footprint reading must not queue behind the actor.
  public nonisolated func footprint() -> Footprint {
    var current: Int64 = -1
    var highWater: Int64 = -1
    _ = pl_footprint(&current, &highWater)
    return Footprint(rssCurrentBytes: current, rssHighWaterBytes: highWater)
  }

  /// Frees the context and the model. Idempotent. Throws `LlamaEngineError.busy` while a generation
  /// is admitted.
  public func close() async throws {
    switch slot {
    case .closed:
      return
    case .generating:
      throw LlamaEngineError.busy
    case .idle:
      // Claimed before the free, so nothing can be admitted while it runs.
      slot = .closed
      let engine = NativeHandle(self.engine)
      await Task.detached(priority: .userInitiated) { pl_engine_close(engine.pointer) }.value
    }
  }

  enum Admission {
    case admitted
    case busy
    case closed
  }

  /// The C handle, for the generation the engine admitted. Reaching it is `internal` and only the
  /// admitted `LlamaAdapter` loop does.
  var handle: NativeHandle { NativeHandle(engine) }

  func admit(_ generation: Generation) -> Admission {
    switch slot {
    case .idle:
      slot = .generating(ObjectIdentifier(generation))
      return .admitted
    case .generating:
      return .busy
    case .closed:
      return .closed
    }
  }

  func release(_ generation: Generation) {
    if case .generating(let held) = slot, held == ObjectIdentifier(generation) {
      slot = .idle
    }
  }

  private static func openNative(_ config: LlamaConfig) throws -> OpaquePointer {
    let params = pl_engine_params(
      n_ctx: config.nCtx,
      n_batch: config.nBatch,
      n_threads: config.threads,
      n_gpu_layers: config.gpuLayers,
      vocab_only: 0
    )
    var out: OpaquePointer?
    let code = config.modelPath.withCString { path in
      pl_engine_open(path, params, &out)
    }
    guard code == PL_OK, let engine = out else {
      throw LlamaEngineError.couldNotOpen(path: config.modelPath, code: Int(code))
    }
    return engine
  }

  static func digestOf(_ path: String) throws -> String {
    let handle: FileHandle
    do {
      handle = try FileHandle(forReadingFrom: URL(filePath: path))
    } catch {
      throw LlamaEngineError.couldNotRead(path: path, message: String(describing: error))
    }
    defer { try? handle.close() }
    var sha = SHA256()
    while true {
      // FileHandle's temporary NSData buffers otherwise survive until the task's outer pool
      // drains, retaining roughly the entire GGUF even though reads are chunked.
      let count: Int
      do {
        count = try autoreleasepool {
          guard let chunk = try handle.read(upToCount: 1 << 20), !chunk.isEmpty else { return 0 }
          sha.update(data: chunk)
          return chunk.count
        }
      } catch {
        throw LlamaEngineError.couldNotRead(path: path, message: String(describing: error))
      }
      guard count > 0 else { break }
    }
    return sha.finalize().map { String(format: "%02x", $0) }.joined()
  }
}
