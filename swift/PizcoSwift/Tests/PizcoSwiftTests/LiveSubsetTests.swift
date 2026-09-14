import Foundation
import PizcoScripted

@testable import PizcoSwift

import Testing

//
//  LiveSubsetTests.swift — spec §4's "Live subset".
//
//  These run the Swift facade against a **real** OpenAI-compatible server over the HTTP adapter
//  (Ktor Darwin), and only when the maintainer points them at one:
//
//      PIZCO_HTTP_BASE_URL=http://127.0.0.1:8080/v1 PIZCO_HTTP_MODEL=some-model \
//        swift/PizcoSwift/build.sh
//
//  Without both variables every test here is **skipped**, never passed: the `.enabled(if:)` trait
//  makes Swift Testing report it as a skip, and `LiveEnv` prints the reason once per process.
//
//  Compatibility assertions only. A model's text is not a contract, so nothing here asserts on it:
//  the questions are "did a tool call happen", "did deltas arrive", "did cancelling end the run",
//  "did the revision advance". Evidence is labelled by the target it ran on — macOS or iOS
//  Simulator — and never as device evidence.
//

/// The live configuration, read once.
enum LiveEnv {
  static let baseUrl = ProcessInfo.processInfo.environment["PIZCO_HTTP_BASE_URL"]
  static let model = ProcessInfo.processInfo.environment["PIZCO_HTTP_MODEL"]
  static let apiKey = ProcessInfo.processInfo.environment["PIZCO_HTTP_API_KEY"]

  static let configured: Bool = {
    let ready = !(baseUrl ?? "").isEmpty && !(model ?? "").isEmpty
    announce(ready)
    return ready
  }()

  /// What this evidence may be labelled as. Never "device": an iOS run here is a Simulator run,
  /// and the assertion below is what proves it.
  static var targetLabel: String {
    #if os(iOS)
      return "iOS Simulator"
    #else
      return "macOS"
    #endif
  }

  /// True when the process really is running on a Simulator, checked rather than assumed.
  static var isSimulator: Bool {
    ProcessInfo.processInfo.environment["SIMULATOR_UDID"] != nil
      || ProcessInfo.processInfo.environment["SIMULATOR_DEVICE_NAME"] != nil
  }

  private static let printed = LiveAnnouncement()

  private static func announce(_ ready: Bool) {
    guard printed.claim() else { return }
    if ready {
      print(
        "[pizco] live subset ENABLED on \(targetLabel): "
          + "PIZCO_HTTP_BASE_URL=\(baseUrl ?? "") PIZCO_HTTP_MODEL=\(model ?? "")")
    } else {
      print(
        "[pizco] live subset SKIPPED on \(targetLabel): "
          + "set PIZCO_HTTP_BASE_URL and PIZCO_HTTP_MODEL to run it against a local server")
    }
  }
}

/// Prints the reason exactly once, however many tests ask.
final class LiveAnnouncement: Sendable {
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

/// A live rig: the HTTP adapter, a Swift tool and a file store.
private struct LiveRig {
  let session: Session
  let adapter: ModelAdapter
  let tool: TestTool
  let store: FileStore
  let id: String

  static func make(id: String) throws -> LiveRig {
    let adapter = try ModelAdapter.http(
      baseUrl: LiveEnv.baseUrl ?? "",
      model: LiveEnv.model ?? "",
      apiKey: LiveEnv.apiKey
    )
    let tool = TestTool(kind: .read)
    let store = FileStore(directory: temporaryDirectory())
    let session = try Session(
      id: id,
      config: SessionConfig(
        instructions:
          "You are a test harness. When asked to echo something, call the swift_echo tool.",
        budgets: Budgets(
          maxTurns: 4, maxToolCalls: 4, maxRepairs: 1, wallDeadlineMillis: 120_000)),
      adapter: adapter,
      tools: [tool],
      store: store
    )
    return LiveRig(session: session, adapter: adapter, tool: tool, store: store, id: id)
  }

  func shutDown() async {
    await session.close()
    adapter.close()
  }
}

@Suite("Live subset (HTTP adapter, env-gated)")
struct LiveSubsetTests {

