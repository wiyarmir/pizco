// Direct-export probe: this file is NEVER expected to compile.
//
// `run.sh` type-checks it on its own (`swiftc -typecheck`) and captures the compiler's diagnostics
// verbatim into `direct-probe.log`. That log is the artefact: ADR 0006 may cite only limitations
// that actually appear in it. Every construct below is the natural Swift a host would write if it
// used `pizco-core` directly, instead of a hand-written wrapper like `ProbeSession`.
//
// The framework exports `:pizco-core`, `:pizco-testing`, `arrow-core` and `kotlinx-coroutines-core`
// explicitly, so anything missing from `PizcoProbe.h` is a Kotlin/Native export limitation, never a
// build oversight.

import Foundation
import PizcoProbe

// Each probe is its own function: a type error in one statement poisons inference for the rest of
// its function, so keeping them separate is what makes every limitation show up in the log at once.

// 1. The value class `@JvmInline value class SessionId(val value: String)`.
func probeValueClass() -> String {
    let sessionId = SessionId(value: "probe")
    return sessionId.value
}

// 2. Kotlin constructors and factories with defaulted parameters: in Kotlin these are
//    `ScriptedModelAdapter(steps)` and `echoTool()`.
func probeDefaultArguments() -> (ScriptedModelAdapter, Tool) {
    let adapter = ScriptedModelAdapter(
        steps: [ScriptedModelAdapter.Companion.shared.text(text: "Done!")]
    )
    return (adapter, FakeToolsKt.echoTool())
}

// 3. `ToolRegistry.build { add(...) }` and `SessionConfig`, which has eleven defaulted parameters.
func probeSessionConfig(adapter: ModelAdapter, tool: Tool) -> SessionConfig {
    let tools = ToolRegistry.Companion.shared.build { builder in _ = builder.add(tool: tool) }
    return SessionConfig(adapter: adapter, tools: tools, instructions: "probe")
}

// 4. `suspend fun open(): Either<StoreFailure, SessionSnapshot>` awaited as Swift async, with the
//    Arrow `Either` inspected and its left side matched against a `StoreFailure` subclass.
func probeEither(session: Session) async throws -> SessionSnapshot? {
    let opened = try await session.open()
    if let conflict = opened.leftOrNull() as? StoreFailureConflict { print(conflict.current as Any) }
    return opened.getOrNull()
}

// 5. `suspend fun send(text: String, events: EventSink? = null): RunResult` called without the
//    defaulted `events`.
func probeSuspendWithDefault(session: Session) async throws -> RunResult {
    try await session.send(text: "hi")
}

// 6. An exhaustive `switch` over the sealed `RunResult` hierarchy — all seven subclasses, no
//    `default`.
func probeSealedResult(result: RunResult) -> String {
    switch result {
    case let completed as RunResultCompleted: return completed.text
    case let awaitingInput as RunResultAwaitingInput: return awaitingInput.question
    case let confirmation as RunResultAwaitingConfirmation: return "\(confirmation.pending)"
    case let exhausted as RunResultExhausted: return "\(exhausted.limit)"
    case let failed as RunResultFailed: return "\(failed.failure)"
    case let recovery as RunResultRecoveryRequired: return "\(recovery.action)"
    case let busy as RunResultBusy: return "\(busy.runId)"
    }
}

// 7. A `StateFlow`-typed member: its typed current value, and collecting the stream.
func probeFlow(session: Session) async -> SessionSnapshot? {
    let snapshots: StateFlow = session.snapshots
    for await emitted in snapshots { print(emitted) }
    return snapshots.value
}

// 8. An `EventSink` — a Kotlin `fun interface` with a single `suspend` method — written as the
//    closure a Swift host would expect from a SAM type.
func probeFunInterface(session: Session) async throws -> RunResult {
    let sink = EventSink { event in
        if let started = event as? RunEventActionStarted { print(started.toolName) }
    }
    return try await session.send(text: "again", events: sink)
}

// 9. A domain `Tool` implemented in Swift. In Kotlin, `execute` is
//    `context(raise: Raise<ToolFailure>) suspend fun execute(input: I, context: ToolContext): O`,
//    and the interface is generic in its input and output types.
final class SwiftTool: Tool {
    var name: String { "swift_tool" }
    var version: Int32 { 1 }
    var description_: String { "a tool written in Swift" }
    var kind: ToolKind { ToolKind.read }
    var inputSchema: SchemaObj { SchemaObj(properties: [:], required: [], description: nil) }
    var inputSerializer: any Kotlinx_serialization_coreKSerializer { fatalError("spike") }
    var outputSerializer: any Kotlinx_serialization_coreKSerializer { fatalError("spike") }

    func validate(input: EchoInput) -> ValidationResult { ValidationResultValid() }

    func operationKey(input: EchoInput) -> String? { nil }

    func execute(input: EchoInput, context: ToolContext, raise: any Arrow_coreRaise) async throws
        -> EchoOutput
    {
        EchoOutput(echoed: input.text)
    }
}

// 10. Calling the tool contract from Swift. In Kotlin this is
//     `context(raise: Raise<ToolFailure>) suspend fun execute(input: I, context: ToolContext): O`.
func probeContextParameter(tool: Tool, context: ToolContext) async throws -> Any? {
    try await tool.execute(input: EchoInput(text: "hi"), context: context)
}
