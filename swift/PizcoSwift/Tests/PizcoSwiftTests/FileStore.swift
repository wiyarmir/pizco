import Foundation

@testable import PizcoSwift

//
//  FileStore.swift — a durable `PizcoSessionStore` over a directory, and the wrappers that make it
//  fail on purpose (spec §4 item 11, §2.5).
//
//  The protocol's obligation (R-90) is that compare and write are **one atomic step**: the facade
//  can detect a store that *reports* a wrong revision, never one that silently loses a race. This
//  store honours it two ways at once:
//
//    * a per-session `NSLock` held across the compare and the write. The whole critical section is
//      synchronous — there is no `await` inside it — so nothing can interleave between reading the
//      current revision and replacing the file. An actor would not be enough: `compareAndSet` is
//      `async`, and an actor releases its isolation at every suspension point;
//    * the write itself goes to a temp file in the same directory and is moved onto the target with
//      `rename(2)`, so a reader never sees a half-written state and a crash leaves either the old
//      file or the new one.
//
//  `FileStore(unlocked: true)` is the negative control: it takes no lock and deliberately suspends
//  between the compare and the write. Item 11 uses it to show what the obligation buys and what the
//  facade can and cannot see when it is broken.
//

/// What one session's file holds: the revision, and the opaque state text the facade gave us.
private struct StoredRow: Codable {
  let revision: Int64
  let state: String
}

/// `NSLock` per session id. The registry's own lock only guards the dictionary; the per-session
/// lock is what a store call holds across its compare and its write.
private final class LockRegistry: Sendable {
  private let guardLock = NSLock()
  nonisolated(unsafe) private var locks: [String: NSLock] = [:]

  private func lock(for id: String) -> NSLock {
    guardLock.lock()
    defer { guardLock.unlock() }
    if let existing = locks[id] { return existing }
    let created = NSLock()
    locks[id] = created
    return created
  }

  /// Runs `body` with this session's lock held. `body` is synchronous by construction: the
  /// atomicity obligation is exactly that nothing may interleave between compare and write.
  func withLock<T>(_ id: String, _ body: () throws -> T) rethrows -> T {
    let sessionLock = lock(for: id)
    sessionLock.lock()
    defer { sessionLock.unlock() }
    return try body()
  }
}

/// Call counts, readable from a test while the store is in use.
final class StoreCounters: Sendable {
  private let lock = NSLock()
  nonisolated(unsafe) private var loadCount = 0
  nonisolated(unsafe) private var casCount = 0
  nonisolated(unsafe) private var writeCount = 0

  nonisolated(unsafe) private var revisions: [Int64] = []

  func countLoad() { lock.withLock { loadCount += 1 } }
  func countCas() -> Int { lock.withLock { casCount += 1; return casCount } }
  func countWrite(_ revision: Int64) { lock.withLock { writeCount += 1; revisions.append(revision) } }

  var loads: Int { lock.withLock { loadCount } }
  var casAttempts: Int { lock.withLock { casCount } }
  var writes: Int { lock.withLock { writeCount } }
  /// Every revision this store actually committed, in order — the chain item 12 asserts on.
  var writtenRevisions: [Int64] { lock.withLock { revisions } }
}

/// A `PizcoSessionStore` over one directory, one file per session id.
final class FileStore: PizcoSessionStore {
  let directory: URL
  let counters = StoreCounters()

  /// When true the store takes no lock and yields between the compare and the write — the broken
  /// store item 11 measures against.
  private let unlocked: Bool
  private let registry = LockRegistry()

  init(directory: URL? = nil, unlocked: Bool = false) {
    self.directory =
      directory
      ?? FileManager.default.temporaryDirectory
        .appendingPathComponent("pizco-store-\(UUID().uuidString)", isDirectory: true)
    self.unlocked = unlocked
    try? FileManager.default.createDirectory(
      at: self.directory, withIntermediateDirectories: true)
  }

  // MARK: The protocol

  func load(_ sessionId: String) async throws -> LoadResult {
    counters.countLoad()
    if unlocked { return try readRow(sessionId).map(Self.loadResult) ?? .missing }
    return try registry.withLock(sessionId) {
      try readRow(sessionId).map(Self.loadResult) ?? .missing
    }
  }