  @Test(
    "live: a Swift tool round trip against a real model",
    .enabled(if: LiveEnv.configured))
  func swiftToolRoundTrip() async throws {
    print("[pizco] live evidence target: \(LiveEnv.targetLabel)")
    #if os(iOS)
      #expect(LiveEnv.isSimulator, "an iOS live run is Simulator evidence, never device evidence")
    #endif

    let rig = try LiveRig.make(id: "live-tool-\(UUID().uuidString)")
    _ = await rig.session.open()

    let stream = await rig.session.run(
      "Call the swift_echo tool with text set to the word pizco. Then stop.")
    let events = try await collect(stream)
    let outcome = await stream.outcome

    // Compatibility only: a tool call happened and the runtime recorded it. Nothing about text.
    #expect(await rig.tool.recorder.executions >= 1, "the model never called the Swift tool")
    #expect(events.contains { $0.name == "actionCompleted" })
    let state = try #require(rig.store.storedState(rig.id))
    #expect((state["completedActions"]?.arrayValue ?? []).isEmpty == false)
    switch outcome.result {
    case .completed, .awaitingInput, .exhausted:
      break
    default:
      Issue.record("the live run ended \(outcome.result)")
    }
    await rig.shutDown()
  }

  @Test("live: streamed deltas arrive", .enabled(if: LiveEnv.configured))
  func streamedDeltas() async throws {
    print("[pizco] live evidence target: \(LiveEnv.targetLabel)")
    let rig = try LiveRig.make(id: "live-deltas-\(UUID().uuidString)")
    _ = await rig.session.open()

    let stream = await rig.session.run("Write two short sentences about the sea.")
    let events = try await collect(stream)
    _ = await stream.outcome

    #expect(events.filter(\.isTextDelta).count > 0, "the server streamed no deltas")
    #expect(events.last?.name == "runFinished")
    await rig.shutDown()
  }

  @Test("live: cancelling ends a real run", .enabled(if: LiveEnv.configured))
  func cancellationEndsARealRun() async throws {
    print("[pizco] live evidence target: \(LiveEnv.targetLabel)")
    let rig = try LiveRig.make(id: "live-cancel-\(UUID().uuidString)")
    _ = await rig.session.open()

    let stream = await rig.session.run("Write a very long essay about the sea, at least 2000 words.")
    let iterator = stream.makeAsyncIterator()
    // RunStarted precedes the HTTP request. Wait for output from the model so this proves
    // cancellation during real inference, rather than cancellation before generation starts.
    var receivedModelOutput = false
    while let event = try await iterator.next() {
      if event.isTextDelta {
        receivedModelOutput = true
        break
      }
    }
    #expect(receivedModelOutput, "no model output arrived before cancellation")
    rig.session.cancel(stream)
    let outcome = await stream.outcome

    #expect(outcome.result == .cancelled)
    withExtendedLifetime(iterator) {}
    await rig.shutDown()
  }

  @Test("live: a recreated session advances the revision", .enabled(if: LiveEnv.configured))
  func sessionRecreationAdvancesTheRevision() async throws {
    print("[pizco] live evidence target: \(LiveEnv.targetLabel)")
    let id = "live-recreate-\(UUID().uuidString)"
    let first = try LiveRig.make(id: id)
    _ = await first.session.open()
    _ = await (await first.session.run("Say hello in one word.")).outcome
    let revisionAfterFirst = try #require(first.store.storedRevision(id))
    await first.shutDown()

    // The same id and the same directory, a brand new Session and a brand new adapter.
    let adapter = try ModelAdapter.http(
      baseUrl: LiveEnv.baseUrl ?? "", model: LiveEnv.model ?? "", apiKey: LiveEnv.apiKey)
    let second = try Session(
      id: id,
      config: SessionConfig(instructions: "You are a test harness."),
      adapter: adapter,
      store: first.store
    )
    let reopened = await second.open()
    guard case .opened(let snapshot?) = reopened.result else {
      Issue.record("reopen was \(reopened.result)")
      await second.close()
      adapter.close()
      return
    }
    #expect(snapshot.revision == revisionAfterFirst)

    _ = await (await second.run("Say goodbye in one word.")).outcome
    let revisionAfterSecond = try #require(first.store.storedRevision(id))
    #expect(revisionAfterSecond > revisionAfterFirst, "the revision chain kept advancing")
    await second.close()
    adapter.close()
  }
}
