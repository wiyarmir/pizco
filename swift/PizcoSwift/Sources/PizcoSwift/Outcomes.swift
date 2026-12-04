import Foundation
import PizcoKotlin

//
//  Outcomes.swift — the Kotlin vocabulary, as Swift values.
//
//  The classic Objective-C export imports a Kotlin `enum class` as a *class* with one static
//  instance per entry, so a `switch` over it needs a `default`. Every enum below is therefore
//  converted by an explicit function with an `.unknown(rawName)` case, and `ConsumerSubsetTests`
//  asserts that no Kotlin entry maps to it (spec §4 item 19): a new Kotlin kind fails the Swift
//  suite instead of compiling silently.
//
//  Shape, and a deviation from the task brief worth naming: `RunOutcome`, `OpenOutcome`,
//  `ReconcileOutcome` and `Event` are **structs** carrying a Swift enum with associated values
//  (`result` / `kind`) beside the fields their Kotlin counterparts set for every kind — `runId`,
//  `usage`, `lateCompletions` and the two detachment notes. A single enum would have to repeat
//  those five fields in nine cases.
//

// MARK: - Plain enums

public enum ToolKind: Sendable, Equatable {
  case read
  case write
  case unknown(String)

  static func from(_ kind: KToolKind) -> ToolKind {
    switch kind.name {
    case "READ": return .read
    case "WRITE": return .write
    default: return .unknown(kind.name)
    }
  }

  var kotlin: KToolKind {
    switch self {
    case .write: return KToolKind.write
    default: return KToolKind.read
    }
  }

  static var allKotlinValues: [KToolKind] { kotlinArrayToList(KToolKind.values()) }
}

public enum ToolResultKind: Sendable, Equatable {
  case success
  case failure
  case uncertain
  case unknown(String)

  static func from(_ kind: KToolResultKind) -> ToolResultKind {
    switch kind.name {
    case "SUCCESS": return .success
    case "FAILURE": return .failure
    case "UNCERTAIN": return .uncertain
    default: return .unknown(kind.name)
    }
  }

  static var allKotlinValues: [KToolResultKind] {
    kotlinArrayToList(KToolResultKind.values())
  }
}

public enum RetryHint: Sendable, Equatable {
  case never
  case adjustArguments
  case later
  case unknown(String)

  static func from(_ hint: KRetryHint) -> RetryHint {
    switch hint.name {
    case "NEVER": return .never
    case "ADJUST_ARGUMENTS": return .adjustArguments
    case "LATER": return .later
    default: return .unknown(hint.name)
    }
  }

  var kotlin: KRetryHint {
    switch self {
    case .adjustArguments: return KRetryHint.adjustArguments
    case .later: return KRetryHint.later
    default: return KRetryHint.never
    }
  }

  static var allKotlinValues: [KRetryHint] { kotlinArrayToList(KRetryHint.values()) }
}

public enum PolicyOutcomeKind: Sendable, Equatable {
  case allow
  case deny
  case requireConfirmation
  case unknown(String)

  static func from(_ kind: KPolicyOutcomeKind) -> PolicyOutcomeKind {
    switch kind.name {
    case "ALLOW": return .allow
    case "DENY": return .deny
    case "REQUIRE_CONFIRMATION": return .requireConfirmation
    default: return .unknown(kind.name)
    }
  }

  static var allKotlinValues: [KPolicyOutcomeKind] {
    kotlinArrayToList(KPolicyOutcomeKind.values())
  }
}

public enum ConfirmationDecisionKind: Sendable, Equatable {
  case approve
  case reject
  case unknown(String)

  static func from(_ kind: KConfirmationDecisionKind) -> ConfirmationDecisionKind {
    switch kind.name {
    case "APPROVE": return .approve
    case "REJECT": return .reject
    default: return .unknown(kind.name)
    }
  }

  var kotlin: KConfirmationDecisionKind {
    switch self {
    case .approve: return KConfirmationDecisionKind.approve
    default: return KConfirmationDecisionKind.reject
    }
  }

  static var allKotlinValues: [KConfirmationDecisionKind] {
    kotlinArrayToList(KConfirmationDecisionKind.values())
  }
}

