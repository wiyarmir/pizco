import Foundation
import PizcoKotlin
import PizcoScripted
@testable import PizcoSwift
import Testing

//
//  The consumer subset of spec §4, items 1–7 and 19, run against the packaged release
//  XCFramework through SwiftPM. Every test asserts a domain effect — the store's state JSON, the
//  tool's own records, the event sequence — not only the outcome's text.
//

@Suite("Consumer subset (items 1-7, 19)")
struct ConsumerSubsetTests {

  // MARK: 1 — Swift tool round trip

  @Test("1: a scripted call reaches a Swift tool and its result reaches the store")
  func swiftToolRoundTrip() async throws {
    let tool = TestTool()
    let fixture = try makeFixture(
      steps: [
        .respond(
          text: "",
          calls: [
            ModelAction(
              id: "a1", toolName: "swift_echo", arguments: .object(["text": .string("hi")]))
          ]),
        .respond(text: "done"),
      ],
      tools: [tool]
    )
    defer { fixture.adapter.close() }

    let opened = await fixture.session.open()
    guard case .opened = opened.result else {
      Issue.record("open was \(opened.result)")
      return
    }

    let stream = await fixture.session.run("echo hi")
    let events = try await collect(stream)
    let outcome = await stream.outcome

    #expect(outcome.result == .completed(text: "done"))

    let inputs = await tool.recorder.inputs
    #expect(inputs == [.object(["text": .string("hi")])])
    let keys = await tool.recorder.idempotencyKeys
    #expect(keys.count == 1)
    #expect(keys.first?.isEmpty == false)

    #expect(events.contains { $0.name == "actionCompleted" })

    let state = await fixture.store.storedState(fixture.session.id)
    let completed = try #require(state?["completedActions"]?.arrayValue)
    #expect(completed.count == 1)
    #expect(completed.first?["status"]?["type"]?.stringValue == "completed")
    #expect(completed.first?["toolName"]?.stringValue == "swift_echo")
    #expect(completed.first?["idempotencyKey"]?.stringValue == keys.first)

    await fixture.session.close()
  }

  // MARK: 2 — Business validation

  @Test("2: a business rejection reaches the model, which repairs, and the tool runs once")
  func businessValidation() async throws {
    let tool = TestTool(validate: { input in
      let text = input["text"]?.stringValue ?? ""
      return text.isEmpty ? .invalid(message: "text must not be empty") : .valid
    })
    let fixture = try makeFixture(
      steps: [
        .respond(
          text: "",
          calls: [
            ModelAction(id: "a1", toolName: "swift_echo", arguments: .object(["text": .string("")]))
          ]),
        .respond(
          text: "",
          calls: [
            ModelAction(
              id: "a2", toolName: "swift_echo", arguments: .object(["text": .string("ok")]))
          ]),
        .respond(text: "repaired"),
      ],
      tools: [tool]
    )
    defer { fixture.adapter.close() }
    _ = await fixture.session.open()

    let stream = await fixture.session.run("echo")
    let events = try await collect(stream)
    let outcome = await stream.outcome

    let rejections = events.compactMap { event -> String? in
      if case .actionRejected(_, _, _, let reason) = event.kind { return reason }
      return nil
    }
    #expect(rejections.count == 1)
    #expect(rejections.first?.hasPrefix("invalid_arguments: ") == true)
    #expect(rejections.first?.contains("text must not be empty") == true)

    let executions = await tool.recorder.executions
    #expect(executions == 1)
    let inputs = await tool.recorder.inputs
    #expect(inputs == [.object(["text": .string("ok")])])
    #expect(outcome.result == .completed(text: "repaired"))

    await fixture.session.close()
  }

  // MARK: 3 — Operation-key deduplication

  @Test("3: two calls with the same operation key execute once and the second is deduplicated")
  func operationKeyDeduplication() async throws {
    let tool = TestTool(
      schema: TestTool.keyedSchema,
      operationKey: { $0["key"]?.stringValue }
    )
    let fixture = try makeFixture(
      steps: [
        // Core allows one action per response, so the duplicate comes on the next turn. The two
        // argument objects differ in order and in `text`; only `operationKey` makes them one
        // operation, so a passing test proves the key was really delegated to the Swift tool.
        .respond(
          text: "",
          calls: [
            ModelAction(
              id: "a1", toolName: "swift_echo",
              arguments: .object(["key": .string("k-1"), "text": .string("one")]))
          ]),
        .respond(
          text: "",
          calls: [
            ModelAction(
              id: "a2", toolName: "swift_echo",
              arguments: .object(["text": .string("two"), "key": .string("k-1")]))
          ]),
        .respond(text: "done"),
      ],
      tools: [tool]
    )
    defer { fixture.adapter.close() }
    _ = await fixture.session.open()

    let stream = await fixture.session.run("twice")
    let events = try await collect(stream)
    let outcome = await stream.outcome

    let executions = await tool.recorder.executions
    #expect(executions == 1)

    let deduplicated = events.compactMap { event -> String? in
      if case .actionDeduplicated(_, _, let reason) = event.kind { return reason }
      return nil
    }
    #expect(deduplicated.count == 1)
    #expect(deduplicated.first?.contains("duplicate of action") == true)
    #expect(outcome.result == .completed(text: "done"))

    await fixture.session.close()
  }

  // MARK: 4 — Streamed deltas

  @Test("4: deltas arrive in order, runFinished is last and carries the awaited outcome")
  func deltasInOrder() async throws {
    let fixture = try makeFixture(
      steps: [.respond(text: "hello world", deltas: ["hel", "lo ", "world"])]
    )
    defer { fixture.adapter.close() }
    _ = await fixture.session.open()

    let stream = await fixture.session.run("say hello")
    let events = try await collect(stream)
    let outcome = await stream.outcome

    #expect(events.compactMap(\.textDeltaValue) == ["hel", "lo ", "world"])
    #expect(events.last?.name == "runFinished")
    #expect(events.filter { $0.name == "runFinished" }.count == 1)
    #expect(events.last?.finishedOutcome == outcome)
    #expect(outcome.result == .completed(text: "hello world"))
    #expect(outcome.runId != nil)
    #expect(events.dropLast().allSatisfy { $0.runId == outcome.runId })

    await fixture.session.close()
  }

  // MARK: 5 — Cancellation from Swift

  @Test("5: cancelling the consuming task and the run cancels a suspended Swift tool")
  func cancellationFromSwift() async throws {
    let started = Gate()
    let tool = TestTool(kind: .read, body: { _, _, recorder in
      await started.signal()
      while !Task.isCancelled { try? await Task.sleep(for: .milliseconds(10)) }
      await recorder.recordCancellation()
      throw CancellationError()
    })
    let fixture = try makeFixture(
      steps: [
        .respond(
          text: "",
          calls: [
            ModelAction(
              id: "a1", toolName: "swift_echo", arguments: .object(["text": .string("slow")]))
          ]),
        .respond(text: "unreachable"),
      ],
      tools: [tool]
    )
    defer { fixture.adapter.close() }
    _ = await fixture.session.open()

    let stream = await fixture.session.run("slow")
    let collected = Collected()
    let consumer = Task {
      for try await event in stream { await collected.append(event) }
    }

    await started.wait()
    // This is the "cancel the run" case: cancelling the consuming task only releases the event
    // buffer (the abandon-only case is `abandoningConsumerEndsWhileTheRunGoesOn`), so the run is
    // ended explicitly next.
    consumer.cancel()
    fixture.session.cancel(stream)

    let outcome = await stream.outcome
    _ = await consumer.result
    #expect(outcome.result == .cancelled)

    // The Kotlin side does not wait for the Swift task it cancelled (spec §2.4: a completion
    // arriving after a cancellation is counted, not delivered), so the run's outcome orders
    // nothing about the handler's own record of its cancellation, which lands a moment later.
    #expect(
      await eventually { await tool.recorder.observedCancellation },
      "the tool's task was never cancelled")

    // Nothing arrives after the terminal event. The synthesised `runFinished` is delivered
    // exactly once across both passes — to the consumer if its parked `nextEvent()` returned it
    // before the task noticed its own cancellation, otherwise to the second pass — and it is the
    // last thing either pass sees. Counting it over both passes is what stops an empty second
    // pass satisfying this vacuously.
    let duringRun = await collected.events
    #expect(!duringRun.contains { $0.name == "actionCompleted" })
    if let terminal = duringRun.firstIndex(where: { $0.name == "runFinished" }) {
      #expect(terminal == duringRun.count - 1)
    }
    var afterwards: [Event] = []
    for try await event in stream { afterwards.append(event) }
    #expect(afterwards.allSatisfy { $0.name == "runFinished" })
    let terminals =
      duringRun.filter { $0.name == "runFinished" }.count
      + afterwards.filter { $0.name == "runFinished" }.count
    #expect(terminals == 1)

