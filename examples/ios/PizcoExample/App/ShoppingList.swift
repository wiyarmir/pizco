import Foundation

//
//  ShoppingList.swift — the app's own durable domain repository (design §4.1).
//
//  The Android twin is `examples/android/.../domain/ShoppingList.kt`; this is the same contract
//  in Swift, and the two are deliberately field-for-field alike so the death tests of §5 assert
//  the same durable evidence on both platforms.
//

/// One item on the list.
struct Item: Codable, Equatable, Sendable {
  let name: String
  let quantity: Int
}

/// One committed addition.
///
/// `sequence` is 1-based and assigned inside the repository's actor, so the ledger is a total
/// order of the commits this repository performed, across process lifetimes.
///
/// `outputJson` is the tool's own success output, stored verbatim, so a host resolving an
/// uncertain write can answer `RecoveryResolution.succeeded` with the *original* result rather
/// than a placeholder it minted (design §4.1, R-133). It is kept as JSON **text** because that is
/// what both the facade and `Codable` accept without a second model of JSON.
struct LedgerEntry: Codable, Equatable, Sendable {
  let operationKey: String
  let item: Item
  let sequence: Int
  let outputJson: String
}

/// The whole of the repository's state, as one immutable value.
struct ListSnapshot: Equatable, Sendable {
  var items: [Item] = []
  var ledger: [LedgerEntry] = []
}

/// Why a repository operation failed. Nothing is ever reset silently (design §4.1).
enum RepositoryFailure: Error, Equatable, CustomStringConvertible {
  /// Storage exists but does not hold a readable document.
  case corrupt(path: String, reason: String)
  /// The document could not be published. The in-memory state is unchanged when this is raised.
  case writeFailed(String)

  var description: String {
    switch self {
    case .corrupt(let path, let reason): return "\(path) is not a readable shopping list: \(reason)"
    case .writeFailed(let message): return message
    }
  }
}

