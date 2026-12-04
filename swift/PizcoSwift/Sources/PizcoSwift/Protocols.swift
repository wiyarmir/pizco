import Foundation

//
//  Protocols.swift — what a Swift application implements.
//
//  Every protocol here is `Sendable`: the runtime calls them from its own coroutine dispatcher,
//  on whatever thread it happens to be running, and more than one call may be in flight.
//

// MARK: - Tools

public struct ToolDefinition: Sendable, Equatable {
  public let name: String
  public let version: Int
  public let description: String
  public let kind: ToolKind
  /// JSON Schema, restricted to the subset core emits and the registry accepts. A construct
  /// outside it (`$ref`, `oneOf`, `pattern`, `const`, …) is refused at registration, naming the
  /// path.
  public let inputSchema: JSONValue

  public init(
    name: String,
    version: Int,
    description: String,
    kind: ToolKind,
    inputSchema: JSONValue
  ) {
    self.name = name
    self.version = version
    self.description = description
    self.kind = kind
    self.inputSchema = inputSchema
  }
}

/// What the runtime knows about the call while a tool is executing.
///
/// `idempotencyKey` is stable for the same logical operation across retries and recreations: a
/// WRITE tool that reaches an external system must send it, because that is the only thing that
/// makes a repeated call safe.
public struct ToolContext: Sendable, Equatable {
  public let sessionId: String
  public let runId: String
  public let actionId: String
  public let idempotencyKey: String
  public let remainingTurns: Int
  public let remainingToolCalls: Int
  public let remainingWallMillis: Int64
}

public enum ValidationResult: Sendable, Equatable {
  case valid
  case invalid(message: String)
}

/// How a tool reports something other than success. Anything else thrown by `execute` becomes
/// `host_error`; `CancellationError` becomes a cancellation.
public enum ToolError: Error, Sendable, Equatable {
  case failure(code: String, message: String, retry: RetryHint)
  /// The write may or may not have happened. The runtime raises a barrier that only `recover` or
  /// `reconcile` clears.
  case uncertain(message: String)
}

/// A tool the model may call.
///
/// `validate` and `operationKey` are synchronous and must be quick: the runtime calls them while
/// deciding an action, before anything is started. Core has already validated the input against
/// `definition.inputSchema` by then, so `validate` is for business rules only.
public protocol PizcoTool: Sendable {
  var definition: ToolDefinition { get }

  /// Business validation. `invalid` rejects the action back to the model as `invalid_arguments`
  /// without executing anything.
  func validate(_ input: JSONValue) -> ValidationResult

  /// The identity of the operation this input performs, if the tool has one. Two calls with the
  /// same key are the same operation however their arguments were spelled, and the second is
  /// deduplicated. `nil` falls back to core's canonical-arguments key.
  func operationKey(_ input: JSONValue) -> String?

  /// Runs the tool. Throw `ToolError.failure` or `ToolError.uncertain` to report those outcomes,
  /// and honour `Task.isCancelled`: a cancelled run cancels this task.
  func execute(_ input: JSONValue, context: ToolContext) async throws -> JSONValue
}

// MARK: - Session store

public enum LoadResult: Sendable, Equatable {
  case found(revision: Int64, stateJson: String)
  case missing
  case incompatibleFormat(found: Int, expected: Int)
}

public enum CasResult: Sendable, Equatable {
  case stored(newRevision: Int64)
  /// The expected revision was not the current one. Report what the store holds when it knows.
  case conflict(currentRevision: Int64?, currentStateJson: String?)
  case incompatibleFormat(found: Int, expected: Int)
}

/// An I/O failure a store reports. Anything else thrown becomes the same thing.
public struct StoreFailure: Error, Sendable, Equatable {
  public let message: String
  public init(_ message: String) { self.message = message }
}

/// Durable session state, implemented by the host.
///
/// **Atomicity is the host's obligation.** `compareAndSet` must compare and write under one lock
/// per session id; the facade can detect a store that *reports* a wrong revision, not one that
/// silently loses a race (R-90). `stateJson` is opaque: store it and give it back unchanged.
public protocol PizcoSessionStore: Sendable {
  func load(_ sessionId: String) async throws -> LoadResult

  /// `expectedRevision` nil means create-if-absent. On success the new revision must be
  /// `(expectedRevision ?? 0) + 1`; anything else is reported to the caller as a revision mismatch.
  func compareAndSet(
    _ sessionId: String,
    expectedRevision: Int64?,
    state: String
  ) async throws -> CasResult
}

// MARK: - Policy

public struct PolicyContext: Sendable, Equatable {
  public let sessionId: String
  public let runId: String
  public let turn: Int
}

/// The action a policy is asked about. `argumentsJson` is canonical (key-sorted, no whitespace);
/// `kind` and `operationKey` come from the registry.
public struct ActionToDecide: Sendable, Equatable {
  public let toolName: String
  public let toolVersion: Int
  public let kind: ToolKind
  public let argumentsJson: String
  public let operationKey: String?
}