  func compareAndSet(
    _ sessionId: String,
    expectedRevision: Int64?,
    state: String
  ) async throws -> CasResult {
    _ = counters.countCas()
    guard unlocked else {
      // Compare and write inside one lock, with no suspension point between them.
      return try registry.withLock(sessionId) {
        let current = try readRow(sessionId)
        guard current?.revision == expectedRevision else {
          return .conflict(currentRevision: current?.revision, currentStateJson: current?.state)
        }
        return try write(sessionId, expectedRevision: expectedRevision, state: state)
      }
    }
    // The negative control: read, suspend, then write regardless of what happened in between.
    let current = try readRow(sessionId)
    await Task.yield()
    try? await Task.sleep(for: .milliseconds(20))
    guard current?.revision == expectedRevision else {
      return .conflict(currentRevision: current?.revision, currentStateJson: current?.state)
    }
    return try write(sessionId, expectedRevision: expectedRevision, state: state)
  }

  // MARK: Reading, for the assertions

  func url(_ sessionId: String) -> URL {
    directory.appendingPathComponent("\(sessionId).json")
  }

  func storedRevision(_ sessionId: String) -> Int64? {
    (try? readRow(sessionId))?.revision
  }

  func storedState(_ sessionId: String) -> JSONValue? {
    guard let row = try? readRow(sessionId) else { return nil }
    return try? JSONValue(jsonString: row.state)
  }

  /// The raw text, for a wrapper that must report the state it holds on a conflict.
  func storedStateJson(_ sessionId: String) -> String? {
    (try? readRow(sessionId))?.state
  }

  /// Overwrites one session's file, bypassing the compare — how a test plants state a `load` must
  /// reject (a foreign format version, unreadable bytes).
  func plant(_ sessionId: String, revision: Int64, state: String) throws {
    let data = try JSONEncoder().encode(StoredRow(revision: revision, state: state))
    try atomicallyReplace(url(sessionId), with: data)
  }

  // MARK: Internals

  private static func loadResult(_ row: StoredRow) -> LoadResult {
    // The facade decodes the state and checks the version itself; a store only has to be able to
    // say "this is not a format I wrote". Reading the version out of the JSON is exactly what a
    // real store does before handing bytes back.
    guard let value = try? JSONValue(jsonString: row.state),
      let found = value["formatVersion"]?.integerValue
    else {
      return .found(revision: row.revision, stateJson: row.state)
    }
    guard Int(found) == sessionFormatVersion else {
      return .incompatibleFormat(found: Int(found), expected: sessionFormatVersion)
    }
    return .found(revision: row.revision, stateJson: row.state)
  }

  private func readRow(_ sessionId: String) throws -> StoredRow? {
    let target = url(sessionId)
    guard FileManager.default.fileExists(atPath: target.path) else { return nil }
    let data: Data
    do {
      data = try Data(contentsOf: target)
    } catch {
      throw StoreFailure("could not read \(target.lastPathComponent): \(error)")
    }
    do {
      return try JSONDecoder().decode(StoredRow.self, from: data)
    } catch {
      throw StoreFailure("\(target.lastPathComponent) is not a session row: \(error)")
    }
  }

  private func write(
    _ sessionId: String,
    expectedRevision: Int64?,
    state: String
  ) throws -> CasResult {
    let next = (expectedRevision ?? 0) + 1
    let data = try JSONEncoder().encode(StoredRow(revision: next, state: state))
    try atomicallyReplace(url(sessionId), with: data)
    counters.countWrite(next)
    return .stored(newRevision: next)
  }

  /// Temp file in the same directory, then `rename(2)` onto the target: atomic for any reader.
  private func atomicallyReplace(_ target: URL, with data: Data) throws {
    let temp = directory.appendingPathComponent(".tmp-\(UUID().uuidString)")
    do {
      try data.write(to: temp)
    } catch {
      throw StoreFailure("could not write \(temp.lastPathComponent): \(error)")
    }
    if rename(temp.path, target.path) != 0 {
      let code = errno
      try? FileManager.default.removeItem(at: temp)
      throw StoreFailure("rename onto \(target.lastPathComponent) failed with errno \(code)")
    }
  }
}

/// Core's `SESSION_FORMAT_VERSION`. The facade compares the `formatVersion` inside the state
/// against this value and reports `incompatibleFormat` itself; the store only mirrors it.
let sessionFormatVersion = 1

