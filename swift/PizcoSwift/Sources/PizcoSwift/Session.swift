import Foundation
import PizcoKotlin

/// What `Session.close()` reached.
public enum CloseOutcome: Sendable, Equatable {
  case closed
  /// The close itself was cancelled; the session is still closing or closed.
  case cancelled
  case failed(String)
}

/// A model adapter, built and owned by the caller.
///
/// The session never closes one: an adapter may outlive a session, and a host adapter owns
/// nothing anyway. `close()` is idempotent and releases what the adapter holds (for the HTTP
/// adapter, its client).
public final class ModelAdapter: Sendable {
  let handle: KotlinRef<KModelAdapterHandle>
  // The bridge is what Kotlin calls; keeping it here keeps it alive for the adapter's lifetime.
  private let bridge: KotlinRef<AnyObject>?

  private init(_ handle: KModelAdapterHandle, bridge: AnyObject?) {
    self.handle = KotlinRef(handle)
    self.bridge = bridge.map(KotlinRef.init)
  }

  /// Inference implemented in Swift. `reservedToolNames` are names the adapter uses for itself;
  /// a registry declaring one of them is refused by `Session.init`. `imageInput` is the image
  /// input the adapter accepts; nil refuses a message with an image at send.
  public static func host(
    _ adapter: any PizcoModelAdapter,
    identity: String,
    structuredActions: Bool = true,
    streaming: Bool = true,
    reservedToolNames: [String] = [],
    imageInput: ImageInput? = nil
  ) -> ModelAdapter {
    let bridge = ModelAdapterBridge(adapter)
    let handle = KAdapters.shared.host(
      handler: bridge,
      identity: identity,
      structuredActions: structuredActions,
      streaming: streaming,
      reservedToolNames: reservedToolNames,
      imageInput: imageInput?.kotlin
    )
    return ModelAdapter(handle, bridge: bridge)
  }

  /// An OpenAI-compatible chat endpoint over Ktor's Darwin engine. Reserves `ask_user`.
  /// `imageInput` is what the host knows the model accepts; nil refuses images at send.
  public static func http(
    baseUrl: String,
    model: String,
    apiKey: String? = nil,
    temperature: Double? = nil,
    seed: Int32? = nil,
    imageInput: ImageInput? = nil
  ) throws(CreateFailure) -> ModelAdapter {
    let outcome = KAdapters.shared.http(
      baseUrl: baseUrl,
      model: model,
      apiKey: apiKey,
      temperature: temperature.map { KDouble(double: $0) },
      seed: seed.map { KInt(int: $0) },
      imageInput: imageInput?.kotlin
    )
    guard let handle = outcome.handle else {
      throw CreateFailure.adapter(outcome.error ?? "the adapter could not be built")
    }
    return ModelAdapter(handle, bridge: nil)
  }

  public func close() { handle.value.close() }
}