    await fixture.session.close()
  }

  @Test("5: cancelling the consuming task alone ends it at once and leaves the run running")
  func abandoningConsumerEndsWhileTheRunGoesOn() async throws {
    let started = Gate()
    let release = Gate()
    let tool = TestTool(kind: .read, body: { input, _, _ in
      await started.signal()
      await release.wait()
      return input
    })
    let fixture = try makeFixture(
      steps: [
        .respond(
          text: "",
          calls: [
            ModelAction(
              id: "a1", toolName: "swift_echo", arguments: .object(["text": .string("slow")]))
          ]),
        .respond(text: "finished anyway"),
      ],
      tools: [tool]
    )
    defer { fixture.adapter.close() }
    _ = await fixture.session.open()

    let stream = await fixture.session.run("go")
    let consumer = Task {
      for try await event in stream { _ = event }
    }

    // The tool holds the run open, so the consumer is parked on an empty stream.
    await started.wait()
    consumer.cancel()

    // Abandoning the stream must end the consumer now, not when the run ends: the tool is still
    // gated while this is asserted, so a consumer that waited for the outcome would time out.
    let ended = await finishes(within: .seconds(1)) { _ = await consumer.result }
    #expect(ended, "the abandoned consumer stayed parked until the run finished")

    // The run itself was untouched, and still reaches its own outcome.
    await release.signal()
    let outcome = await stream.outcome
    #expect(outcome.result == .completed(text: "finished anyway"))
    #expect(await tool.recorder.executions == 1)
    #expect(outcome.sinkDetached == nil, "leaving a stream is not stalling it")

    await fixture.session.close()
  }

  // MARK: 6 — Cancellation from the Kotlin side

  @Test("6: cancelling the run from another task cancels the suspended tool's token")
  func cancellationFromKotlin() async throws {
    let started = Gate()
    let tool = TestTool(kind: .read, body: { _, _, recorder in
      await started.signal()
      while !Task.isCancelled { try? await Task.sleep(for: .milliseconds(10)) }
      await recorder.recordCancellation()
      throw CancellationError()
    })
    let fixture = try makeFixture(
      steps: [
        .respond(
          text: "",
          calls: [
            ModelAction(
              id: "a1", toolName: "swift_echo", arguments: .object(["text": .string("slow")]))
          ]),
        .respond(text: "unreachable"),
      ],
      tools: [tool]
    )
    defer { fixture.adapter.close() }
    _ = await fixture.session.open()

    let stream = await fixture.session.run("slow")
    let collected = Collected()
    let consumer = Task {
      for try await event in stream { await collected.append(event) }
    }

    await started.wait()
    // The consumer keeps pulling; the run is ended from a different task entirely.
    let canceller = Task { fixture.session.cancel(stream) }
    _ = await canceller.value

    let outcome = await stream.outcome
    _ = await consumer.result

    #expect(outcome.result == .cancelled)
    // As in item 5: the cancelled host call's completion is not awaited by the run, so the
    // token's effect is asserted on its own signal rather than on the outcome's ordering.
    #expect(
      await eventually { await tool.recorder.observedCancellation },
      "the host cancel token was never invoked")
    let executions = await tool.recorder.executions
    #expect(executions == 1)

    let events = await collected.events
    #expect(!events.contains { $0.name == "actionCompleted" })

    await fixture.session.close()
  }

  // MARK: 7 — Cancel before start

  @Test("7: a run cancelled before it started has no run id and never reached the adapter")
  func cancelBeforeStart() async throws {
    var sawCancelBeforeStart = false

    for attempt in 0..<40 {
      let fixture = try makeFixture(
        id: "cancel-before-start-\(attempt)",
        steps: [.respond(text: "never")]
      )
      let stream = await fixture.session.run("go")
      fixture.session.cancel(stream)
      let outcome = await stream.outcome
      #expect(outcome.result == .cancelled)

      if outcome.runId == nil {
        sawCancelBeforeStart = true
        #expect(stream.runId == nil)
        let requests = await fixture.scripted.recorder.requests
        #expect(requests.isEmpty, "the adapter was asked to generate for a run that never started")
        await fixture.session.close()
        fixture.adapter.close()
        break
      }
      await fixture.session.close()
      fixture.adapter.close()
    }

    #expect(sawCancelBeforeStart, "never observed a cancellation that beat the run's start")
  }

  // MARK: 19 — Enum parity

  @Test("19: every Kotlin enum entry maps to a Swift case, never to .unknown")
  func enumParity() {
    for kind in ToolKind.allKotlinValues {
      expectKnown(ToolKind.from(kind), kind.name)
    }
    for kind in ToolResultKind.allKotlinValues {
      expectKnown(ToolResultKind.from(kind), kind.name)
    }
    for hint in RetryHint.allKotlinValues {
      expectKnown(RetryHint.from(hint), hint.name)
    }
    for kind in PolicyOutcomeKind.allKotlinValues {
      expectKnown(PolicyOutcomeKind.from(kind), kind.name)
    }
    for kind in ConfirmationDecisionKind.allKotlinValues {
      expectKnown(ConfirmationDecisionKind.from(kind), kind.name)
    }
    for kind in RecoveryResolutionKind.allKotlinValues {
      expectKnown(RecoveryResolutionKind.from(kind), kind.name)
    }
    for kind in StoreError.allKotlinValues {
      let error = KStoreError(kind: kind, message: "m", currentRevision: nil)
      expectKnown(StoreError.from(error), kind.name)
    }
    for kind in CreateError.allKotlinValues {
      let error = KCreateError(kind: kind, message: "m", toolName: nil)
      expectKnown(CreateError.from(error), kind.name)
    }
    for kind in RunResult.allKotlinValues {
      expectKnown(RunResult.from(kotlinRunOutcome(kind)), kind.name)
    }
    for kind in OpenResult.allKotlinValues {
      let outcome = KOpenOutcome(kind: kind, snapshot: nil, error: nil, lateCompletions: 0)
      expectKnown(OpenResult.from(outcome), kind.name)
    }
    for kind in ReconcileResult.allKotlinValues {
      let outcome = KReconcileOutcome(
        kind: kind, snapshot: nil, error: nil, message: nil, lateCompletions: 0)
      expectKnown(ReconcileResult.from(outcome), kind.name)
    }
    for kind in EventKind.allKotlinValues {
      expectKnown(EventKind.from(kotlinEvent(kind)), kind.name)
    }
  }
}

// MARK: - Parity helpers

/// A collector a `Task` can append to without sharing mutable state.
actor Collected {
  private(set) var events: [Event] = []
  func append(_ event: Event) { events.append(event) }
}

private func kotlinRunOutcome(_ kind: KRunOutcomeKind) -> KRunOutcome {
  KRunOutcome(
    kind: kind,
    runId: nil,
    text: nil,
    question: nil,
    pendingConfirmation: nil,
    exhaustedLimit: nil,
    failure: nil,
    recovery: nil,
    usage: nil,
    hostCallbackFailure: nil,
    sinkDetached: nil,
    lateCompletions: 0
  )
}

private func kotlinEvent(_ kind: KEventKind) -> KEvent {
  KEvent(
    kind: kind,
    runId: nil,
    text: nil,
    toolName: nil,
    actionId: nil,
    actionKey: nil,
    argumentsJson: nil,
    reason: nil,
    resultJson: nil,
    outcome: nil
  )
}

private func expectKnown(_ value: some Any, _ name: String, sourceLocation: SourceLocation = #_sourceLocation) {
  let rendered = String(describing: value)
  #expect(
    !rendered.hasPrefix("unknown("),
    "Kotlin entry \(name) has no Swift case (\(rendered))",
    sourceLocation: sourceLocation)
}

//
//  Items 8-18: recovery, confirmation, the store failure taxonomy, session recreation,
//  registration, close races and the whole event/emitter backpressure contract.
//
//  Same rule as above: every test asserts a domain effect — the store's own state JSON, the tool's
//  or the adapter's records, the event sequence — never only the outcome's text.
//

// MARK: - Rig

/// One session and everything it needs, for the tests that bring their own store or adapter.
struct Rig: Sendable {
  let session: Session
  let adapter: ModelAdapter
  let scripted: ScriptedAdapter?

  func shutDown() async {
    await session.close()
    adapter.close()
  }
}

func makeRig(
  id: String,
  steps: [ScriptedStep] = [],
  hostAdapter: (any PizcoModelAdapter)? = nil,
  tools: [any PizcoTool] = [],
  policy: (any PizcoPolicy)? = nil,
  store: (any PizcoSessionStore)? = nil,
  budgets: Budgets = Budgets(
    maxTurns: 6, maxToolCalls: 6, maxRepairs: 2, wallDeadlineMillis: 20_000)
) throws -> Rig {
  let scripted = hostAdapter == nil ? ScriptedAdapter(steps) : nil
  let adapter =
    scripted?.makeAdapter()
    ?? ModelAdapter.host(hostAdapter!, identity: "test-host")
  let session = try Session(
    id: id,
    config: SessionConfig(instructions: "be brief", budgets: budgets),
    adapter: adapter,
    tools: tools,
    policy: policy,
    store: store
  )
  return Rig(session: session, adapter: adapter, scripted: scripted)
}

/// A sleep the runtime cannot cancel — what "the handler ignores its token" means concretely.
/// `Task.sleep` throws the moment the task is cancelled, which is the opposite of the point.
func uncancellableSleep(milliseconds: Int) async {
  await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
    DispatchQueue.global().asyncAfter(deadline: .now() + .milliseconds(milliseconds)) {
      continuation.resume()
    }
  }
}

/// What a Swift write handler did on its own account, separate from what the runtime recorded.
actor HandlerLedger {
  private(set) var commits: [String] = []
  private(set) var starts = 0

  func start() { starts += 1 }
  func commit(_ what: String) { commits.append(what) }
}