// MARK: - Deliberate failures

/// A store that answers one call wrongly and delegates every other to a real `FileStore`.
///
/// Everything the facade's store taxonomy distinguishes has one case here, so item 11 can assert
/// that none is folded into another.
final class FailingStore: PizcoSessionStore {
  enum Fault: Sendable, Equatable {
    /// Report a conflict on the nth compare-and-set (1-based). `revision`/`stateJson` nil means
    /// "whatever the underlying store really holds"; a value means a store that knows more than
    /// this one does, which is what lets the facade report `currentRevision`.
    case conflictOnCas(Int, revision: Int64? = nil, stateJson: String? = nil)
    /// Throw a `StoreFailure` out of `load`.
    case ioOnLoad
    /// Throw a `StoreFailure` out of the nth compare-and-set.
    case ioOnCas(Int)
    /// Report a state written by another format version, without reading anything.
    case incompatibleFormatOnLoad(found: Int, expected: Int)
    /// Store for real, then report a revision the facade never asked for.
    case wrongRevisionOnCas(Int, returns: Int64)
  }

  let inner: FileStore
  private let fault: Fault
  let counters = StoreCounters()

  init(_ inner: FileStore, fault: Fault) {
    self.inner = inner
    self.fault = fault
  }

  func load(_ sessionId: String) async throws -> LoadResult {
    counters.countLoad()
    switch fault {
    case .ioOnLoad:
      throw StoreFailure("the medium is unavailable")
    case .incompatibleFormatOnLoad(let found, let expected):
      return .incompatibleFormat(found: found, expected: expected)
    default:
      return try await inner.load(sessionId)
    }
  }

  func compareAndSet(
    _ sessionId: String,
    expectedRevision: Int64?,
    state: String
  ) async throws -> CasResult {
    let attempt = counters.countCas()
    switch fault {
    case .conflictOnCas(let n, let revision, let stateJson) where n == attempt:
      // A conflict a caller can act on: the revision and the state the store says it holds.
      return .conflict(
        currentRevision: revision ?? inner.storedRevision(sessionId),
        currentStateJson: stateJson ?? inner.storedStateJson(sessionId))
    case .ioOnCas(let n) where n == attempt:
      throw StoreFailure("the medium is unavailable")
    case .wrongRevisionOnCas(let n, let returned) where n == attempt:
      _ = try await inner.compareAndSet(
        sessionId, expectedRevision: expectedRevision, state: state)
      return .stored(newRevision: returned)
    default:
      return try await inner.compareAndSet(
        sessionId, expectedRevision: expectedRevision, state: state)
    }
  }
}

/// A store that holds the compare-and-set carrying a chosen marker open until a gate is signalled.
///
/// Item 8 needs a run's *cancellation* persist to still be in flight when a Swift write handler
/// commits late, so the run's terminal outcome is published after the late completion was counted.
/// Selecting the write by what it contains rather than by its ordinal is what makes that a fact:
/// the cancellation persist is the one that writes `RECOVERY_REQUIRED`, whatever number of writes
/// the run took to get there.
final class GatedStore: PizcoSessionStore {
  private let inner: FileStore
  private let gate: Gate
  /// Hold the compare-and-set whose state text contains this.
  private let marker: String
  /// Time given, after the gate opens, for the late completion to reach the facade's counter.
  private let settle: Duration
  let counters = StoreCounters()

  init(
    _ inner: FileStore,
    holdWritesContaining marker: String,
    gate: Gate,
    settle: Duration = .milliseconds(400)
  ) {
    self.inner = inner
    self.marker = marker
    self.gate = gate
    self.settle = settle
  }

  func load(_ sessionId: String) async throws -> LoadResult {
    counters.countLoad()
    return try await inner.load(sessionId)
  }

  func compareAndSet(
    _ sessionId: String,
    expectedRevision: Int64?,
    state: String
  ) async throws -> CasResult {
    _ = counters.countCas()
    if state.contains(marker) {
      await gate.wait()
      try? await Task.sleep(for: settle)
    }
    return try await inner.compareAndSet(
      sessionId, expectedRevision: expectedRevision, state: state)
  }

  func storedState(_ sessionId: String) -> JSONValue? { inner.storedState(sessionId) }
}
