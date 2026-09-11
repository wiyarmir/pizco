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
    let outcome = try await stream.outcome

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
    let outcome = try await stream.outcome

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
    let outcome = try await stream.outcome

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
    let outcome = try await stream.outcome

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
    // Cancelling the consuming task releases the event buffer; it does not end the run, so the
    // task stays parked in `nextEvent()` until the run finishes. The run is ended next.
    consumer.cancel()
    fixture.session.cancel(stream)

    let outcome = try await stream.outcome
    _ = await consumer.result
    #expect(outcome.result == .cancelled)

    let observed = await tool.recorder.observedCancellation
    #expect(observed, "the tool's task was never cancelled")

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

    let outcome = try await stream.outcome
    _ = await consumer.result

    #expect(outcome.result == .cancelled)
    let observed = await tool.recorder.observedCancellation
    #expect(observed, "the host cancel token was never invoked")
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
      let outcome = try await stream.outcome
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