/// A policy that asks for confirmation before every WRITE and allows everything else.
struct ConfirmWrites: PizcoPolicy {
  let prompt: String

  func allowedTools(registered: [String], context: PolicyContext) -> [String] { registered }

  func decide(_ action: ActionToDecide, context: PolicyContext) async -> PolicyDecision {
    action.kind == .write ? .requireConfirmation(prompt: prompt, ttlMillis: nil) : .allow
  }
}

/// A store whose calls never answer until the operation is cancelled.
final class HangingStore: PizcoSessionStore {
  func load(_ sessionId: String) async throws -> LoadResult {
    while !Task.isCancelled { try? await Task.sleep(for: .milliseconds(20)) }
    throw CancellationError()
  }

  func compareAndSet(
    _ sessionId: String,
    expectedRevision: Int64?,
    state: String
  ) async throws -> CasResult {
    while !Task.isCancelled { try? await Task.sleep(for: .milliseconds(20)) }
    throw CancellationError()
  }
}

/// The single action every recovery test scripts.
func callEcho(_ id: String, _ text: String) -> ModelAction {
  ModelAction(id: id, toolName: "swift_echo", arguments: .object(["text": .string(text)]))
}

func temporaryDirectory() -> URL {
  FileManager.default.temporaryDirectory
    .appendingPathComponent("pizco-test-\(UUID().uuidString)", isDirectory: true)
}

// MARK: - Items 8-12

@Suite("Consumer subset (items 8-12): recovery, confirmation, stores, recreation")
struct RecoveryAndStoreTests {

  // MARK: 8 — Late commit after cancellation

  /// Timing-sensitive by construction, and bounded rather than hoped for: the handler ignores its
  /// cancellation for 500 ms, and the store holds the run's `RECOVERY_REQUIRED` write — the last
  /// thing the cancelled run does — until the handler has committed, plus 400 ms for the late
  /// `succeed()` to reach the facade's counter. Without that gate the run would publish its
  /// outcome first and `lateCompletions` would read 0 through no fault of the facade.
  @Test("8: a write committing after cancellation leaves a barrier the next run refuses")
  func lateCommitAfterCancellation() async throws {
    let id = "late-commit-\(UUID().uuidString)"
    let file = FileStore(directory: temporaryDirectory())
    let committed = Gate()
    let started = Gate()
    let ledger = HandlerLedger()
    let store = GatedStore(file, holdWritesContaining: "RECOVERY_REQUIRED", gate: committed)

    let tool = TestTool(
      kind: .write,
      body: { input, _, _ in
        await ledger.start()
        await started.signal()
        // Wait for the cancellation, then ignore the token completely: sleep on a queue Swift
        // cannot cancel, commit, and return normally. The `succeed()` that follows is late.
        while !Task.isCancelled { try? await Task.sleep(for: .milliseconds(10)) }
        await uncancellableSleep(milliseconds: 500)
        await ledger.commit(input["text"]?.stringValue ?? "")
        await committed.signal()
        return .object(["written": .bool(true)])
      })

    let rig = try makeRig(
      id: id,
      steps: [.respond(text: "", calls: [callEcho("a1", "row-1")]), .respond(text: "unreachable")],
      tools: [tool],
      store: store
    )

    let opened = await rig.session.open()
    guard case .opened = opened.result else {
      Issue.record("open was \(opened.result)")
      return
    }

    let stream = await rig.session.run("write it")
    await started.wait()
    rig.session.cancel(stream)
    let outcome = await stream.outcome

    #expect(outcome.result == .cancelled)
    #expect(await ledger.commits == ["row-1"], "the handler committed after its cancellation")
    #expect(
      outcome.lateCompletions == 1,
      "the succeed() that followed the commit is a late completion on this run")
    await rig.shutDown()

    // Recreate the session over the same id and the same directory. The barrier the cancelled
    // write left is in the state, and `open()` reports it.
    let secondTool = TestTool(kind: .write)
    let secondRig = try makeRig(
      id: id,
      steps: [.respond(text: "", calls: [callEcho("a2", "row-1")]), .respond(text: "unreachable")],
      tools: [secondTool],
      store: file
    )
    let reopened = await secondRig.session.open()
    guard case .opened(let snapshot?) = reopened.result else {
      Issue.record("reopen was \(reopened.result)")
      await secondRig.shutDown()
      return
    }
    let unresolved = try #require(snapshot.unresolvedActions.first)
    #expect(snapshot.unresolvedActions.count == 1)
    #expect(unresolved.toolName == "swift_echo")
    #expect(unresolved.status == "uncertain")
    #expect(unresolved.actionKey.isEmpty == false)
    #expect(unresolved.idempotencyKey.isEmpty == false)
    #expect(unresolved.argumentsJson.contains("row-1"))
    // The barrier belongs to the run that is still active, so `reconcile` is not the way out of
    // it: only `recover` is (R-87, spec §2.2).
    #expect(unresolved.reconcileAddressable == false)