public enum RecoveryResolutionKind: Sendable, Equatable {
  case succeeded
  case didNotHappen
  case abort
  case unknown(String)

  static func from(_ kind: KRecoveryResolutionKind) -> RecoveryResolutionKind {
    switch kind.name {
    case "SUCCEEDED": return .succeeded
    case "DID_NOT_HAPPEN": return .didNotHappen
    case "ABORT": return .abort
    default: return .unknown(kind.name)
    }
  }

  static var allKotlinValues: [KRecoveryResolutionKind] {
    kotlinArrayToList(KRecoveryResolutionKind.values())
  }
}

/// What the host tells the runtime about an action awaiting confirmation.
///
/// A prompt the user dismissed is `.reject`, never a cancellation: `DecisionCompletion.cancelled()`
/// on the Kotlin side cancels the whole **run** (see `PizcoPolicy`).
public enum ConfirmationDecision: Sendable, Equatable {
  case approve(actionKey: String)
  case reject(actionKey: String, reason: String?)

  var kotlin: KConfirmationDecision {
    switch self {
    case .approve(let key):
      return KConfirmationDecision(kind: .approve, actionKey: key, reason: nil)
    case .reject(let key, let reason):
      return KConfirmationDecision(kind: .reject, actionKey: key, reason: reason)
    }
  }
}

/// How a write whose outcome was unknown really ended.
///
/// `.abort` is refused by `Session.reconcile` (`INVALID_ARGUMENT`); it exists because the Kotlin
/// enum has it and the parity test walks every entry.
public enum RecoveryResolution: Sendable, Equatable {
  case succeeded(output: JSONValue)
  case didNotHappen(message: String)
  case abort

  var kotlin: KRecoveryResolution {
    switch self {
    case .succeeded(let output):
      return KRecoveryResolution(kind: .succeeded, outputJson: output.jsonString, message: nil)
    case .didNotHappen(let message):
      return KRecoveryResolution(kind: .didNotHappen, outputJson: nil, message: message)
    case .abort:
      return KRecoveryResolution(kind: .abort, outputJson: nil, message: nil)
    }
  }
}

// MARK: - Store, create and run failures

public enum StoreError: Error, Sendable, Equatable {
  case conflict(message: String, currentRevision: Int64?)
  case incompatibleFormat(message: String)
  case io(message: String)
  case revisionMismatch(message: String)
  case unknown(String)

  static func from(_ error: KStoreError) -> StoreError {
    switch error.kind.name {
    case "CONFLICT":
      return .conflict(message: error.message, currentRevision: error.currentRevision?.int64Value)
    case "INCOMPATIBLE_FORMAT": return .incompatibleFormat(message: error.message)
    case "IO": return .io(message: error.message)
    case "REVISION_MISMATCH": return .revisionMismatch(message: error.message)
    default: return .unknown(error.kind.name)
    }
  }

  static var allKotlinValues: [KStoreErrorKind] {
    kotlinArrayToList(KStoreErrorKind.values())
  }
}

public enum CreateError: Error, Sendable, Equatable {
  case reservedToolName(toolName: String?, message: String)
  case invalidConfig(message: String)
  case unknown(String)

  static func from(_ error: KCreateError) -> CreateError {
    switch error.kind.name {
    case "RESERVED_TOOL_NAME":
      return .reservedToolName(toolName: error.toolName, message: error.message)
    case "INVALID_CONFIG": return .invalidConfig(message: error.message)
    default: return .unknown(error.kind.name)
    }
  }

  static var allKotlinValues: [KCreateErrorKind] {
    kotlinArrayToList(KCreateErrorKind.values())
  }
}

/// One tool the registry refused. `path` points into the tool's JSON schema when the construct
/// itself is outside core's subset.
public struct RegistrationIssue: Sendable, Equatable {
  public let toolName: String
  public let path: String?
  public let message: String

  static func from(_ error: KRegistrationError) -> RegistrationIssue {
    RegistrationIssue(toolName: error.name, path: error.path, message: error.message)
  }
}

/// Why `Session` could not be created.
public enum CreateFailure: Error, Sendable, Equatable {
  /// The tool registry rejected one or more bindings before a session was attempted.
  case registration([RegistrationIssue])
  /// The session itself was refused.
  case create(CreateError)
  /// The model adapter could not be built (`Adapters.http` with a blank base URL or model, or a
  /// negative image limit).
  case adapter(String)
}

