import CryptoKit
import Darwin
import Foundation
import XCTest

@testable import PizcoLlama

// XCTest runs before the Swift Testing engine suite, so model loads cannot skew the footprint.
final class ModelDigestTests: XCTestCase {
  func testChunkedDigestMatchesAndDoesNotRetainTheFile() throws {
    let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: url) }
    let chunk = Data(repeating: 0x61, count: 1 << 20)
    _ = FileManager.default.createFile(atPath: url.path, contents: nil)
    let file = try FileHandle(forWritingTo: url)
    var expected = SHA256()
    for _ in 0..<128 {
      try file.write(contentsOf: chunk)
      expected.update(data: chunk)
    }
    let tail = Data("tail".utf8)
    try file.write(contentsOf: tail)
    try file.close()
    expected.update(data: tail)
    let digest = expected.finalize().map { String(format: "%02x", $0) }.joined()
    try autoreleasepool {
      let before = footprint()
      let actual = try LlamaEngine.digestOf(url.path)
      XCTAssertEqual(actual, digest)
      let growth = footprint() - before
      // Without per-read pools these 128 MiB of buffers live until the outer pool drains.
      XCTAssertLessThan(growth, 32 * 1024 * 1024, "hash retained \(growth) bytes")
    }
  }

  func testEmptyFileHasTheStandardDigest() throws {
    let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: url) }
    try Data().write(to: url)
    XCTAssertEqual(
      try LlamaEngine.digestOf(url.path),
      "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
  }

  private func footprint() -> Int64 {
    var info = task_vm_info_data_t()
    var count = mach_msg_type_number_t(
      MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<integer_t>.size)
    let result = withUnsafeMutablePointer(to: &info) { pointer in
      pointer.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
        task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count)
      }
    }
    XCTAssertEqual(result, KERN_SUCCESS)
    return Int64(info.phys_footprint)
  }
}