    // R-87: only the run that hit the barrier reports RECOVERY_REQUIRED. A naive retry is refused.
    let refused = await secondRig.session.run("try again")
    let refusedOutcome = await refused.outcome
    #expect(
      refusedOutcome.result
        == .failed(RunFailure(code: "invalid_resume", message: "use resume()/recover()")))
    #expect(await secondTool.recorder.executions == 0, "the host was never asked to write again")

    // And the barrier is still standing afterwards.
    let after = try #require(await secondRig.session.currentSnapshot)
    #expect(after.unresolvedActions.count == 1)
    await secondRig.shutDown()
  }

  // MARK: 9 — Confirmation

  @Test("9: a rejected confirmation executes nothing and is recorded; an approved one executes once")
  func confirmationRejectThenApprove() async throws {
    let policy = ConfirmWrites(prompt: "write row-1?")

    // Reject.
    let rejectFile = FileStore(directory: temporaryDirectory())
    let rejectTool = TestTool(kind: .write)
    let rejectRig = try makeRig(
      id: "confirm-reject-\(UUID().uuidString)",
      steps: [.respond(text: "", calls: [callEcho("a1", "row-1")]), .respond(text: "gave up")],
      tools: [rejectTool],
      policy: policy,
      store: rejectFile
    )
    _ = await rejectRig.session.open()

    let asking = await rejectRig.session.run("write it")
    let askEvents = try await collect(asking)
    let asked = await asking.outcome
    guard case .awaitingConfirmation(let pending?) = asked.result else {
      Issue.record("expected a pending confirmation, got \(asked.result)")
      await rejectRig.shutDown()
      return
    }
    #expect(pending.prompt == "write row-1?")
    #expect(pending.toolName == "swift_echo")
    #expect(pending.actionKey.isEmpty == false)
    let prompts = askEvents.compactMap { event -> String? in
      if case .confirmationRequired(_, let key, _, _, let prompt) = event.kind {
        #expect(key == pending.actionKey)
        return prompt
      }
      return nil
    }
    #expect(prompts == ["write row-1?"])
    #expect(await rejectTool.recorder.executions == 0)

    let rejected = await rejectRig.session.resume(
      .reject(actionKey: pending.actionKey, reason: "not this one"))
    let rejectedOutcome = await rejected.outcome
    #expect(rejectedOutcome.result == .completed(text: "gave up"))
    #expect(await rejectTool.recorder.executions == 0, "a rejected action is never executed")

    // The state records the rejection, not merely the outcome text.
    let rejectState = try #require(rejectFile.storedState(rejectRig.session.id))
    let rejectedRecords = (rejectState["completedActions"]?.arrayValue ?? []).filter {
      $0["status"]?["type"]?.stringValue == "rejected"
    }
    #expect(rejectedRecords.count == 1)
    #expect(rejectedRecords.first?["status"]?["code"]?.stringValue == "denied_by_user")
    #expect(rejectedRecords.first?["status"]?["message"]?.stringValue == "not this one")
    #expect(rejectedRecords.first?["committed"]?.boolValue != true)
    await rejectRig.shutDown()

    // Approve, on a fresh run of its own.
    let approveFile = FileStore(directory: temporaryDirectory())
    let approveTool = TestTool(kind: .write)
    let approveRig = try makeRig(
      id: "confirm-approve-\(UUID().uuidString)",
      steps: [.respond(text: "", calls: [callEcho("a1", "row-1")]), .respond(text: "written")],
      tools: [approveTool],
      policy: policy,
      store: approveFile
    )
    _ = await approveRig.session.open()
    let pendingRun = await approveRig.session.run("write it")
    let pendingOutcome = await pendingRun.outcome
    guard case .awaitingConfirmation(let toApprove?) = pendingOutcome.result else {
      Issue.record("expected a pending confirmation, got \(pendingOutcome.result)")
      await approveRig.shutDown()
      return
    }
    let approved = await approveRig.session.resume(.approve(actionKey: toApprove.actionKey))
    let approvedOutcome = await approved.outcome
    #expect(approvedOutcome.result == .completed(text: "written"))
    #expect(await approveTool.recorder.executions == 1, "approved means executed exactly once")

    let approveState = try #require(approveFile.storedState(approveRig.session.id))
    let completed = (approveState["completedActions"]?.arrayValue ?? []).filter {
      $0["status"]?["type"]?.stringValue == "completed"
    }
    #expect(completed.count == 1)
    #expect(completed.first?["toolName"]?.stringValue == "swift_echo")
    await approveRig.shutDown()
  }

  // MARK: 10 — Uncertain write, recover, reconcile

  @Test("10: an uncertain write raises a barrier that recover resolves inside the run")
  func uncertainWriteRecoveredInsideTheRun() async throws {
    let file = FileStore(directory: temporaryDirectory())
    let tool = TestTool(
      kind: .write,
      body: { _, _, _ in throw ToolError.uncertain(message: "the endpoint timed out") })
    let rig = try makeRig(
      id: "uncertain-\(UUID().uuidString)",
      steps: [.respond(text: "", calls: [callEcho("a1", "row-1")]), .respond(text: "recovered")],
      tools: [tool],
      store: file
    )
    _ = await rig.session.open()

    let stream = await rig.session.run("write it")
    let outcome = await stream.outcome
    guard case .recoveryRequired(let request?) = outcome.result else {
      Issue.record("expected RECOVERY_REQUIRED, got \(outcome.result)")
      await rig.shutDown()
      return
    }
    #expect(request.toolName == "swift_echo")
    #expect(request.actionKey.isEmpty == false)
    #expect(request.idempotencyKey.isEmpty == false)
    #expect(request.argumentsJson.contains("row-1"))
    #expect(await tool.recorder.executions == 1)

    let recovered = await rig.session.recover(
      actionKey: request.actionKey,
      resolution: .succeeded(output: .object(["written": .bool(true)])))
    let recoveredOutcome = await recovered.outcome
    #expect(recoveredOutcome.result == .completed(text: "recovered"))
    #expect(await tool.recorder.executions == 1, "recovery resolves the record, it does not re-run")

    let state = try #require(file.storedState(rig.session.id))
    let record = try #require(
      (state["completedActions"]?.arrayValue ?? []).first {
        $0["key"]?.stringValue == request.actionKey
      })
    #expect(record["status"]?["type"]?.stringValue == "completed")
    #expect(record["committed"]?.boolValue == true, "Succeeded commits the record (R-29)")
    await rig.shutDown()
  }

  @Test("10: after recreation, reconcile clears an archived barrier and abort is invalidArgument")
  func reconcileAfterRecreation() async throws {
    let id = "reconcile-\(UUID().uuidString)"
    let file = FileStore(directory: temporaryDirectory())
    let tool = TestTool(
      kind: .write,
      body: { _, _, _ in throw ToolError.uncertain(message: "the endpoint timed out") })
    let rig = try makeRig(
      id: id,
      steps: [.respond(text: "", calls: [callEcho("a1", "row-1")]), .respond(text: "unreachable")],
      tools: [tool],
      store: file
    )
    _ = await rig.session.open()

    let stream = await rig.session.run("write it")
    let outcome = await stream.outcome
    guard case .recoveryRequired(let request?) = outcome.result else {
      Issue.record("expected RECOVERY_REQUIRED, got \(outcome.result)")
      await rig.shutDown()
      return
    }
    // Abort out of the run: the run fails and the still-unresolved record is archived, which is
    // what makes it reconcile-addressable in the first place (core's `reconcile` searches
    // `completedActions` alone).
    let aborted = await rig.session.recover(actionKey: request.actionKey, resolution: .abort)
    let abortedOutcome = await aborted.outcome
    #expect(
      abortedOutcome.result
        == .failed(RunFailure(code: "recovery_aborted", message: "recovery aborted by host")))
    await rig.shutDown()

    // Recreate over the same directory.
    let secondTool = TestTool(kind: .write)
    let secondRig = try makeRig(
      id: id,
      steps: [.respond(text: "carried on")],
      tools: [secondTool],
      store: file
    )
    let reopened = await secondRig.session.open()
    guard case .opened(let snapshot?) = reopened.result else {
      Issue.record("reopen was \(reopened.result)")
      await secondRig.shutDown()
      return
    }
    let unresolved = try #require(snapshot.unresolvedActions.first)
    #expect(unresolved.status == "uncertain")
    #expect(
      unresolved.reconcileAddressable,
      "an archived barrier is the one reconcile can address")

    // ABORT is refused before core is reached, and the store is not touched.
    let casesBefore = file.counters.casAttempts
    let refused = await secondRig.session.reconcile(
      actionKey: unresolved.actionKey, resolution: .abort)
    guard case .invalidArgument(let message) = refused.result else {
      Issue.record("expected INVALID_ARGUMENT, got \(refused.result)")
      await secondRig.shutDown()
      return
    }
    #expect(message?.contains("ABORT") == true)
    #expect(file.counters.casAttempts == casesBefore, "reconcile(ABORT) never reached the store")

    // DID_NOT_HAPPEN clears it.
    let reconciled = await secondRig.session.reconcile(
      actionKey: unresolved.actionKey, resolution: .didNotHappen(message: "no row was written"))
    guard case .reconciled(let after?) = reconciled.result else {
      Issue.record("expected RECONCILED, got \(reconciled.result)")
      await secondRig.shutDown()
      return
    }
    #expect(after.unresolvedActions.isEmpty, "the barrier is gone from the state")
    let reconciledState = try #require(file.storedState(id))
    let record = try #require(
      (reconciledState["completedActions"]?.arrayValue ?? []).first {
        $0["key"]?.stringValue == unresolved.actionKey
      })
    #expect(record["status"]?["type"]?.stringValue == "completed")
    #expect(record["committed"]?.boolValue != true, "DidNotHappen does not commit (R-29)")

    // And the next run proceeds.
    let next = await secondRig.session.run("carry on")
    let nextOutcome = await next.outcome
    #expect(nextOutcome.result == .completed(text: "carried on"))
    await secondRig.shutDown()
  }

  // MARK: 11 — Store failures

  @Test("11: each store failure reaches the caller as its own kind")
  func storeFailureTaxonomy() async throws {
    // A real session's state text, so a conflict can carry a state the facade can decode and
    // therefore a `currentRevision` the caller can act on.
    let seedStore = FileStore(directory: temporaryDirectory())
    let seedRig = try makeRig(
      id: "seed-\(UUID().uuidString)", steps: [.respond(text: "seeded")], store: seedStore)
    _ = await seedRig.session.open()
    _ = await (await seedRig.session.run("seed")).outcome
    let realState = try #require(seedStore.storedStateJson(seedRig.session.id))
    await seedRig.shutDown()

    // (a) conflict on the *second* compare-and-set — the run's first persist, after the create.
    let secondCasStore = FailingStore(
      FileStore(directory: temporaryDirectory()), fault: .conflictOnCas(2))
    let secondCasRig = try makeRig(
      id: "conflict-2-\(UUID().uuidString)",
      steps: [.respond(text: "never")],
      store: secondCasStore
    )
    let openedFirst = await secondCasRig.session.open()
    guard case .opened = openedFirst.result else {
      Issue.record("the create should have succeeded, got \(openedFirst.result)")
      await secondCasRig.shutDown()
      return
    }
    let conflictedRun = await (await secondCasRig.session.run("go")).outcome
    guard case .failed(let runFailure?) = conflictedRun.result else {
      Issue.record("expected FAILED, got \(conflictedRun.result)")
      await secondCasRig.shutDown()
      return
    }
    #expect(runFailure.code == "store_conflict")
    #expect(secondCasStore.counters.casAttempts == 2)
    #expect(
      secondCasStore.inner.counters.writtenRevisions == [1],
      "only the create reached the medium")
    await secondCasRig.shutDown()

    // (b) an I/O failure on load.
    let ioRig = try makeRig(
      id: "io-\(UUID().uuidString)",
      steps: [.respond(text: "never")],
      store: FailingStore(FileStore(directory: temporaryDirectory()), fault: .ioOnLoad)
    )
    let ioOutcome = await ioRig.session.open()
    guard case .storeIo(let ioError?) = ioOutcome.result else {
      Issue.record("expected STORE_IO, got \(ioOutcome.result)")
      await ioRig.shutDown()
      return
    }
    #expect(ioError == .io(message: "the medium is unavailable"))
    await ioRig.shutDown()

    // (c) an incompatible format, reported by the wrapper and, separately, read out of a real
    // file the store itself refuses.
    let declaredRig = try makeRig(
      id: "format-\(UUID().uuidString)",
      steps: [.respond(text: "never")],
      store: FailingStore(
        FileStore(directory: temporaryDirectory()),
        fault: .incompatibleFormatOnLoad(found: 99, expected: 1))
    )
    let declared = await declaredRig.session.open()
    guard case .storeIncompatibleFormat(let formatError?) = declared.result,
      case .incompatibleFormat(let formatMessage) = formatError
    else {
      Issue.record("expected STORE_INCOMPATIBLE_FORMAT, got \(declared.result)")
      await declaredRig.shutDown()
      return
    }
    #expect(formatMessage.contains("99"))
    #expect(formatMessage.contains("expected 1"))
    await declaredRig.shutDown()

    let plantedStore = FileStore(directory: temporaryDirectory())
    let plantedId = "planted-\(UUID().uuidString)"
    // Every state core writes names its `formatVersion`; a state written by another version
    // would name a different one. Swap it.
    #expect(realState.contains("\"formatVersion\":2"))
    try plantedStore.plant(
      plantedId, revision: 4,
      state: realState.replacingOccurrences(
        of: "\"formatVersion\":2", with: "\"formatVersion\":99"))
    let plantedRig = try makeRig(
      id: plantedId, steps: [.respond(text: "never")], store: plantedStore)
    let planted = await plantedRig.session.open()
    if case .storeIncompatibleFormat = planted.result {} else {
      Issue.record("expected STORE_INCOMPATIBLE_FORMAT from the real file, got \(planted.result)")
    }
    await plantedRig.shutDown()

    // (d) a store that reports a revision the facade never asked for.
    let mismatchRig = try makeRig(
      id: "mismatch-\(UUID().uuidString)",
      steps: [.respond(text: "never")],
      store: FailingStore(
        FileStore(directory: temporaryDirectory()), fault: .wrongRevisionOnCas(1, returns: 5))
    )
    let mismatch = await mismatchRig.session.open()
    // A revision mismatch is not one of core's own store failures, so the facade reports it as a
    // STORE_ERROR carrying a REVISION_MISMATCH `StoreError` (Mapping.kt).
    guard case .storeError(let mismatchError?) = mismatch.result else {
      Issue.record("expected STORE_ERROR, got \(mismatch.result)")
      await mismatchRig.shutDown()
      return
    }
    guard case .revisionMismatch(let mismatchMessage) = mismatchError else {
      Issue.record("expected a REVISION_MISMATCH store error, got \(mismatchError)")
      await mismatchRig.shutDown()
      return
    }
    #expect(mismatchMessage.contains("expected 1"))
    #expect(mismatchMessage.contains("store returned 5"))
    await mismatchRig.shutDown()
  }

  /// A conflict reaches the caller as `STORE_CONFLICT` carrying the revision the store says it
  /// holds. It is asserted through `reconcile`, not through `open`: create-if-absent *absorbs* a
  /// conflict by design — `loadOrCreateSessionState` adopts the state the conflict reports, which
  /// is what makes two hosts opening the same session at once safe — so `open()` can only report a
  /// conflict it cannot recover from, and that one carries no revision.
  @Test("11: a conflict carries the revision the store holds")
  func conflictCarriesTheCurrentRevision() async throws {
    let id = "conflict-\(UUID().uuidString)"
    let file = FileStore(directory: temporaryDirectory())
    let tool = TestTool(
      kind: .write,
      body: { _, _, _ in throw ToolError.uncertain(message: "unknown") })
    let rig = try makeRig(
      id: id,
      steps: [.respond(text: "", calls: [callEcho("a1", "row-1")]), .respond(text: "unreachable")],
      tools: [tool],
      store: file
    )
    _ = await rig.session.open()
    let outcome = await (await rig.session.run("write it")).outcome
    guard case .recoveryRequired(let request?) = outcome.result else {
      Issue.record("expected RECOVERY_REQUIRED, got \(outcome.result)")
      await rig.shutDown()
      return
    }
    _ = await (await rig.session.recover(actionKey: request.actionKey, resolution: .abort))
      .outcome
    let realState = try #require(file.storedStateJson(id))
    await rig.shutDown()

    // Reconcile the archived barrier through a store that loses the race on its write.
    let conflicting = FailingStore(
      file, fault: .conflictOnCas(1, revision: 7, stateJson: realState))
    let second = try makeRig(id: id, steps: [.respond(text: "never")], store: conflicting)
    let reconciled = await second.session.reconcile(
      actionKey: request.actionKey, resolution: .didNotHappen(message: "no row"))
    guard case .storeConflict(let error?) = reconciled.result else {
      Issue.record("expected STORE_CONFLICT, got \(reconciled.result)")
      await second.shutDown()
      return
    }
    #expect(error == .conflict(message: "store revision conflict", currentRevision: 7))
    // The barrier is untouched: a conflict resolves nothing.
    #expect(
      (file.storedState(id)?["completedActions"]?.arrayValue ?? []).contains {
        $0["key"]?.stringValue == request.actionKey
          && $0["status"]?["type"]?.stringValue == "uncertain"
      })
    await second.shutDown()
  }

  @Test("11: two concurrent compare-and-sets on a locked store yield one stored and one conflict")
  func concurrentCompareAndSet() async throws {
    let store = FileStore(directory: temporaryDirectory())
    let id = "cas-race"
    async let first = store.compareAndSet(id, expectedRevision: nil, state: "{\"a\":1}")
    async let second = store.compareAndSet(id, expectedRevision: nil, state: "{\"a\":2}")
    let results = try await [first, second]

    let stored = results.filter { if case .stored = $0 { return true } else { return false } }
    let conflicts = results.filter { if case .conflict = $0 { return true } else { return false } }
    #expect(stored.count == 1)
    #expect(conflicts.count == 1)
    #expect(stored.first == .stored(newRevision: 1))
    #expect(store.storedRevision(id) == 1)
    #expect(store.counters.writes == 1, "exactly one write reached the medium")
  }

  /// The negative control for R-90 and spec §2.5's atomicity obligation, measured on the store
  /// itself rather than through a session: a store that suspends between its compare and its write
  /// loses one of two concurrent writes. The second half of the assertion is about what such a
  /// store *reports* — both calls answer `stored(1)`, which is exactly the revision the facade
  /// asked for, so `HostStore`'s revision check passes on both and the lost update is invisible
  /// from Kotlin. That is why atomicity is the host's obligation and not something the runtime can
  /// enforce.
  @Test("11: an unlocked store double-stores, and reports nothing a caller could act on")
  func unlockedStoreLosesAWrite() async throws {
    let store = FileStore(directory: temporaryDirectory(), unlocked: true)
    let id = "cas-race-unlocked"
    async let first = store.compareAndSet(id, expectedRevision: nil, state: "{\"a\":1}")
    async let second = store.compareAndSet(id, expectedRevision: nil, state: "{\"a\":2}")
    let results = try await [first, second]

    #expect(results == [.stored(newRevision: 1), .stored(newRevision: 1)])
    #expect(store.counters.writes == 2, "both callers wrote")
    #expect(store.storedRevision(id) == 1, "and one of the two states is simply gone")
    // Both returned exactly the revision the facade asked for, so `HostStore`'s
    // `newRevision == expected + 1` check is satisfied by both: no REVISION_MISMATCH, no CONFLICT,
    // nothing reported. The lost update is invisible from Kotlin.
  }

  // MARK: 12 — Session recreation

  @Test("12: a recreated session reads the persisted revision and continues the transcript")
  func sessionRecreation() async throws {
    let id = "recreated-\(UUID().uuidString)"
    let file = FileStore(directory: temporaryDirectory())

    let first = try makeRig(id: id, steps: [.respond(text: "first answer")], store: file)
    _ = await first.session.open()
    let firstOutcome = await (await first.session.run("first question")).outcome
    #expect(firstOutcome.result == .completed(text: "first answer"))
    let revisionAfterFirst = try #require(file.storedRevision(id))
    let transcriptAfterFirst =
      try #require(file.storedState(id)?["transcript"]?.arrayValue).count
    await first.shutDown()

    // A new Session over the same id and the same directory. Nothing is shared but the files.
    let second = try makeRig(id: id, steps: [.respond(text: "second answer")], store: file)
    let reopened = await second.session.open()
    guard case .opened(let snapshot?) = reopened.result else {
      Issue.record("reopen was \(reopened.result)")
      await second.shutDown()
      return
    }
    #expect(snapshot.revision == revisionAfterFirst, "open() reports the persisted revision")
    #expect(snapshot.sessionId == id)

    let secondOutcome = await (await second.session.run("second question")).outcome
    #expect(secondOutcome.result == .completed(text: "second answer"))

    let state = try #require(file.storedState(id))
    let transcript = try #require(state["transcript"]?.arrayValue)
    #expect(transcript.count > transcriptAfterFirst, "the transcript grew rather than restarting")
    let userMessages = transcript.flatMap { $0["content"]?.arrayValue ?? [] }
      .compactMap { $0["text"]?.stringValue }
    #expect(userMessages.contains("first question"), "the earlier turn is still there")
    #expect(userMessages.contains("second question"))

    // Every revision the store ever committed, across both sessions, with no gap and no reuse.
    let revisions = file.counters.writtenRevisions
    #expect(revisions == Array(1...Int64(revisions.count)))
    #expect(revisions.count > Int(revisionAfterFirst), "the second session kept extending the chain")
    #expect(file.storedRevision(id) == Int64(revisions.count))
    await second.shutDown()
  }
}