/// The app's file-backed repository: one JSON document holding the items and the ledger.
///
/// ## The durable contract (design §4.1)
///
/// - Actor isolation is the *only* mechanism protecting the state, and it spans the whole
///   load / apply / write transaction: `commit` contains no `await`, so nothing can interleave
///   between reading the current snapshot and replacing the file.
/// - The domain effect and its ledger entry are **one** document write: a temp file, `fsync`, then
///   a rename over the target.
/// - In-memory state is published **only after** that write succeeds. Ledger absence therefore
///   proves `DidNotHappen` and presence proves the effect, because the two commit atomically here.
/// - Missing storage initialises an empty repository; unreadable storage raises
///   `RepositoryFailure.corrupt`.
///
/// The file I/O is synchronous inside the actor. That is deliberate: an `await` in the middle of
/// the transaction would release the isolation and break the contract above, and the actor is not
/// the main actor, so the work never reaches the UI thread.
actor ShoppingList {

  /// Where the document lives, relative to the directory handed to `open(directory:)`.
  static let documentPath = "shopping/list.json"

  static let formatVersion = 1

  /// The on-disk shape. One document holds both the items and the ledger, by design §4.1.
  private struct Document: Codable {
    var formatVersion: Int
    var items: [Item]
    var ledger: [LedgerEntry]
  }

  private let file: URL
  /// How a written temp file becomes the live document. The app always renames; the
  /// publish-after-write test substitutes a replacement that fails, which is the only way to
  /// observe "the file commit failed, so memory was left alone" without corrupting a filesystem.
  private let replace: @Sendable (URL, URL) throws -> Void
  /// Called with the new snapshot **after** the file commit succeeded, never before. The app's
  /// `SessionModel` mirrors it onto the main actor; a test passes an observer of its own.
  private let observer: @Sendable (ListSnapshot) -> Void

  private var state = ListSnapshot()
  private var opened = false

  init(
    file: URL,
    replace: @escaping @Sendable (URL, URL) throws -> Void = ShoppingList.renameOver,
    observer: @escaping @Sendable (ListSnapshot) -> Void = { _ in }
  ) {
    self.file = file
    self.replace = replace
    self.observer = observer
  }

  /// Opens the repository under `directory`, loading `shopping/list.json` when it exists and
  /// starting empty when it does not.
  static func open(
    directory: URL,
    observer: @escaping @Sendable (ListSnapshot) -> Void = { _ in }
  ) async throws -> ShoppingList {
    let list = ShoppingList(
      file: directory.appendingPathComponent(documentPath), observer: observer)
    try await list.load()
    return list
  }

  var snapshot: ListSnapshot { state }

  var items: [Item] { state.items }

  /// Snapshot of the committed-operation ledger, oldest first.
  var ledger: [LedgerEntry] { state.ledger }

  /// Reads the document, or starts empty when there is none. Called exactly once, before any
  /// commit.
  func load() throws {
    precondition(!opened, "the repository is already open")
    state = try read()
    opened = true
  }

  /// Commits `item` under `operationKey` together with the tool's success output, as one document
  /// write. Throws `RepositoryFailure.writeFailed` if the document could not be published, leaving
  /// the in-memory state exactly as it was.
  @discardableResult
  func commit(item: Item, operationKey: String, outputJson: String) throws -> LedgerEntry {
    precondition(opened, "the repository was never opened; call load() first")
    let entry = LedgerEntry(
      operationKey: operationKey,
      item: item,
      sequence: state.ledger.count + 1,
      outputJson: outputJson
    )
    let next = ListSnapshot(items: state.items + [item], ledger: state.ledger + [entry])
    try publish(next)
    state = next
    observer(next)
    return entry
  }

  /// The newest entry for `operationKey`, which is what a recovery resolves from (R-133).
  func entry(forOperationKey key: String) -> LedgerEntry? {
    state.ledger.last { $0.operationKey == key }
  }

  // MARK: - Internals

  private func read() throws -> ListSnapshot {
    guard FileManager.default.fileExists(atPath: file.path) else { return ListSnapshot() }
    let data: Data
    do {
      data = try Data(contentsOf: file)
    } catch {
      throw RepositoryFailure.corrupt(path: file.path, reason: "\(error)")
    }
    let document: Document
    do {
      document = try JSONDecoder().decode(Document.self, from: data)
    } catch {
      throw RepositoryFailure.corrupt(path: file.path, reason: "\(error)")
    }
    guard document.formatVersion == Self.formatVersion else {
      throw RepositoryFailure.corrupt(
        path: file.path,
        reason: "formatVersion \(document.formatVersion), expected \(Self.formatVersion)")
    }
    return ListSnapshot(items: document.items, ledger: document.ledger)
  }

  /// Temp file, `fsync`, rename over the target. Throws rather than returning a flag.
  private func publish(_ snapshot: ListSnapshot) throws {
    let directory = file.deletingLastPathComponent()
    do {
      try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    } catch {
      throw RepositoryFailure.writeFailed("could not create \(directory.path): \(error)")
    }
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.sortedKeys]
    let bytes: Data
    do {
      bytes = try encoder.encode(
        Document(
          formatVersion: Self.formatVersion, items: snapshot.items, ledger: snapshot.ledger))
    } catch {
      throw RepositoryFailure.writeFailed("could not encode the document: \(error)")
    }
    let temp = directory.appendingPathComponent("\(file.lastPathComponent).tmp")
    do {
      try bytes.write(to: temp)
      // The one durability primitive Foundation exposes here. The rename that follows is atomic
      // on POSIX, so a reader sees either the previous document or this one, never a partial.
      let handle = try FileHandle(forWritingTo: temp)
      try handle.synchronize()
      try handle.close()
    } catch {
      try? FileManager.default.removeItem(at: temp)
      throw RepositoryFailure.writeFailed("could not write \(temp.path): \(error)")
    }
    do {
      try replace(temp, file)
    } catch {
      try? FileManager.default.removeItem(at: temp)
      throw RepositoryFailure.writeFailed(
        "could not publish \(temp.lastPathComponent) over \(file.lastPathComponent): \(error)")
    }
  }

  /// `rename(2)`: atomic for any reader, and the only publish the app itself uses.
  static let renameOver: @Sendable (URL, URL) throws -> Void = { from, to in
    if rename(from.path, to.path) != 0 {
      throw RepositoryFailure.writeFailed("rename failed with errno \(errno)")
    }
  }
}
