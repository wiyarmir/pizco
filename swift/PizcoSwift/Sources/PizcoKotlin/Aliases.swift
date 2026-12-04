//
//  Aliases.swift
//  PizcoKotlin — the only module that sees the generated `Pizco` framework by its own names.
//
//  The framework exports a class whose Swift name is `Pizco`, which shadows the module name, so
//  `Pizco.RunOutcome` resolves to that class and fails. `PizcoSwift` therefore cannot declare a
//  Swift `RunOutcome` and still reach the Kotlin one. This module has no such declarations, so
//  every name below resolves to the framework's, and `PizcoSwift` addresses them as `K…`.
//
//  Nothing here adapts anything: it is a renaming layer and must stay one.
//

import Foundation
import Pizco

// Entry point and handles.
public typealias KPizco = Pizco
public typealias KCreateOutcome = CreateOutcome
public typealias KCreateError = CreateError
public typealias KCreateErrorKind = CreateErrorKind
public typealias KSessionHandle = SessionHandle
public typealias KOpenHandle = OpenHandle
public typealias KRunHandle = RunHandle
public typealias KReconcileHandle = ReconcileHandle
public typealias KSubscription = Subscription

// Adapters.
public typealias KAdapters = Adapters
public typealias KAdapterOutcome = AdapterOutcome
public typealias KModelAdapterHandle = ModelAdapterHandle
public typealias KModelAdapterHandler = ModelAdapterHandler
public typealias KModelEmitter = ModelEmitter
public typealias KEmitAck = EmitAck

// The shared llama.cpp action protocol (design §3.3), consumed by `PizcoLlama` and replayed
// against the committed fixtures by the parity suite.
public typealias KLlamaBridge = LlamaBridge
public typealias KLlamaExtractor = LlamaExtractor

// The one grading algorithm of design §6.2, as a string bridge (R-202).
public typealias KLlamaGradingBridge = LlamaGradingBridge

// Tools.
public typealias KToolRegistryHandle = ToolRegistryHandle
public typealias KToolBinding = ToolBinding
public typealias KToolDefinition = ToolDefinition
public typealias KToolKind = ToolKind
public typealias KToolHandler = ToolHandler
public typealias KToolCompletion = ToolCompletion
public typealias KToolContext = ToolContext
public typealias KToolResultKind = ToolResultKind
public typealias KValidationOutcome = ValidationOutcome
public typealias KRetryHint = RetryHint
public typealias KRegistrationOutcome = RegistrationOutcome
public typealias KRegistrationError = RegistrationError

// Images (P-13).
public typealias KHostUserPart = HostUserPart
public typealias KHostImageInput = HostImageInput
public typealias KImageSourceHandler = ImageSourceHandler
public typealias KImageOpenCompletion = ImageOpenCompletion
public typealias KImageReaderHandler = ImageReaderHandler
public typealias KImageChunkCompletion = ImageChunkCompletion

// Store.
public typealias KSessionStoreHandler = SessionStoreHandler
public typealias KLoadCompletion = LoadCompletion
public typealias KCasCompletion = CasCompletion

// Policy.
public typealias KPolicyHandler = PolicyHandler
public typealias KDecisionCompletion = DecisionCompletion
public typealias KActionToDecide = ActionToDecide
public typealias KPolicyOutcomeKind = PolicyOutcomeKind

// Events and outcomes.
public typealias KEvent = Event
public typealias KEventKind = EventKind
public typealias KEventSink = EventSink
public typealias KSnapshotObserver = SnapshotObserver
public typealias KRunOutcome = RunOutcome
public typealias KRunOutcomeKind = RunOutcomeKind
public typealias KRunFailure = RunFailure
public typealias KOpenOutcome = OpenOutcome
public typealias KOpenOutcomeKind = OpenOutcomeKind
public typealias KReconcileOutcome = ReconcileOutcome
public typealias KReconcileOutcomeKind = ReconcileOutcomeKind
public typealias KStoreError = StoreError
public typealias KStoreErrorKind = StoreErrorKind

// Session shapes.
public typealias KSessionConfig = SessionConfig
public typealias KBudgets = Budgets
public typealias KBudgetUsage = BudgetUsage
public typealias KSessionSnapshot = SessionSnapshot
public typealias KPendingConfirmation = PendingConfirmation
public typealias KUnresolvedAction = UnresolvedAction
public typealias KRunSummaryRecord = RunSummaryRecord
public typealias KConfirmationDecision = ConfirmationDecision
public typealias KConfirmationDecisionKind = ConfirmationDecisionKind
public typealias KRecoveryRequest = RecoveryRequest
public typealias KRecoveryResolution = RecoveryResolution
public typealias KRecoveryResolutionKind = RecoveryResolutionKind

// Runtime.
public typealias KHostCancelToken = HostCancelToken
public typealias KKotlinEnum = KotlinEnum

/// `values()` of a Kotlin enum, as a Swift array. `KotlinArray` is an Objective-C lightweight
/// generic with an index-based accessor and no `Sequence` conformance of its own.
public func kotlinArrayToList<T>(_ array: KotlinArray<T>) -> [T] {
  (0..<array.size).compactMap { array.get(index: $0) }
}

// Boxed Kotlin primitives, as the classic export renders nullable numbers.
public typealias KLong = KotlinLong
public typealias KInt = KotlinInt
public typealias KDouble = KotlinDouble

public typealias KKotlinCancellationException = KotlinCancellationException

/// True when a Kotlin `CancellationException` reached Swift as an `NSError`.
///
/// The generated header marks every exported `suspend` function "converts instances of
/// CancellationException to errors": the Kotlin exception travels in the error's
/// `kotlinException` slot. Callers turn this into an outcome, never into a thrown error.
public func isKotlinCancellation(_ error: any Error) -> Bool {
  (error as NSError).kotlinException is KotlinCancellationException
}