// MARK: - Items 13-18

/// Collects what the facade answered each emission, in order.
actor EmitLog {
  private(set) var results: [EmitResult] = []
  private(set) var probed = false
  private(set) var deltasOffered: [String] = []

  func record(_ result: EmitResult) { results.append(result) }
  func offered(_ text: String) { deltasOffered.append(text) }
  func markProbed() { probed = true }

  var rejections: [String] {
    results.compactMap { if case .rejected(let reason) = $0 { return reason } else { return nil } }
  }
  var accepted: Int { results.filter { $0 == .accepted }.count }
}

/// A one-shot slot a `Task` fills, with a bounded wait — how the emitter tests observe that an
/// emission is *still outstanding* rather than guessing.
actor ResultSlot {
  private var value: EmitResult?

  func put(_ result: EmitResult) { value = result }

  /// The value, or nil if it did not arrive within `timeout`.
  func wait(_ timeout: Duration) async -> EmitResult? {
    let deadline = ContinuousClock.now + timeout
    while ContinuousClock.now < deadline {
      if let value { return value }
      try? await Task.sleep(for: .milliseconds(10))
    }
    return value
  }
}

/// Emits until one emission is provably parked, probes the pending slot with a second one, then
/// waits for the parked ack — which the run's cancellation resumes.
final class OverrunAdapter: PizcoModelAdapter {
  let log = EmitLog()