/// One conversation with the model, and everything it is allowed to do.
///
/// `Session` is an actor. The Kotlin session handle never leaves it; what leaves are Swift values
/// and `RunStream`, which owns its own run handle. Kotlin calls back into Swift on its own
/// dispatcher and reaches the actor only through `Sendable` continuations and stream
/// continuations.
///
/// ### Cancellation has three different meanings on this boundary
///
/// - `Session.cancel(_:)` and cancelling the task that consumes a `RunStream` cancel the **run**.
///   Its outcome is `.cancelled`; a write that was in flight leaves a barrier only `recover` or
///   `reconcile` clears.
/// - A `PizcoTool` or `PizcoPolicy` whose task is cancelled — including one that throws
///   `CancellationError` of its own accord — cancels the **whole run**, not just its own call. A
///   confirmation prompt the user dismissed is `PolicyDecision.deny`, never a cancellation.
/// - A `PizcoModelAdapter` calling `Emitter.cancelled()` reports that its *inference* was
///   abandoned. That is a terminal **model failure**: the run ends `.failed` with
///   `model_error`, not `.cancelled`.
public actor Session {
  private let handle: KSessionHandle
  // Kotlin holds these; so does the session, so that a caller dropping its tool objects cannot
  // pull them out from under a running turn.
  private let retained: [AnyObject]

  public nonisolated let id: String

  /// Creates a session. Every rejection — a reserved tool name, a schema construct outside core's
  /// subset, a config value core would refuse — comes back as a `CreateFailure`; no Kotlin
  /// exception crosses the boundary.
  ///
  /// A nil `id` generates one. A nil `policy` allows everything; a nil `store` keeps the session
  /// in memory only, which a recreation cannot read. A nil `imageSource` fails any image part with
  /// `image_unavailable`.
  public init(
    id: String? = nil,
    config: SessionConfig,
    adapter: ModelAdapter,
    tools: [any PizcoTool] = [],
    policy: (any PizcoPolicy)? = nil,
    store: (any PizcoSessionStore)? = nil,
    imageSource: (any ImageSource)? = nil
  ) throws(CreateFailure) {
    var retained: [AnyObject] = []
    var bindings: [KToolBinding] = []
    for tool in tools {
      let definition = tool.definition
      let bridge = ToolHandlerBridge(tool)
      retained.append(bridge)
      bindings.append(
        KToolBinding(
          definition: KToolDefinition(
            name: definition.name,
            version: Int32(definition.version),
            description: definition.description,
            kind: definition.kind.kotlin,
            inputSchemaJson: definition.inputSchema.jsonString
          ),
          handler: bridge
        ))
    }

    let registration = KToolRegistryHandle.companion.build(bindings: bindings)
    guard let registry = registration.registry else {
      throw CreateFailure.registration(registration.errors.map(RegistrationIssue.from))
    }

    let policyBridge = policy.map(PolicyBridge.init)
    let storeBridge = store.map(SessionStoreBridge.init)
    let imageBridge = imageSource.map(ImageSourceBridge.init)
    policyBridge.map { retained.append($0) }
    storeBridge.map { retained.append($0) }
    imageBridge.map { retained.append($0) }

    let outcome = KPizco.shared.createSession(
      id: id,
      config: config.kotlin,
      adapter: adapter.handle.value,
      tools: registry,
      policy: policyBridge,
      store: storeBridge,
      imageSource: imageBridge
    )
    guard let handle = outcome.handle else {
      throw CreateFailure.create(
        outcome.error.map(CreateError.from) ?? .unknown("createSession returned no handle"))
    }
    self.handle = handle
    self.retained = retained
    self.id = handle.id
  }

  // MARK: Lifecycle

  /// Loads the persisted state, creating it if the store has none.
  ///
  /// Cancelling the calling task cancels the operation itself — it may be sitting in a host store
  /// call that takes as long as it likes — and the outcome is `.cancelled`.
  public func open() async -> OpenOutcome {
    let open = KotlinRef(handle.open())
    do {
      return OpenOutcome.from(
        try await withTaskCancellationHandler {
          try await open.value.`await`()
        } onCancel: {
          open.value.cancel()
        })
    } catch {
      return OpenOutcome(
        result: isKotlinCancellation(error)
          ? .cancelled : .unknown(String(describing: error)),
        lateCompletions: 0)
    }
  }

  /// Cancels every run, open and reconcile in flight, ends the snapshot subscriptions and refuses
  /// anything started afterwards with `.closed`. Idempotent.
  ///
  /// The result is discardable because closing is what a host does on the way out, but it is not
  /// swallowed: a Kotlin cancellation while `close()` was in flight is `.cancelled`, and anything
  /// else — which the facade should never produce — is reported rather than dropped.
  @discardableResult
  public func close() async -> CloseOutcome {
    do {
      try await handle.close()
      return .closed
    } catch {
      return isKotlinCancellation(error) ? .cancelled : .failed(String(describing: error))
    }
  }

  // MARK: Runs

  /// Starts a run and returns its event stream. The events are pulled: nothing is buffered on the
  /// Swift side and nothing is delivered until the stream is iterated.
  public func run(_ text: String) -> RunStream {
    RunStream(handle.startRun(text: text, sink: nil))
  }

  /// Starts a run and pushes its events into `sink`, which is called one event at a time and
  /// **must return promptly**: a sink that blocks its thread is detached, the run finishes without
  /// it and the outcome's `sinkDetached` says so. `sink` never sees `runFinished`; the outcome is
  /// the return value.
  public func run(_ text: String, sink: @escaping @Sendable (Event) -> Void) async -> RunOutcome {
    await awaitRunOutcome(KotlinRef(handle.startRun(text: text, sink: EventSinkBridge(sink))))
  }

  /// Starts a run whose user message is ordered `parts`, text and images, and returns its event
  /// stream. Every image is checked against the adapter's image input and read once from the
  /// session's `ImageSource` before anything is stored; a refusal ends the run `.failed` with
  /// `unsupported_input`, `image_limit_exceeded`, `image_unavailable` or `image_digest_mismatch`.
  /// Empty `parts`, or a malformed `ImageRef`, is `.failed` with `invalid_argument`.
  public func run(parts: [UserPart]) -> RunStream {
    RunStream(handle.startRun(parts: parts.map(\.kotlin), sink: nil))
  }

  /// `run(parts:)` with its events pushed into `sink`, as `run(_:sink:)` does.
  public func run(parts: [UserPart], sink: @escaping @Sendable (Event) -> Void) async -> RunOutcome
  {
    await awaitRunOutcome(
      KotlinRef(handle.startRun(parts: parts.map(\.kotlin), sink: EventSinkBridge(sink))))
  }

  /// Answers a pending confirmation and continues the run.
  public func resume(_ decision: ConfirmationDecision) -> RunStream {
    RunStream(handle.startResume(decision: decision.kotlin, sink: nil))
  }

  public func resume(
    _ decision: ConfirmationDecision,
    sink: @escaping @Sendable (Event) -> Void
  ) async -> RunOutcome {
    await awaitRunOutcome(
      KotlinRef(handle.startResume(decision: decision.kotlin, sink: EventSinkBridge(sink))))
  }

  /// Resolves the barrier left by a write whose outcome was unknown, inside the run that hit it.
  public func recover(actionKey: String, resolution: RecoveryResolution) -> RunStream {
    RunStream(
      handle.startRecover(actionKey: actionKey, resolution: resolution.kotlin, sink: nil))
  }

  public func recover(
    actionKey: String,
    resolution: RecoveryResolution,
    sink: @escaping @Sendable (Event) -> Void
  ) async -> RunOutcome {
    await awaitRunOutcome(
      KotlinRef(
        handle.startRecover(
          actionKey: actionKey, resolution: resolution.kotlin, sink: EventSinkBridge(sink))))
  }

  /// Resolves the barrier left by a write of an **earlier** run, after a recreation.
  /// `.abort` is refused with `.invalidArgument`.
  ///
  /// Cancellable the same way `open()` is: a cancelled task cancels the operation, which reports
  /// `.cancelled`.
  public func reconcile(actionKey: String, resolution: RecoveryResolution) async
    -> ReconcileOutcome
  {
    let reconcile = KotlinRef(
      handle.startReconcile(actionKey: actionKey, resolution: resolution.kotlin))
    do {
      return ReconcileOutcome.from(
        try await withTaskCancellationHandler {
          try await reconcile.value.`await`()
        } onCancel: {
          reconcile.value.cancel()
        })
    } catch {
      return ReconcileOutcome(
        result: isKotlinCancellation(error)
          ? .cancelled : .unknown(String(describing: error)),
        lateCompletions: 0)
    }
  }

  /// Ends the run behind `stream`. Idempotent; a run that already finished keeps its outcome.
  ///
  /// Not actor-isolated: cancelling must be callable from a cancellation handler, which cannot
  /// await.
  public nonisolated func cancel(_ stream: RunStream) { stream.cancel() }

  // MARK: State

  /// The authoritative state as of now, or nil before the session has been opened or run.
  public var currentSnapshot: SessionSnapshot? {
    handle.currentSnapshot().map(SessionSnapshot.from)
  }

  /// Every change to the authoritative state, conflated: a slow consumer sees the latest value,
  /// never a backlog. The first value arrives on subscription. Ending the stream — by breaking out
  /// of the loop, or by cancelling the consuming task — cancels the subscription.
  ///
  /// The stream keeps the newest value only (R-113). The Kotlin observer yields as soon as core's
  /// `StateFlow` emits, so upstream conflation says nothing about what a paused Swift consumer
  /// finds waiting for it; an unbounded stream would hand it the oldest queued revision instead of
  /// the current state.
  public var snapshots: AsyncStream<SessionSnapshot?> {
    let slot = SendableSlot<KSubscription>()
    return AsyncStream<SessionSnapshot?>(bufferingPolicy: .bufferingNewest(1)) { continuation in
      let observer = SnapshotObserverBridge(
        onSnapshot: { continuation.yield($0) },
        onFinished: { continuation.finish() }
      )
      slot.put(handle.observeSnapshots(observer: observer))
      continuation.onTermination = { _ in slot.take()?.cancel() }
    }
  }
}

extension UserPart {
  var kotlin: KHostUserPart {
    switch self {
    case .text(let text): return KHostUserPart.companion.text(text: text)
    case .image(let ref):
      return KHostUserPart.companion.image(
        id: ref.id, mediaType: ref.mediaType, byteCount: ref.byteCount, sha256: ref.sha256)
    }
  }
}

extension ImageInput {
  var kotlin: KHostImageInput {
    KHostImageInput(
      mediaTypes: mediaTypes,
      maxImagesPerRequest: Int32(clamping: maxImagesPerRequest),
      maxBytesPerImage: maxBytesPerImage,
      maxBytesPerRequest: maxBytesPerRequest)
  }
}