public struct RunFailure: Sendable, Equatable {
  public let code: String
  public let message: String

  /// Public so a consumer can construct the value it is given — a host that maps a `RunResult` to
  /// its own vocabulary has to be able to state the shape it is mapping (R-220).
  public init(code: String, message: String) {
    self.code = code
    self.message = message
  }

  static func from(_ failure: KRunFailure) -> RunFailure {
    RunFailure(code: failure.code, message: failure.message)
  }
}

// MARK: - Value shapes

public struct BudgetUsage: Sendable, Equatable {
  public let turns: Int
  public let toolCalls: Int
  public let repairs: Int
  public let elapsedMillis: Int64

  static func from(_ usage: KBudgetUsage) -> BudgetUsage {
    BudgetUsage(
      turns: Int(usage.turns),
      toolCalls: Int(usage.toolCalls),
      repairs: Int(usage.repairs),
      elapsedMillis: usage.elapsedMillis
    )
  }
}

/// Core's budgets with the durations flattened to milliseconds. Defaults match core's own.
public struct Budgets: Sendable, Equatable {
  public var maxTurns: Int
  public var maxToolCalls: Int
  public var maxRepairs: Int
  public var wallDeadlineMillis: Int64
  public var maxArgumentBytes: Int
  public var maxToolResultBytes: Int
  /// The cap on one generation's output tokens; `0` is core's own default of "unset".
  ///
  /// A run bounded in wall time and not in tokens has not bounded a generation at all: the llama
  /// adapter forwards an absent cap to the shim as "no cap", and the generation then runs to the
  /// context or to the deadline (R-225).
  public var maxOutputTokens: Int32

  public init(
    maxTurns: Int = 8,
    maxToolCalls: Int = 8,
    maxRepairs: Int = 1,
    wallDeadlineMillis: Int64 = 60_000,
    maxArgumentBytes: Int = 16_384,
    maxToolResultBytes: Int = 16_384,
    maxOutputTokens: Int32 = 0
  ) {
    self.maxTurns = maxTurns
    self.maxToolCalls = maxToolCalls
    self.maxRepairs = maxRepairs
    self.wallDeadlineMillis = wallDeadlineMillis
    self.maxArgumentBytes = maxArgumentBytes
    self.maxToolResultBytes = maxToolResultBytes
    self.maxOutputTokens = maxOutputTokens
  }

  var kotlin: KBudgets {
    KBudgets(
      maxTurns: Int32(maxTurns),
      maxToolCalls: Int32(maxToolCalls),
      maxRepairs: Int32(maxRepairs),
      wallDeadlineMillis: wallDeadlineMillis,
      maxArgumentBytes: Int32(maxArgumentBytes),
      maxToolResultBytes: Int32(maxToolResultBytes),
      maxOutputTokens: maxOutputTokens
    )
  }
}

public struct SessionConfig: Sendable, Equatable {
  public var instructions: String
  public var budgets: Budgets
  public var deduplicateWrites: Bool
  public var maxTranscriptMessages: Int

  public init(
    instructions: String,
    budgets: Budgets = Budgets(),
    deduplicateWrites: Bool = true,
    maxTranscriptMessages: Int = 64
  ) {
    self.instructions = instructions
    self.budgets = budgets
    self.deduplicateWrites = deduplicateWrites
    self.maxTranscriptMessages = maxTranscriptMessages
  }

  var kotlin: KSessionConfig {
    KSessionConfig(
      instructions: instructions,
      budgets: budgets.kotlin,
      deduplicateWrites: deduplicateWrites,
      maxTranscriptMessages: Int32(maxTranscriptMessages)
    )
  }
}

public struct PendingConfirmation: Sendable, Equatable {
  public let actionId: String
  public let actionKey: String
  public let toolName: String
  public let toolVersion: Int
  public let argumentsJson: String
  public let prompt: String
  public let createdAtEpochMillis: Int64
  public let expiresAtEpochMillis: Int64?