  func generate(_ request: HostModelRequest, emitter: any Emitter) async {
    // The facade's channel holds 16 and the run's event buffer 64, so with nobody pulling, an
    // emission parks well inside this bound.
    for index in 0..<400 {
      let slot = ResultSlot()
      let parked = Task { await slot.put(await emitter.textDelta("d\(index)")) }
      guard let settled = await slot.wait(.milliseconds(400)) else {
        // Still outstanding: the pair is pending, so a second emission now must be refused.
        await log.record(await emitter.textDelta("probe"))
        await log.markProbed()
        // Resolved only when the run is cancelled (rejected("cancelled")).
        _ = await parked.value
        await log.record(await slot.wait(.seconds(20)) ?? .rejected(reason: "never answered"))
        return
      }
      await log.record(settled)
    }
    _ = await emitter.complete(ModelResponse(text: "never parked", finishReason: .stop))
  }
}

/// Completes, then keeps emitting.
final class AfterTerminalAdapter: PizcoModelAdapter {
  let log = EmitLog()

  func generate(_ request: HostModelRequest, emitter: any Emitter) async {
    await log.record(await emitter.complete(ModelResponse(text: "done", finishReason: .stop)))
    await log.record(await emitter.textDelta("late"))
    await log.record(await emitter.fail(code: "too_late", message: "after", retryable: false))
  }
}

/// Emits `count` uniquely identified deltas, awaiting each acknowledgement, then completes.
final class IdentifiedDeltaAdapter: PizcoModelAdapter {
  let log = EmitLog()
  let count: Int

  init(count: Int) { self.count = count }

  func generate(_ request: HostModelRequest, emitter: any Emitter) async {
    for index in 0..<count {
      let text = "d\(index)"
      await log.offered(text)
      await log.record(await emitter.textDelta(text))
    }
    await log.record(await emitter.complete(ModelResponse(text: "done", finishReason: .stop)))
  }
}

@Suite("Consumer subset (items 13-18): registration, close races, backpressure, the emitter")
struct DeliveryAndRegistrationTests {

  // MARK: 13 — Registration

  @Test("13: reserved names are the adapter's, and an unsupported schema construct names its path")
  func registration() async throws {
    let askUser = TestTool(name: "ask_user", kind: .read)

    // The HTTP adapter reserves `ask_user`. Building it contacts nothing: it only constructs a
    // Ktor client against an address no test ever calls.
    let http = try ModelAdapter.http(baseUrl: "http://127.0.0.1:1", model: "unused-model")
    defer { http.close() }
    do {
      _ = try Session(
        id: "reserved-\(UUID().uuidString)",
        config: SessionConfig(instructions: "x"),
        adapter: http,
        tools: [askUser])
      Issue.record("createSession accepted a tool the adapter reserves")
    } catch {
      guard case .create(.reservedToolName(let name, let message)) = error else {
        Issue.record("expected a reserved-name refusal, got \(error)")
        return
      }
      #expect(name == "ask_user", "the refusal names the offending tool")
      #expect(message.contains("reserved by the model adapter"))
    }

    // The same registry with a host adapter that reserves nothing is accepted.
    let host = ScriptedAdapter([.respond(text: "hi")]).makeAdapter()
    defer { host.close() }
    let accepted = try Session(
      id: "accepted-\(UUID().uuidString)",
      config: SessionConfig(instructions: "x"),
      adapter: host,
      tools: [askUser])
    #expect(accepted.id.hasPrefix("accepted-"))
    await accepted.close()

    // A construct outside core's subset is refused by the registry, naming the path.
    let refSchema = JSONValue.object([
      "type": .string("object"),
      "properties": .object(["x": .object(["$ref": .string("#/$defs/thing")])]),
      "required": .array([.string("x")]),
    ])
    do {
      _ = try Session(
        id: "schema-\(UUID().uuidString)",
        config: SessionConfig(instructions: "x"),
        adapter: host,
        tools: [TestTool(name: "with_ref", schema: refSchema)])
      Issue.record("the registry accepted a $ref schema")
    } catch {
      guard case .registration(let issues) = error else {
        Issue.record("expected a registration failure, got \(error)")
        return
      }
      #expect(issues.count == 1)
      #expect(issues.first?.toolName == "with_ref")
      #expect(issues.first?.path == "/properties/x")
      #expect(issues.first?.message.contains("type") == true)
    }
  }

  // MARK: 14 — Close races

  @Test("14: close during a run ends it, ends the snapshots, and refuses everything after")
  func closeDuringARun() async throws {
    let started = Gate()
    let tool = TestTool(
      kind: .read,
      body: { _, _, recorder in
        await started.signal()
        while !Task.isCancelled { try? await Task.sleep(for: .milliseconds(10)) }
        await recorder.recordCancellation()
        throw CancellationError()
      })
    let rig = try makeRig(
      id: "close-run-\(UUID().uuidString)",
      steps: [.respond(text: "", calls: [callEcho("a1", "slow")]), .respond(text: "unreachable")],
      tools: [tool],
      store: FileStore(directory: temporaryDirectory())
    )
    _ = await rig.session.open()

    let finished = Gate()
    let snapshotTask = Task {
      for await _ in await rig.session.snapshots {}
      await finished.signal()
    }

    let stream = await rig.session.run("slow")
    await started.wait()
    await rig.session.close()

    let outcome = await stream.outcome
    // `close()` cancels its children with a cause of its own, so a run it ended reports CLOSED,
    // not CANCELLED — the two are deliberately distinguishable (task 6, R-103), and spec §4 item
    // 14 now says so.
    #expect(outcome.result == .closed)
    // The Kotlin side does not wait for the Swift task it cancelled, so the handler's own record
    // of its cancellation lands a moment later.
    #expect(
      await eventually { await tool.recorder.observedCancellation },
      "the host call was never cancelled")

    #expect(await eventually { await finished.isOpen }, "the snapshot stream never finished")
    _ = await snapshotTask.value