public enum PolicyDecision: Sendable, Equatable {
  case allow
  case deny(reason: String)
  case requireConfirmation(prompt: String, ttlMillis: Int64?)
}

/// Which tools a turn may use and whether an action proceeds.
///
/// A prompt the user dismissed is `.deny`, not a cancellation. Cancelling a policy decision
/// cancels the whole run.
public protocol PizcoPolicy: Sendable {
  /// Synchronous, and may only narrow: whatever it returns is intersected with the registry.
  func allowedTools(registered: [String], context: PolicyContext) -> [String]

  func decide(_ action: ActionToDecide, context: PolicyContext) async -> PolicyDecision
}

// MARK: - Images

/// A reference to an image the host holds. Only the reference is persisted; the bytes are read
/// from the session's `ImageSource` whenever a request is built. `byteCount` is the size of the
/// compressed file and `sha256` its lowercase hex SHA-256 digest; core checks both.
public struct ImageRef: Sendable, Equatable {
  public let id: String
  public let mediaType: String
  public let byteCount: Int64
  public let sha256: String

  public init(id: String, mediaType: String, byteCount: Int64, sha256: String) {
    self.id = id
    self.mediaType = mediaType
    self.byteCount = byteCount
    self.sha256 = sha256
  }
}

/// One ordered part of a user message.
public enum UserPart: Sendable, Equatable {
  case text(String)
  case image(ImageRef)
}

/// What a model adapter accepts as image input. Core intersects it with its own limits, so these
/// can only narrow them.
public struct ImageInput: Sendable, Equatable {
  public let mediaTypes: [String]
  public let maxImagesPerRequest: Int
  public let maxBytesPerImage: Int64
  public let maxBytesPerRequest: Int64

  public init(
    mediaTypes: [String],
    maxImagesPerRequest: Int,
    maxBytesPerImage: Int64,
    maxBytesPerRequest: Int64
  ) {
    self.mediaTypes = mediaTypes
    self.maxImagesPerRequest = maxImagesPerRequest
    self.maxBytesPerImage = maxBytesPerImage
    self.maxBytesPerRequest = maxBytesPerRequest
  }
}

/// Where the runtime reads image bytes; the host keeps the images (P-13).
///
/// `open` returns nil when the host no longer has the image. Throwing anything but
/// `CancellationError` fails the run with `image_unavailable`.
public protocol ImageSource: Sendable {
  func open(id: String) async throws -> (any ImageReader)?
}

/// One open image. The runtime decides every read size and closes the reader exactly once.
///
/// `read` returns at most `maxBytes` bytes (at least one), or nil at the end of the image; more
/// than `maxBytes` breaks the contract and fails the run with `image_unavailable`. Honour
/// `Task.isCancelled`: a cancelled run cancels the read's task, and `close()` follows only once
/// that read has returned or thrown, so a read that ignores cancellation delays `close()` for as
/// long as it keeps running.
public protocol ImageReader: Sendable {
  func read(maxBytes: Int) async throws -> Data?
  func close() async
}

// MARK: - Model adapter

public struct HostToolSpec: Sendable, Equatable {
  public let name: String
  public let version: Int
  public let description: String
  /// JSON Schema text, exactly as core renders it.
  public let inputSchemaJson: String
}

/// One resolved image of a `HostModelRequest`: its reference and the compressed file bytes.
public struct HostImage: Sendable, Equatable {
  public let id: String
  public let mediaType: String
  public let byteCount: Int64
  public let sha256: String
  public let data: Data
}

/// Why `HostModelRequest(json:)` refused its input.
public struct HostRequestError: Error, Sendable, Equatable {
  public let message: String
  public init(_ message: String) { self.message = message }
}

/// One generation request, decoded from the JSON the facade hands a host adapter.
public struct HostModelRequest: Sendable, Equatable {
  /// The only `format` the facade writes, and the only one this decodes (P-12).
  public static let format = 2

  /// The versioned contract with the facade. Always `HostModelRequest.format`.
  public let format: Int
  public let instructions: String
  /// Core's transcript, as JSON: each message is `{"type":"user"|"assistant"|"tool_result", …}`.
  /// A user message holds ordered `content` parts, `{"type":"text","text":…}` or
  /// `{"type":"image","ref":{"id","mediaType","byteCount","sha256"}}`.
  public let messages: [JSONValue]
  public let tools: [HostToolSpec]
  public let maxOutputTokens: Int?
  public let deadlineMillis: Int64?
  /// Set on a repair turn: what the previous response got wrong.
  public let repairHint: String?
  /// The bytes of every image the messages reference, in first-occurrence order.
  public let images: [HostImage]
  /// The whole request, undecoded.
  public let raw: JSONValue