  static func from(_ pending: KPendingConfirmation) -> PendingConfirmation {
    PendingConfirmation(
      actionId: pending.actionId,
      actionKey: pending.actionKey,
      toolName: pending.toolName,
      toolVersion: Int(pending.toolVersion),
      argumentsJson: pending.argumentsJson,
      prompt: pending.prompt,
      createdAtEpochMillis: pending.createdAtEpochMillis,
      expiresAtEpochMillis: pending.expiresAtEpochMillis?.int64Value
    )
  }
}

public struct RecoveryRequest: Sendable, Equatable {
  public let actionId: String
  public let actionKey: String
  public let toolName: String
  public let toolVersion: Int
  public let argumentsJson: String
  public let idempotencyKey: String

  static func from(_ request: KRecoveryRequest) -> RecoveryRequest {
    RecoveryRequest(
      actionId: request.actionId,
      actionKey: request.actionKey,
      toolName: request.toolName,
      toolVersion: Int(request.toolVersion),
      argumentsJson: request.argumentsJson,
      idempotencyKey: request.idempotencyKey
    )
  }
}

/// A write the runtime could not resolve. `reconcileAddressable` is false while the action belongs
/// to the still-active run: that one is resolved with `Session.recover`, not `Session.reconcile`.
public struct UnresolvedAction: Sendable, Equatable {
  public let actionId: String
  public let actionKey: String
  public let toolName: String
  public let toolVersion: Int
  public let argumentsJson: String
  public let idempotencyKey: String
  public let status: String
  public let reconcileAddressable: Bool

  static func from(_ action: KUnresolvedAction) -> UnresolvedAction {
    UnresolvedAction(
      actionId: action.actionId,
      actionKey: action.actionKey,
      toolName: action.toolName,
      toolVersion: Int(action.toolVersion),
      argumentsJson: action.argumentsJson,
      idempotencyKey: action.idempotencyKey,
      status: action.status,
      reconcileAddressable: action.reconcileAddressable
    )
  }
}

public struct RunSummary: Sendable, Equatable {
  public let runId: String
  public let outcome: String
  public let failureCode: String?
  public let message: String?
  public let usage: BudgetUsage
  public let finishedAtEpochMillis: Int64

  static func from(_ record: KRunSummaryRecord) -> RunSummary {
    RunSummary(
      runId: record.runId,
      outcome: record.outcome,
      failureCode: record.failureCode,
      message: record.message,
      usage: BudgetUsage.from(record.usage),
      finishedAtEpochMillis: record.finishedAtEpochMillis
    )
  }
}

public struct SessionSnapshot: Sendable, Equatable {
  public let sessionId: String
  public let revision: Int64
  public let modelId: String
  public let transcriptSize: Int
  public let cumulativeUsage: BudgetUsage
  public let pendingConfirmation: PendingConfirmation?
  public let unresolvedActions: [UnresolvedAction]
  public let lastRun: RunSummary?
  public let droppedMessages: Int
  /// The whole core session state, canonically encoded — the escape hatch for anything the
  /// flattened fields above do not carry.
  public let stateJson: String

  static func from(_ snapshot: KSessionSnapshot) -> SessionSnapshot {
    SessionSnapshot(
      sessionId: snapshot.sessionId,
      revision: snapshot.revision,
      modelId: snapshot.modelId,
      transcriptSize: Int(snapshot.transcriptSize),
      cumulativeUsage: BudgetUsage.from(snapshot.cumulativeUsage),
      pendingConfirmation: snapshot.pendingConfirmation.map(PendingConfirmation.from),
      unresolvedActions: snapshot.unresolvedActions.map(UnresolvedAction.from),
      lastRun: snapshot.lastRun.map(RunSummary.from),
      droppedMessages: Int(snapshot.droppedMessages),
      stateJson: snapshot.stateJson
    )
  }
}

// MARK: - Run outcome

public enum RunResult: Sendable, Equatable {
  case completed(text: String)
  case awaitingInput(question: String)
  case awaitingConfirmation(PendingConfirmation?)
  case exhausted(limit: String)
  case failed(RunFailure?)
  case recoveryRequired(RecoveryRequest?)
  case busy
  case cancelled
  case closed
  case unknown(String)

