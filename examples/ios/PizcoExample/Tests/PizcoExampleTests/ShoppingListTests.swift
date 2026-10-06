import XCTest

@testable import PizcoExample

/// The durable repository contract of design §4.1, bullet by bullet.
final class ShoppingListTests: XCTestCase {

  private var directory: URL!

  override func setUpWithError() throws {
    directory = FileManager.default.temporaryDirectory
      .appendingPathComponent("pizco-list-\(UUID().uuidString)", isDirectory: true)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
  }

  override func tearDownWithError() throws {
    try? FileManager.default.removeItem(at: directory)
  }

  func testMissingStorageStartsEmpty() async throws {
    let list = try await ShoppingList.open(directory: directory)
    let snapshot = await list.snapshot
    XCTAssertEqual(snapshot.items, [])
    XCTAssertEqual(snapshot.ledger, [])
  }

  /// The effect and its ledger entry are one document write, and a second process sees both.
  func testTheEffectAndItsLedgerEntryCommitTogetherAndSurviveAReopen() async throws {
    let list = try await ShoppingList.open(directory: directory)
    let entry = try await list.commit(
      item: Item(name: "milk", quantity: 2),
      operationKey: "add_item:r1",
      outputJson: #"{"total":1}"#)
    XCTAssertEqual(entry.sequence, 1)

    let reopened = try await ShoppingList.open(directory: directory)
    let snapshot = await reopened.snapshot
    XCTAssertEqual(snapshot.items, [Item(name: "milk", quantity: 2)])
    XCTAssertEqual(snapshot.ledger.count, 1)
    XCTAssertEqual(snapshot.ledger[0].operationKey, "add_item:r1")
  }

  /// The ledger entry stores the tool's own success output, so a recovery can answer
  /// `succeeded(entry.output)` with the original result (design §4.1, R-133).
  func testTheLedgerStoresTheToolsOwnOutput() async throws {
    let list = try await ShoppingList.open(directory: directory)
    try await list.commit(
      item: Item(name: "milk", quantity: 2),
      operationKey: "add_item:r1",
      outputJson: #"{"accepted":{"name":"milk","quantity":2},"total":1}"#)

    let reopened = try await ShoppingList.open(directory: directory)
    let stored = await reopened.entry(forOperationKey: "add_item:r1")
    let entry = try XCTUnwrap(stored)
    XCTAssertEqual(
      entry.outputJson, #"{"accepted":{"name":"milk","quantity":2},"total":1}"#)
  }

  /// In-memory state is published **only after** the file commit succeeds. A publish that fails
  /// leaves the snapshot exactly as it was, and nothing reaches the observer — which is what makes
  /// ledger absence a proof of `DidNotHappen`.
  func testAFailedPublishLeavesMemoryAndTheObserverUntouched() async throws {
    let observed = Observed()
    let list = ShoppingList(
      file: directory.appendingPathComponent(ShoppingList.documentPath),
      replace: { _, _ in throw RepositoryFailure.writeFailed("the rename was refused") },
      observer: { snapshot in observed.record(snapshot) }
    )
    try await list.load()

    do {
      try await list.commit(
        item: Item(name: "milk", quantity: 2), operationKey: "add_item:r1", outputJson: "{}")
      XCTFail("the commit must raise when the document cannot be published")
    } catch {
      XCTAssertTrue("\(error)".contains("could not publish"), "\(error)")
    }

    let snapshot = await list.snapshot
    XCTAssertEqual(snapshot.items, [], "memory must be unchanged when the file commit failed")
    XCTAssertEqual(snapshot.ledger, [])
    XCTAssertEqual(observed.count, 0, "nothing may be published before the file commit succeeds")
    XCTAssertFalse(
      FileManager.default.fileExists(
        atPath: directory.appendingPathComponent(ShoppingList.documentPath).path),
      "the target document must not exist after a refused publish")
  }

  /// Corrupt or unreadable storage fails construction explicitly; nothing is reset silently.
  func testCorruptStorageFailsRatherThanResetting() async throws {
    let file = directory.appendingPathComponent(ShoppingList.documentPath)
    try FileManager.default.createDirectory(
      at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
    try Data("not a document".utf8).write(to: file)

    do {
      _ = try await ShoppingList.open(directory: directory)
      XCTFail("a corrupt document must not open")
    } catch let failure as RepositoryFailure {
      guard case .corrupt(let path, _) = failure else {
        return XCTFail("expected .corrupt, got \(failure)")
      }
      XCTAssertEqual(path, file.path)
    }
    XCTAssertEqual(
      try String(contentsOf: file, encoding: .utf8), "not a document",
      "the corrupt document must be left exactly as it was")
  }

  func testAForeignFormatVersionIsCorruptToo() async throws {
    let file = directory.appendingPathComponent(ShoppingList.documentPath)
    try FileManager.default.createDirectory(
      at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
    try Data(#"{"formatVersion":99,"items":[],"ledger":[]}"#.utf8).write(to: file)

    do {
      _ = try await ShoppingList.open(directory: directory)
      XCTFail("a foreign format version must not open")
    } catch let failure as RepositoryFailure {
      guard case .corrupt(_, let reason) = failure else {
        return XCTFail("expected .corrupt, got \(failure)")
      }
      XCTAssertTrue(reason.contains("formatVersion 99"), reason)
    }
  }

  func testSequenceNumbersAreATotalOrderAcrossProcessLifetimes() async throws {
    let first = try await ShoppingList.open(directory: directory)
    try await first.commit(
      item: Item(name: "milk", quantity: 1), operationKey: "add_item:r1", outputJson: "{}")
    let second = try await ShoppingList.open(directory: directory)
    let entry = try await second.commit(
      item: Item(name: "bread", quantity: 1), operationKey: "add_item:r2", outputJson: "{}")
    XCTAssertEqual(entry.sequence, 2)
    let sequences = await second.ledger.map(\.sequence)
    XCTAssertEqual(sequences, [1, 2])
  }
}

/// Counts what the repository published, from the observer's own thread.
private final class Observed: @unchecked Sendable {
  private let lock = NSLock()
  private var snapshots: [ListSnapshot] = []

  func record(_ snapshot: ListSnapshot) {
    lock.lock()
    defer { lock.unlock() }
    snapshots.append(snapshot)
  }

  var count: Int {
    lock.lock()
    defer { lock.unlock() }
    return snapshots.count
  }
}
