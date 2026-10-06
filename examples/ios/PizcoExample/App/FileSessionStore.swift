import Foundation
import PizcoSwift

//
//  FileSessionStore.swift — the app's own durable `PizcoSessionStore` (design §4.3).
//
//  The Swift package's `FileStore` stays a **test helper** and no store product is published, so
//  the app carries its own, exactly as the Android example does.
//

/// One session's file: the revision, and the opaque state text the facade gave us.
private struct StoredRow: Codable {
  let revision: Int64
  let state: String
}

/// A `PizcoSessionStore` over one directory, one file per session id.
///
/// The protocol's obligation (R-90) is that compare and write are **one atomic step**. Actor
/// isolation is what provides it here, and it holds because `compareAndSet` contains no `await`:
/// an actor releases its isolation at a suspension point, so a store that suspended between
/// reading the current revision and replacing the file would not honour the contract however many
/// locks it took. The write itself goes to a temp file in the same directory and is moved onto the
/// target with `rename(2)`, so a reader never sees a half-written state.
actor FileSessionStore: PizcoSessionStore {

  private let directory: URL

  init(directory: URL) {
    self.directory = directory.appendingPathComponent("sessions", isDirectory: true)
    try? FileManager.default.createDirectory(
      at: self.directory, withIntermediateDirectories: true)
  }

  func load(_ sessionId: String) async throws -> LoadResult {
    guard let row = try readRow(sessionId) else { return .missing }
    return .found(revision: row.revision, stateJson: row.state)
  }

  func compareAndSet(
    _ sessionId: String,
    expectedRevision: Int64?,
    state: String
  ) async throws -> CasResult {
    let current = try readRow(sessionId)
    guard current?.revision == expectedRevision else {
      return .conflict(currentRevision: current?.revision, currentStateJson: current?.state)
    }
    let next = (expectedRevision ?? 0) + 1
    let data: Data
    do {
      data = try JSONEncoder().encode(StoredRow(revision: next, state: state))
    } catch {
      throw StoreFailure("could not encode the session row: \(error)")
    }
    try atomicallyReplace(url(sessionId), with: data)
    return .stored(newRevision: next)
  }

  /// The raw document, for a test that asserts on what core actually persisted.
  nonisolated func url(_ sessionId: String) -> URL {
    directory.appendingPathComponent("\(sessionId).json")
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