  static func from(_ outcome: KRunOutcome) -> RunResult {
    switch outcome.kind.name {
    case "COMPLETED": return .completed(text: outcome.text ?? "")
    case "AWAITING_INPUT": return .awaitingInput(question: outcome.question ?? "")
    case "AWAITING_CONFIRMATION":
      return .awaitingConfirmation(outcome.pendingConfirmation.map(PendingConfirmation.from))
    case "EXHAUSTED": return .exhausted(limit: outcome.exhaustedLimit ?? "")
    case "FAILED": return .failed(outcome.failure.map(RunFailure.from))
    case "RECOVERY_REQUIRED": return .recoveryRequired(outcome.recovery.map(RecoveryRequest.from))
    case "BUSY": return .busy
    case "CANCELLED": return .cancelled
    case "CLOSED": return .closed
    default: return .unknown(outcome.kind.name)
    }
  }

  static var allKotlinValues: [KRunOutcomeKind] {
    kotlinArrayToList(KRunOutcomeKind.values())
  }
}

public struct RunOutcome: Sendable, Equatable {
  public let result: RunResult
  /// Null exactly when core never assigned one: a run cancelled or closed before it started.
  public let runId: String?
  public let usage: BudgetUsage?
  /// Set when a push sink threw; the run kept going without it.
  public let hostCallbackFailure: String?
  /// Set when the event stream was detached because its consumer stalled.
  public let sinkDetached: String?
  /// Host completions this run's bridges made after the call had already been decided (R-86).
  public let lateCompletions: Int

  static func from(_ outcome: KRunOutcome) -> RunOutcome {
    RunOutcome(
      result: RunResult.from(outcome),
      runId: outcome.runId,
      usage: outcome.usage.map(BudgetUsage.from),
      hostCallbackFailure: outcome.hostCallbackFailure,
      sinkDetached: outcome.sinkDetached,
      lateCompletions: Int(outcome.lateCompletions)
    )
  }
}

// MARK: - Open outcome

public enum OpenResult: Sendable, Equatable {
  case opened(SessionSnapshot?)
  case storeConflict(StoreError?)
  case storeIncompatibleFormat(StoreError?)
  case storeIo(StoreError?)
  case storeError(StoreError?)
  case cancelled
  case closed
  case unknown(String)

  static func from(_ outcome: KOpenOutcome) -> OpenResult {
    let error = outcome.error.map(StoreError.from)
    switch outcome.kind.name {
    case "OPENED": return .opened(outcome.snapshot.map(SessionSnapshot.from))
    case "STORE_CONFLICT": return .storeConflict(error)
    case "STORE_INCOMPATIBLE_FORMAT": return .storeIncompatibleFormat(error)
    case "STORE_IO": return .storeIo(error)
    case "STORE_ERROR": return .storeError(error)
    case "CANCELLED": return .cancelled
    case "CLOSED": return .closed
    default: return .unknown(outcome.kind.name)
    }
  }

  static var allKotlinValues: [KOpenOutcomeKind] {
    kotlinArrayToList(KOpenOutcomeKind.values())
  }
}

public struct OpenOutcome: Sendable, Equatable {
  public let result: OpenResult
  public let lateCompletions: Int

  static func from(_ outcome: KOpenOutcome) -> OpenOutcome {
    OpenOutcome(
      result: OpenResult.from(outcome),
      lateCompletions: Int(outcome.lateCompletions)
    )
  }
}

// MARK: - Reconcile outcome

public enum ReconcileResult: Sendable, Equatable {
  case reconciled(SessionSnapshot?)
  case notFound
  case notUnresolved(message: String?)
  case busy
  case storeConflict(StoreError?)
  case storeIncompatibleFormat(StoreError?)
  case storeIo(StoreError?)
  case storeError(StoreError?)
  case invalidArgument(message: String?)
  case cancelled
  case closed
  case unknown(String)

  static func from(_ outcome: KReconcileOutcome) -> ReconcileResult {
    let error = outcome.error.map(StoreError.from)
    switch outcome.kind.name {
    case "RECONCILED": return .reconciled(outcome.snapshot.map(SessionSnapshot.from))
    case "NOT_FOUND": return .notFound
    case "NOT_UNRESOLVED": return .notUnresolved(message: outcome.message)
    case "BUSY": return .busy
    case "STORE_CONFLICT": return .storeConflict(error)
    case "STORE_INCOMPATIBLE_FORMAT": return .storeIncompatibleFormat(error)
    case "STORE_IO": return .storeIo(error)
    case "STORE_ERROR": return .storeError(error)
    case "INVALID_ARGUMENT": return .invalidArgument(message: outcome.message)
    case "CANCELLED": return .cancelled
    case "CLOSED": return .closed
    default: return .unknown(outcome.kind.name)
    }
  }

