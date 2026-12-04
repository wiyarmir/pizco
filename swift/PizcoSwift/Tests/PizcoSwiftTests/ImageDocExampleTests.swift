import CryptoKit
import Foundation
import PizcoScripted
import PizcoSwift
import XCTest

/// Compiles and runs the "Images from Swift" example in README.md. Keep the two in sync when the
/// example changes.
final class ImageDocExampleTests: XCTestCase {

  func testSendingAnImage() async throws {
    // The image your app holds, and its reference: the compressed file's size and SHA-256.
    let photo = Data((0..<16).map { UInt8($0) })
    let ref = ImageRef(
      id: "photo-1", mediaType: "image/png", byteCount: Int64(photo.count),
      sha256: SHA256.hash(data: photo).map { String(format: "%02x", $0) }.joined())

    // The adapter declares the image input its model accepts.
    let scripted = ScriptedAdapter([.respond(text: "A photo.")])
    let adapter = ModelAdapter.host(
      scripted, identity: "scripted",
      imageInput: ImageInput(
        mediaTypes: ["image/png"], maxImagesPerRequest: 1, maxBytesPerImage: 5_242_880,
        maxBytesPerRequest: 5_242_880))

    let session = try Session(
      config: SessionConfig(instructions: "Describe images."),
      adapter: adapter,
      imageSource: MemoryImageSource(images: ["photo-1": photo]))

    let outcome = await session.run(
      parts: [.text("What is in this photo?"), .image(ref)], sink: { _ in })

    XCTAssertEqual(outcome.result, .completed(text: "A photo."))
    let requests = await scripted.recorder.requests
    XCTAssertEqual(requests.count, 1)
    XCTAssertEqual(requests.first?.images.first?.data, photo)
  }
}

/// Serves images from memory, in reads of at most `maxBytes`.
struct MemoryImageSource: ImageSource {
  let images: [String: Data]

  func open(id: String) async throws -> (any ImageReader)? {
    guard let data = images[id] else { return nil }
    return MemoryImageReader(data: data)
  }
}

actor MemoryImageReader: ImageReader {
  private let data: Data
  private var position = 0

  init(data: Data) { self.data = data }

  func read(maxBytes: Int) async throws -> Data? {
    guard position < data.count else { return nil }
    let end = min(data.count, position + maxBytes)
    defer { position = end }
    return data.subdata(in: position..<end)
  }

  func close() async {}
}
