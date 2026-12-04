import CryptoKit
import Foundation
import PizcoScripted
import XCTest

@testable import PizcoSwift

/// Bounded image input through the Swift API (P-13): `Session.run(parts:)`, a Swift
/// `ImageSource`/`ImageReader` pulled by the facade, and the format-2 `HostModelRequest`.
final class ImageInputTests: XCTestCase {

  private static let png = ImageInput(
    mediaTypes: ["image/png"], maxImagesPerRequest: 8, maxBytesPerImage: 5_242_880,
    maxBytesPerRequest: 20_971_520)

  private let bytes = Data((0..<100_000).map { UInt8(truncatingIfNeeded: $0 &* 31 &+ 7) })

  private var ref: ImageRef {
    ImageRef(
      id: "img-1", mediaType: "image/png", byteCount: Int64(bytes.count),
      sha256: SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined())
  }

  func testRunPartsReachesHostAdapter() async throws {
    let source = RecordingImageSource(bytes)
    let fixture = try makeImageFixture(
      steps: [.respond(text: "a cat")], source: source, imageInput: Self.png)

    let outcome = await fixture.session.run(
      parts: [.text("what is this?"), .image(ref)], sink: { _ in })

    XCTAssertEqual(outcome.result, .completed(text: "a cat"))
    let requests = await fixture.scripted.recorder.requests
    XCTAssertEqual(requests.count, 1)
    let request = try XCTUnwrap(requests.first)
    XCTAssertEqual(request.format, 2)
    let content = try XCTUnwrap(request.messages.last?["content"]?.arrayValue)
    XCTAssertEqual(content.map { $0["type"]?.stringValue }, ["text", "image"])
    XCTAssertEqual(request.images.map(\.id), ["img-1"])
    XCTAssertEqual(request.images.first?.data, bytes)

    let stored = await fixture.store.storedState(fixture.session.id)
    let state = try XCTUnwrap(stored)
    XCTAssertEqual(state["formatVersion"]?.integerValue, 2)
    XCTAssertFalse(
      state.jsonString.contains(bytes.prefix(48).base64EncodedString()),
      "the stored state carries image bytes")
    // One open at send (validation), one at request build; each closed exactly once.
    let closed = await eventually { await source.closes == 2 }
    XCTAssertTrue(closed)
    let opens = await source.opens
    XCTAssertEqual(opens, 2)
  }

  func testReadsAreBounded() async throws {
    let source = RecordingImageSource(bytes)
    let fixture = try makeImageFixture(
      steps: [.respond(text: "ok")], source: source, imageInput: Self.png)

    let outcome = await fixture.session.run(parts: [.image(ref)], sink: { _ in })

    XCTAssertEqual(outcome.result, .completed(text: "ok"))
    let requested = await source.requested
    XCTAssertFalse(requested.isEmpty)
    XCTAssertTrue(requested.allSatisfy { $0 > 0 && $0 <= 65_536 }, "\(requested)")
  }

  func testOversizedDataIsRejected() async throws {
    let source = RecordingImageSource(bytes, oversize: true)
    let fixture = try makeImageFixture(steps: [], source: source, imageInput: Self.png)

    let outcome = await fixture.session.run(parts: [.image(ref)], sink: { _ in })

    XCTAssertEqual(outcome.result.failureCode, "image_unavailable")
    let closed = await eventually { await source.closes == 1 }
    XCTAssertTrue(closed)
    let requests = await fixture.scripted.recorder.requests
    XCTAssertTrue(requests.isEmpty)
  }

  func testCancellationCancelsTheSwiftReadAndCloses() async throws {
    let source = RecordingImageSource(bytes, hang: true)
    let fixture = try makeImageFixture(steps: [], source: source, imageInput: Self.png)

    let stream = await fixture.session.run(parts: [.image(ref)])
    let reading = await eventually { await source.readsStarted > 0 }
    XCTAssertTrue(reading)
    stream.cancel()

    let outcome = await stream.outcome
    XCTAssertEqual(outcome.result, .cancelled)
    let observed = await eventually { await source.observedCancellation }
    XCTAssertTrue(observed, "the read's task was not cancelled")
    let closed = await eventually { await source.closes == 1 }
    XCTAssertTrue(closed)
    // The read saw its cancellation first, and only then was the reader closed, once.
    let events = await source.events
    XCTAssertEqual(events, ["cancelled", "close"])
    let writes = await fixture.store.writes
    XCTAssertEqual(writes, 0)
  }