  static var allKotlinValues: [KReconcileOutcomeKind] {
    kotlinArrayToList(KReconcileOutcomeKind.values())
  }
}

public struct ReconcileOutcome: Sendable, Equatable {
  public let result: ReconcileResult
  public let lateCompletions: Int

  static func from(_ outcome: KReconcileOutcome) -> ReconcileOutcome {
    ReconcileOutcome(
      result: ReconcileResult.from(outcome),
      lateCompletions: Int(outcome.lateCompletions)
    )
  }
}

// MARK: - Events

public enum EventKind: Sendable, Equatable {
  case runStarted
  case turnStarted(allowedTools: [String])
  case textDelta(String)
  /// The message core accepted, and how many tool calls it carried: core's own count, which
  /// grading takes its response boundaries and its argument grades from (R-207).
  case assistantMessage(String, actions: Int)
  case repairRequested(reason: String)
  case actionRejected(actionId: String?, actionKey: String?, toolName: String?, reason: String)
  case actionValidated(
    actionId: String?, actionKey: String?, toolName: String?, argumentsJson: String)
  case confirmationRequired(
    actionId: String?, actionKey: String?, toolName: String?, argumentsJson: String, prompt: String)
  case actionStarted(actionId: String?, actionKey: String?, toolName: String?)
  case actionDeduplicated(actionId: String?, actionKey: String?, reason: String)
  case actionCompleted(actionId: String?, actionKey: String?, resultJson: String)
  case runFinished(RunOutcome?)
  case unknown(String)

  static func from(_ event: KEvent) -> EventKind {
    switch event.kind.name {
    case "RUN_STARTED":
      return .runStarted
    case "TURN_STARTED":
      let names = event.reason ?? ""
      return .turnStarted(allowedTools: names.isEmpty ? [] : names.components(separatedBy: ","))
    case "TEXT_DELTA":
      return .textDelta(event.text ?? "")
    case "ASSISTANT_MESSAGE":
      return .assistantMessage(event.text ?? "", actions: event.reason.flatMap(Int.init) ?? 0)
    case "REPAIR_REQUESTED":
      return .repairRequested(reason: event.reason ?? "")
    case "ACTION_REJECTED":
      return .actionRejected(
        actionId: event.actionId, actionKey: event.actionKey, toolName: event.toolName,
        reason: event.reason ?? "")
    case "ACTION_VALIDATED":
      return .actionValidated(
        actionId: event.actionId, actionKey: event.actionKey, toolName: event.toolName,
        argumentsJson: event.argumentsJson ?? "{}")
    case "CONFIRMATION_REQUIRED":
      return .confirmationRequired(
        actionId: event.actionId, actionKey: event.actionKey, toolName: event.toolName,
        argumentsJson: event.argumentsJson ?? "{}", prompt: event.reason ?? "")
    case "ACTION_STARTED":
      return .actionStarted(
        actionId: event.actionId, actionKey: event.actionKey, toolName: event.toolName)
    case "ACTION_DEDUPLICATED":
      return .actionDeduplicated(
        actionId: event.actionId, actionKey: event.actionKey, reason: event.reason ?? "")
    case "ACTION_COMPLETED":
      return .actionCompleted(
        actionId: event.actionId, actionKey: event.actionKey, resultJson: event.resultJson ?? "{}")
    case "RUN_FINISHED":
      return .runFinished(event.outcome.map(RunOutcome.from))
    default:
      return .unknown(event.kind.name)
    }
  }

  static var allKotlinValues: [KEventKind] { kotlinArrayToList(KEventKind.values()) }
}

public struct Event: Sendable, Equatable {
  public let kind: EventKind
  /// Null only on a synthesised `runFinished` whose run core never started.
  public let runId: String?

  static func from(_ event: KEvent) -> Event {
    Event(kind: EventKind.from(event), runId: event.runId)
  }
}