    // The other ordering: a subscription taken after close() collects nothing and finishes at
    // once, rather than starting a collector the session will never end.
    let afterClose = Gate()
    let afterCloseTask = Task {
      for await _ in await rig.session.snapshots {}
      await afterClose.signal()
    }
    #expect(
      await eventually(timeout: .seconds(2)) { await afterClose.isOpen },
      "a snapshot stream subscribed after close never finished")
    _ = await afterCloseTask.value

    let afterwards = await (await rig.session.run("again")).outcome
    #expect(afterwards.result == .closed)
    #expect(afterwards.runId == nil, "core never assigned an id to a run it never started")
    rig.adapter.close()
  }

  @Test("12: a paused snapshot consumer resumes on the latest revision, not a queued one")
  func snapshotsKeepOnlyTheNewest() async throws {
    let rig = try makeRig(
      id: "snapshots-newest-\(UUID().uuidString)",
      steps: [.respond(text: "one"), .respond(text: "two"), .respond(text: "three")],
      store: FileStore(directory: temporaryDirectory())
    )
    _ = await rig.session.open()

    // Subscribed, then never pulled: the stream must not queue the revisions it misses.
    var iterator = await rig.session.snapshots.makeAsyncIterator()

    for text in ["a", "b", "c"] {
      let outcome = await (await rig.session.run(text)).outcome
      #expect(outcome.runId != nil)
    }
    let latest = try #require(await rig.session.currentSnapshot)
    #expect(latest.revision > 1, "the state moved through several revisions")
    // Let every yield the observer made land before the consumer comes back.
    try await Task.sleep(for: .milliseconds(300))

    let resumed = try #require(await iterator.next())
    #expect(
      resumed?.revision == latest.revision,
      "a paused consumer resumed on revision \(String(describing: resumed?.revision)), not \(latest.revision)"
    )

    await rig.shutDown()
  }

  @Test("14: a run racing close never survives it")
  func runRacingClose() async throws {
    // Fifty uncontended iterations here; the *contended* orders (a test hook holds the admission
    // guard while both are issued) are the Kotlin `SessionHandleLifecycleTest`'s, which can reach
    // the guard this package cannot (R-106).
    for attempt in 0..<50 {
      let rig = try makeRig(
        id: "race-\(attempt)-\(UUID().uuidString)",
        steps: [.respond(text: "maybe"), .respond(text: "maybe")],
        store: FileStore(directory: temporaryDirectory())
      )
      let stream = await rig.session.run("go")
      await rig.session.close()

      // Whoever won the race, the run is over by the time close() returned.
      let outcome = await stream.outcome
      switch outcome.result {
      case .closed, .cancelled, .completed:
        break
      default:
        Issue.record("attempt \(attempt): a racing run ended \(outcome.result)")
      }
      // And nothing can be started afterwards.
      let after = await (await rig.session.run("after")).outcome
      #expect(after.result == .closed, "attempt \(attempt)")
      rig.adapter.close()
    }
  }

  @Test("14: open and reconcile in flight against a suspending store are cancellable")
  func openAndReconcileAreCancellable() async throws {
    let rig = try makeRig(
      id: "hang-\(UUID().uuidString)",
      steps: [.respond(text: "never")],
      store: HangingStore()
    )

    let opening = Task { await rig.session.open() }
    try await Task.sleep(for: .milliseconds(200))
    opening.cancel()
    #expect(await opening.value.result == .cancelled)

    let reconciling = Task {
      await rig.session.reconcile(actionKey: "k-1", resolution: .didNotHappen(message: "no"))
    }
    try await Task.sleep(for: .milliseconds(200))
    reconciling.cancel()
    #expect(await reconciling.value.result == .cancelled)

    await rig.shutDown()
  }

  // MARK: 15 — Stalled consumer

  /// Timing-sensitive, and synchronised rather than slept through: the sample is taken when the
  /// adapter has *observably* had more than ten emissions acknowledged, polled with a five-second
  /// ceiling, not after a fixed wall-clock pause. The wall deadline is 3 s and the facade's stall
  /// bound is half of what is left of it (R-92), so the detach lands around 1.4 s — but no
  /// assertion here depends on that number.
  @Test("15: a stalled consumer is detached, the run still ends, and the producer was slowed")
  func stalledConsumer() async throws {
    let scripted = ScriptedAdapter([
      .respond(text: "done", deltas: (0..<10_000).map { "d\($0)" })
    ])
    let adapter = scripted.makeAdapter()
    let session = try Session(
      id: "stalled-\(UUID().uuidString)",
      config: SessionConfig(
        instructions: "be brief",
        budgets: Budgets(maxTurns: 2, maxToolCalls: 0, wallDeadlineMillis: 3_000)),
      adapter: adapter,
      store: FileStore(directory: temporaryDirectory())
    )
    _ = await session.open()

    let stream = await session.run("stream a lot")
    let iterator = stream.makeAsyncIterator()
    var pulled = 0
    while pulled < 10, try await iterator.next() != nil { pulled += 1 }
    #expect(pulled == 10)

    // Stop pulling, but keep the iterator alive: the stream is neither released nor cancelled,
    // which is exactly the "consumer that walked away" the detach exists for.
    //
    // Sample when the producer has provably got going, not at a fixed instant.
    #expect(
      await eventually(timeout: .seconds(5)) { await scripted.recorder.accepted > 10 },
      "the producer never got past ten acknowledgements")
    let ackedWhileStalled = await scripted.recorder.accepted
    // Below the pipeline's structural ceiling — the facade's 64-event buffer plus the emitter's
    // 16-slot channel plus the ten already pulled. A producer whose sink had *already* been
    // detached would be running free and far past this, so this bound is also the evidence that
    // the sink was still attached and applying backpressure when the sample was taken.
    #expect(
      ackedWhileStalled < 500,
      "the producer was slowed to the consumer's pace, not buffered: \(ackedWhileStalled)")
    #expect(await scripted.recorder.rejections.isEmpty, "nothing was refused, only slowed")

    let outcome = await stream.outcome
    let ackedAfterTheRun = await scripted.recorder.accepted
    let note = try #require(outcome.sinkDetached, "the stalled stream was never detached")
    #expect(note.hasPrefix("consumer stalled for "))
    let millis = Int(String(note.split(separator: " ").dropLast().last ?? ""))
    #expect((millis ?? 0) > 0, "the note must report a real wait, not 0 ms: \(note)")
    switch outcome.result {
    case .completed, .exhausted:
      break
    default:
      Issue.record("a detached stream must not fail the run; got \(outcome.result)")
    }
    // Once the sink is detached the facade's `emit` returns at once, so whether the remaining
    // deltas flush before the wall deadline is a property of the machine, not of the contract.
    // Either the script never ran out — the acks stopped short — or it did, and the evidence that
    // the producer was ever slowed is the sample taken above, while the sink was still attached.
    if ackedAfterTheRun >= 10_000 {
      #expect(
        ackedWhileStalled < 500,
        "the flush completed after the detach, so the mid-stall sample is the evidence")
    } else {
      #expect(
        ackedAfterTheRun < 10_000,
        "the acknowledgements stopped short of the script: \(ackedAfterTheRun)")
    }
    withExtendedLifetime(iterator) {}
    await session.close()
    adapter.close()
  }

  // MARK: 16 — Abandoning consumer

  @Test("16: cancelling the consuming task does not cancel the run")
  func abandoningConsumer() async throws {
    let tool = TestTool(kind: .read)
    let rig = try makeRig(
      id: "abandoned-\(UUID().uuidString)",
      steps: [
        .respond(text: "", calls: [callEcho("a1", "read me")], deltas: ["a", "b", "c"]),
        .respond(text: "finished anyway"),
      ],
      tools: [tool],
      store: FileStore(directory: temporaryDirectory())
    )
    _ = await rig.session.open()

    let stream = await rig.session.run("go")
    let seen = Collected()
    let consumer = Task {
      for try await event in stream { await seen.append(event) }
    }
    // Leave the stream without cancelling the run.
    try await Task.sleep(for: .milliseconds(100))
    consumer.cancel()
    _ = await consumer.result

    let outcome = await stream.outcome
    #expect(outcome.result == .completed(text: "finished anyway"))
    #expect(await tool.recorder.executions == 1, "the run kept going and the tool ran")
    #expect(outcome.sinkDetached == nil, "leaving a stream is not stalling it")
    await rig.shutDown()
  }

  // MARK: 17 — Full buffer, nobody reading

  /// The buffer holds 64 events; these runs emit far more with nobody calling `next()`. R-92's
  /// halved stall bound means a stalled consumer eats a large slice of the deadline before the
  /// stream is detached, so a run that reaches its own end may report EXHAUSTED rather than
  /// COMPLETED. Both are "the run finished on its own terms", which is what §2.3 promises, so
  /// both are accepted here.
  @Test("17: a full buffer with nobody reading blocks neither completion nor cancellation")
  func fullBufferNobodyReading() async throws {
    // (a) run to its own end.
    let completing = try makeRig(
      id: "full-\(UUID().uuidString)",
      steps: [.respond(text: "done", deltas: (0..<200).map { "d\($0)" })],
      store: FileStore(directory: temporaryDirectory()),
      budgets: Budgets(maxTurns: 2, maxToolCalls: 0, wallDeadlineMillis: 10_000)
    )
    _ = await completing.session.open()
    let stream = await completing.session.run("stream")
    let outcome = await stream.outcome
    switch outcome.result {
    case .completed, .exhausted:
      break
    default:
      Issue.record("expected COMPLETED or EXHAUSTED, got \(outcome.result)")
    }

    // Afterwards the buffered events are still readable, then the synthesised terminal, then nil.
    var drained: [Event] = []
    for try await event in stream { drained.append(event) }
    #expect(drained.count > 1, "a detached pull stream keeps what it had buffered")
    #expect(drained.last?.name == "runFinished")
    #expect(drained.filter { $0.name == "runFinished" }.count == 1)
    #expect(drained.last?.finishedOutcome == outcome)
    var again: [Event] = []
    for try await event in stream { again.append(event) }
    #expect(again.isEmpty, "the terminal event is delivered exactly once")
    await completing.shutDown()

    // (b) the same, cancelled mid-run.
    let cancelling = try makeRig(
      id: "full-cancel-\(UUID().uuidString)",
      steps: [.respond(text: "done", deltas: (0..<200).map { "d\($0)" })],
      store: FileStore(directory: temporaryDirectory()),
      budgets: Budgets(maxTurns: 2, maxToolCalls: 0, wallDeadlineMillis: 10_000)
    )
    _ = await cancelling.session.open()
    let cancelled = await cancelling.session.run("stream")
    try await Task.sleep(for: .milliseconds(200))
    cancelling.session.cancel(cancelled)
    let cancelledOutcome = await cancelled.outcome
    #expect(cancelledOutcome.result == .cancelled)

    var afterCancel: [Event] = []
    for try await event in cancelled { afterCancel.append(event) }
    #expect(afterCancel.last?.name == "runFinished")
    #expect(afterCancel.filter { $0.name == "runFinished" }.count == 1)
    #expect(afterCancel.last?.finishedOutcome?.result == .cancelled)
    await cancelling.shutDown()
  }

  // MARK: 18 — The emitter contract

  @Test("18: a second emission before the first is acknowledged is an overrun; cancelling frees it")
  func overrunAndCancelledAck() async throws {
    let host = OverrunAdapter()
    let rig = try makeRig(
      id: "overrun-\(UUID().uuidString)",
      hostAdapter: host,
      store: FileStore(directory: temporaryDirectory())
    )
    _ = await rig.session.open()

    // Nobody reads this stream, which is what makes an emission park.
    let stream = await rig.session.run("emit")
    #expect(await eventually(timeout: .seconds(20)) { await host.log.probed })

    rig.session.cancel(stream)
    let outcome = await stream.outcome
    #expect(outcome.result == .cancelled)

    let rejections = await host.log.rejections
    #expect(
      rejections.contains("overrun"),
      "an emission issued while one is pending must be refused: \(rejections)")
    #expect(
      rejections.contains("cancelled"),
      "the parked acknowledgement must be resumed by the cancellation: \(rejections)")
    await rig.shutDown()
  }

  @Test("18: emissions after a terminal are refused and counted")
  func emissionsAfterTerminal() async throws {
    let host = AfterTerminalAdapter()
    let rig = try makeRig(
      id: "after-terminal-\(UUID().uuidString)",
      hostAdapter: host,
      store: FileStore(directory: temporaryDirectory())
    )
    _ = await rig.session.open()

    let outcome = await (await rig.session.run("emit")).outcome
    #expect(outcome.result == .completed(text: "done"))

    let results = await host.log.results
    #expect(results.first == .accepted, "the terminal itself was accepted")
    #expect(
      await host.log.rejections == ["after_terminal", "after_terminal"],
      "every emission after the terminal is refused, and each one is counted")
    await rig.shutDown()
  }

  /// Losslessness. Ninety deltas is more than the facade's 64-event buffer plus the emitter's
  /// 16-slot channel, so with the consumer held back at least one emission is parked in the
  /// pending slot and resumed later; the terminal travels through that same slot, which is why it
  /// can only arrive after every delta that was acknowledged before it.
  @Test("18: every acknowledged emission arrives exactly once, in order, terminal last")
  func losslessness() async throws {
    let host = IdentifiedDeltaAdapter(count: 90)
    let rig = try makeRig(
      id: "lossless-\(UUID().uuidString)",
      hostAdapter: host,
      store: FileStore(directory: temporaryDirectory()),
      budgets: Budgets(maxTurns: 2, maxToolCalls: 0, wallDeadlineMillis: 30_000)
    )
    _ = await rig.session.open()

    let stream = await rig.session.run("emit")
    // Let the pipeline fill and an emission park before consuming anything.
    try await Task.sleep(for: .seconds(1))
    let events = try await collect(stream)
    let outcome = await stream.outcome

    #expect(outcome.result == .completed(text: "done"))
    #expect(outcome.sinkDetached == nil, "the consumer came back well inside the stall bound")
    #expect(
      events.compactMap(\.textDeltaValue) == (0..<90).map { "d\($0)" },
      "every acknowledged delta, exactly once, in order")
    #expect(await host.log.accepted == 91, "90 deltas and the terminal")
    #expect(await host.log.rejections.isEmpty)

    // The terminal went through the same pending slot, so it is delivered after every delta.
    let names = events.map(\.name)
    let lastDelta = try #require(names.lastIndex(of: "textDelta"))
    let message = try #require(names.firstIndex(of: "assistantMessage"))
    #expect(message > lastDelta)
    #expect(names.last == "runFinished")
    await rig.shutDown()
  }
}