  func testTheHttpAdapterRefusesANegativeImageLimit() {
    let negative = ImageInput(
      mediaTypes: ["image/png"], maxImagesPerRequest: 1, maxBytesPerImage: -1,
      maxBytesPerRequest: 10)
    XCTAssertThrowsError(
      try ModelAdapter.http(baseUrl: "http://127.0.0.1:1", model: "m", imageInput: negative)
    ) { error in
      XCTAssertEqual(
        error as? CreateFailure,
        .adapter("imageInput.maxBytesPerImage must not be negative, was -1"))
    }
  }

  func testHostRequestRejectsMissingAndOldFormat() throws {
    let body = #""instructions":"x","messages":[],"tools":[],"limits":{}"#
    XCTAssertThrowsError(try HostModelRequest(json: "{\(body)}"))
    XCTAssertThrowsError(try HostModelRequest(json: #"{"format":1,"# + body + "}"))
    XCTAssertThrowsError(try HostModelRequest(json: #"{"format":3,"# + body + "}"))
    XCTAssertEqual(try HostModelRequest(json: #"{"format":2,"# + body + "}").format, 2)
  }

  // MARK: - fixture

  private struct ImageFixture {
    let session: Session
    let scripted: ScriptedAdapter
    let adapter: ModelAdapter
    let store: InMemoryStore
  }

  private func makeImageFixture(
    steps: [ScriptedStep],
    source: RecordingImageSource,
    imageInput: ImageInput?
  ) throws -> ImageFixture {
    let scripted = ScriptedAdapter(steps)
    let adapter = ModelAdapter.host(scripted, identity: "scripted-images", imageInput: imageInput)
    let store = InMemoryStore()
    let session = try Session(
      id: "s-\(UUID().uuidString)",
      config: SessionConfig(
        instructions: "be brief",
        budgets: Budgets(maxTurns: 4, maxToolCalls: 4, maxRepairs: 1, wallDeadlineMillis: 20_000)),
      adapter: adapter,
      store: store,
      imageSource: source
    )
    return ImageFixture(session: session, scripted: scripted, adapter: adapter, store: store)
  }
}

/// A Swift image source over one `Data`. Every reader serves it in chunks of exactly the size
/// asked for; `oversize` answers each read with one byte more, and `hang` never answers a read
/// until its task is cancelled.
private actor RecordingImageSource: ImageSource {
  private let bytes: Data
  private let oversize: Bool
  private let hang: Bool

  private(set) var opens = 0
  private(set) var closes = 0
  private(set) var readsStarted = 0
  private(set) var requested: [Int] = []
  private(set) var observedCancellation = false
  /// `"cancelled"` when a read saw its task cancelled, `"close"` for every close, in order.
  private(set) var events: [String] = []

  init(_ bytes: Data, oversize: Bool = false, hang: Bool = false) {
    self.bytes = bytes
    self.oversize = oversize
    self.hang = hang
  }

  func open(id: String) async throws -> (any ImageReader)? {
    opens += 1
    return Reader(source: self)
  }

  fileprivate func read(at position: Int, maxBytes: Int) async throws -> Data? {
    requested.append(maxBytes)
    readsStarted += 1
    if hang {
      do {
        try await Task.sleep(for: .seconds(3600))
      } catch {
        observedCancellation = Task.isCancelled
        if observedCancellation { events.append("cancelled") }
        throw error
      }
    }
    if oversize { return Data(count: maxBytes + 1) }
    guard position < bytes.count else { return nil }
    return bytes.subdata(in: position..<min(bytes.count, position + maxBytes))
  }

  fileprivate func recordClose() {
    closes += 1
    events.append("close")
  }

  private actor Reader: ImageReader {
    private let source: RecordingImageSource
    private var position = 0

    init(source: RecordingImageSource) { self.source = source }

    func read(maxBytes: Int) async throws -> Data? {
      let data = try await source.read(at: position, maxBytes: maxBytes)
      position += data?.count ?? 0
      return data
    }

    func close() async { await source.recordClose() }
  }
}

extension RunResult {
  fileprivate var failureCode: String? {
    if case .failed(let failure) = self { return failure?.code }
    return nil
  }
}