  /// Throws `HostRequestError` when `format` is missing or is not `HostModelRequest.format`, or
  /// when an image's `data` is not base64.
  public init(json: String) throws {
    let value = try JSONValue(jsonString: json)
    guard let format = value["format"]?.integerValue else {
      throw HostRequestError("the host request has no format")
    }
    guard format == Int64(HostModelRequest.format) else {
      throw HostRequestError("the host request is format \(format), not \(HostModelRequest.format)")
    }
    raw = value
    self.format = Int(format)
    instructions = value["instructions"]?.stringValue ?? ""
    messages = value["messages"]?.arrayValue ?? []
    tools = (value["tools"]?.arrayValue ?? []).map { spec in
      HostToolSpec(
        name: spec["name"]?.stringValue ?? "",
        version: Int(spec["version"]?.integerValue ?? 0),
        description: spec["description"]?.stringValue ?? "",
        inputSchemaJson: spec["inputSchemaJson"]?.stringValue ?? "{}"
      )
    }
    let limits = value["limits"]
    maxOutputTokens = limits?["maxOutputTokens"]?.integerValue.map { Int($0) }
    deadlineMillis = limits?["deadlineMillis"]?.integerValue
    repairHint = value["repairHint"]?.stringValue
    images = try (value["images"]?.arrayValue ?? []).map { image in
      let id = image["id"]?.stringValue ?? ""
      guard let data = Data(base64Encoded: image["data"]?.stringValue ?? "") else {
        throw HostRequestError("image \(id) data is not base64")
      }
      return HostImage(
        id: id,
        mediaType: image["mediaType"]?.stringValue ?? "",
        byteCount: image["byteCount"]?.integerValue ?? 0,
        sha256: image["sha256"]?.stringValue ?? "",
        data: data
      )
    }
  }
}

/// Core's `FinishReason`, on the wire.
public enum FinishReason: String, Sendable, Equatable {
  case stop = "STOP"
  case toolCalls = "TOOL_CALLS"
  case length = "LENGTH"
  case askUser = "ASK_USER"
  case error = "ERROR"
}

public struct ModelAction: Sendable, Equatable {
  public let id: String
  public let toolName: String
  public let arguments: JSONValue

  public init(id: String, toolName: String, arguments: JSONValue) {
    self.id = id
    self.toolName = toolName
    self.arguments = arguments
  }
}

/// What a host adapter completes a generation with. `json` is the exact shape the facade decodes.
public struct ModelResponse: Sendable, Equatable {
  public let text: String
  public let actions: [ModelAction]
  public let finishReason: FinishReason

  public init(text: String, actions: [ModelAction] = [], finishReason: FinishReason) {
    self.text = text
    self.actions = actions
    self.finishReason = finishReason
  }

  /// The facade decodes this strictly: an unknown key is a malformed response, and defaults are
  /// not written, so an empty `actions` list is left out entirely.
  public var json: String {
    var members: [String: JSONValue] = [
      "text": .string(text),
      "finishReason": .string(finishReason.rawValue),
    ]
    if !actions.isEmpty {
      members["actions"] = .array(
        actions.map { action in
          .object([
            "id": .string(action.id),
            "toolName": .string(action.toolName),
            "arguments": action.arguments,
          ])
        })
    }
    return JSONValue.object(members).jsonString
  }
}

/// What the facade did with one emission.
///
/// The emitter accepts one emission at a time: a second one issued before the first is
/// acknowledged is `rejected("overrun")`. The other reasons are `after_terminal`, `cancelled` and
/// `closed`.
public enum EmitResult: Sendable, Equatable {
  case accepted
  case rejected(reason: String)
}

/// What a host adapter emits into. Every call waits for the facade's acknowledgement, which is the
/// backpressure: a stalled consumer slows the acknowledgements, it never grows a queue.
public protocol Emitter: Sendable {
  func textDelta(_ text: String) async -> EmitResult
  func complete(_ response: ModelResponse) async -> EmitResult
  /// Completes with text the facade will try to decode. For a response the caller builds itself,
  /// or deliberately malformed text.
  func completeRaw(_ responseJson: String) async -> EmitResult
  func fail(code: String, message: String, retryable: Bool) async -> EmitResult
  /// Reports that *this generation* was abandoned. Unlike a tool's or a policy's `cancelled`, this
  /// is a terminal **model failure**, not a run cancellation: the run ends `FAILED`/`model_error`.
  func cancelled() async -> EmitResult
}

/// Inference implemented by the host.
///
/// `generate` must end with exactly one terminal emission (`complete`, `fail` or `cancelled`) and
/// must honour `Task.isCancelled`: the facade cancels this task when the run is cancelled.
public protocol PizcoModelAdapter: Sendable {
  func generate(_ request: HostModelRequest, emitter: any Emitter) async
}