// MARK: - Item 20: push delivery

/// What a Swift push sink was handed, and whether two calls ever overlapped.
///
/// `EventSink.onEvent` is synchronous and the facade calls it from **one** drain coroutine, one
/// event at a time, waiting for each call to return. `depth` is what proves that: it is raised on
/// entry and lowered on exit, and `maxConcurrent` would be 2 if the facade ever ran two deliveries
/// at once. Each call also spends a little time inside, so an overlap would have a window to
/// happen in rather than being missed by luck.
final class PushSinkRecorder: Sendable {
  private let lock = NSLock()
  nonisolated(unsafe) private var received: [Event] = []
  nonisolated(unsafe) private var depth = 0
  nonisolated(unsafe) private var peakDepth = 0

  /// From this call onwards (1-based), block the calling thread for `blockSeconds`.
  private let blockFrom: Int?
  private let blockSeconds: TimeInterval

  init(blockFrom: Int? = nil, blockSeconds: TimeInterval = 0) {
    self.blockFrom = blockFrom
    self.blockSeconds = blockSeconds
  }

  func onEvent(_ event: Event) {
    let ordinal: Int = lock.withLock {
      received.append(event)
      depth += 1
      peakDepth = max(peakDepth, depth)
      return received.count
    }
    if let blockFrom, ordinal >= blockFrom {
      // A real thread block: `onEvent` cannot suspend, so this is what a wedged host looks like.
      Thread.sleep(forTimeInterval: blockSeconds)
    } else {
      usleep(200)
    }
    lock.withLock { depth -= 1 }
  }

  var events: [Event] { lock.withLock { received } }
  var count: Int { lock.withLock { received.count } }
  var maxConcurrent: Int { lock.withLock { peakDepth } }
}

@Suite("Consumer subset (item 20): push delivery through a Swift EventSink")
struct PushDeliveryTests {

  @Test("20: a push sink receives every event in core order, one at a time")
  func pushSinkOrdering() async throws {
    let tool = TestTool(kind: .write)
    let rig = try makeRig(
      id: "push-\(UUID().uuidString)",
      steps: [
        .respond(text: "", calls: [callEcho("a1", "row-1")], deltas: ["d0", "d1", "d2"]),
        .respond(text: "done"),
      ],
      tools: [tool],
      store: FileStore(directory: temporaryDirectory())
    )
    _ = await rig.session.open()

    let sink = PushSinkRecorder()
    let outcome = await rig.session.run("go", sink: sink.onEvent)

    #expect(outcome.result == .completed(text: "done"))
    #expect(outcome.hostCallbackFailure == nil)
    #expect(outcome.sinkDetached == nil)
    #expect(sink.maxConcurrent == 1, "the facade delivered two events at once")

    let names = sink.events.map(\.name)
    #expect(names.first == "runStarted")
    #expect(sink.events.compactMap(\.textDeltaValue) == ["d0", "d1", "d2"])
    let started = try #require(names.firstIndex(of: "actionStarted"))
    let completed = try #require(names.firstIndex(of: "actionCompleted"))
    #expect(started < completed, "core order is preserved end to end")
    // Spec §2.3: the terminal outcome is not an event, so a push sink is never handed
    // `runFinished`; it is synthesised for a *pull* consumer only. The outcome is the return value.
    #expect(names.contains("runFinished") == false)
    #expect(sink.events.allSatisfy { $0.runId == outcome.runId })

    #expect(await tool.recorder.executions == 1)
    await rig.shutDown()
  }

  /// A push sink that wedges is detached, the run is not held hostage by it, and the note says so.
  /// Which of the two stall paths lands — mid-run (`"consumer stalled for …"`) or post-run drain
  /// (`"consumer stalled during drain for …"`, bounded by `DRAIN_BUDGET_MILLIS`) — depends on how
  /// far the run got before the buffer filled, so only the common prefix and a real duration are
  /// asserted.
  @Test("20: a push sink that blocks its third call is detached and the run still ends")
  func blockingPushSinkIsDetached() async throws {
    let scripted = ScriptedAdapter([
      .respond(text: "done", deltas: (0..<200).map { "d\($0)" })
    ])
    let adapter = scripted.makeAdapter()
    let session = try Session(
      id: "push-stall-\(UUID().uuidString)",
      config: SessionConfig(
        instructions: "be brief",
        budgets: Budgets(maxTurns: 2, maxToolCalls: 0, wallDeadlineMillis: 3_000)),
      adapter: adapter,
      store: FileStore(directory: temporaryDirectory())
    )
    _ = await session.open()

    let sink = PushSinkRecorder(blockFrom: 3, blockSeconds: 5)
    let outcome = await session.run("stream a lot", sink: sink.onEvent)

    let note = try #require(outcome.sinkDetached, "the wedged sink was never detached")
    #expect(note.hasPrefix("consumer stalled"))
    let millis = Int(String(note.split(separator: " ").dropLast().last ?? ""))
    #expect((millis ?? 0) > 0, "the note must report a real wait, not 0 ms: \(note)")
    #expect(outcome.hostCallbackFailure == nil, "a slow sink is not a throwing one")

    // Nothing more is handed to a sink that has been declared stalled.
    let delivered = sink.count
    try await Task.sleep(for: .milliseconds(300))
    #expect(sink.count == delivered)
    #expect(delivered < 200, "the sink was cut off well short of the script")

    await session.close()
    adapter.close()
  }

  @Test("20: resume delivers to a push sink too")
  func resumePushesToASink() async throws {
    let tool = TestTool(kind: .write)
    let file = FileStore(directory: temporaryDirectory())
    let rig = try makeRig(
      id: "push-resume-\(UUID().uuidString)",
      steps: [.respond(text: "", calls: [callEcho("a1", "row-1")]), .respond(text: "written")],
      tools: [tool],
      policy: ConfirmWrites(prompt: "write row-1?"),
      store: file
    )
    _ = await rig.session.open()

    let pending = await (await rig.session.run("write it")).outcome
    guard case .awaitingConfirmation(let confirmation?) = pending.result else {
      Issue.record("expected a pending confirmation, got \(pending.result)")
      await rig.shutDown()
      return
    }

    let sink = PushSinkRecorder()
    let outcome = await rig.session.resume(
      .approve(actionKey: confirmation.actionKey), sink: sink.onEvent)

    #expect(outcome.result == .completed(text: "written"))
    #expect(sink.maxConcurrent == 1)
    let names = sink.events.map(\.name)
    #expect(names.contains("actionStarted"))
    #expect(names.contains("actionCompleted"))
    #expect(names.contains("runFinished") == false)
    #expect(await tool.recorder.executions == 1)

    let state = try #require(file.storedState(rig.session.id))
    #expect(
      (state["completedActions"]?.arrayValue ?? []).contains {
        $0["status"]?["type"]?.stringValue == "completed"
      })
    await rig.shutDown()
  }
}
