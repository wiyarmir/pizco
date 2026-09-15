import Foundation

/// Reassembles the shim's token pieces into whole code points (R-157).
///
/// `llama_token_to_piece` returns raw bytes and does split a multi-byte character across two
/// tokens. `LlamaExtractor` takes a `String`, so a binding that decoded each piece on its own would
/// stream replacement characters into the user's reply and corrupt the accumulated output. This
/// holds an incomplete trailing sequence back until its continuation bytes arrive.
///
/// One instance per generation; the decode loop is its only caller. Ported from the Kotlin
/// `Utf8Assembler`, byte rule for byte rule.
struct Utf8Assembler {
  private var pending: [UInt8] = []

  /// The text `chunk` completed; "" when it completed nothing.
  mutating func feed(_ chunk: ArraySlice<UInt8>) -> String {
    var all = pending
    all.append(contentsOf: chunk)
    let cut = Utf8Assembler.completeEnd(all)
    pending = cut == all.count ? [] : Array(all[cut...])
    return cut == 0 ? "" : String(decoding: all[..<cut], as: UTF8.self)
  }

  /// Whatever is still held back. A sequence left incomplete when generation ends is malformed
  /// output, not text withheld in error, so it is decoded (as replacement characters) rather than
  /// dropped: the terminal decode must see every byte the model produced.
  mutating func finish() -> String {
    let left = pending
    pending = []
    return left.isEmpty ? "" : String(decoding: left, as: UTF8.self)
  }

  /// The end of the longest prefix of `bytes` that contains no truncated sequence.
  private static func completeEnd(_ bytes: [UInt8]) -> Int {
    var index = bytes.count
    var back = 0
    while index > 0 && back < 4 {
      index -= 1
      back += 1
      let byte = bytes[index]
      if byte & 0xC0 == 0x80 { continue }  // continuation byte: keep looking for its lead
      let needed: Int
      switch byte {
      case let b where b & 0x80 == 0x00: needed = 1
      case let b where b & 0xE0 == 0xC0: needed = 2
      case let b where b & 0xF0 == 0xE0: needed = 3
      case let b where b & 0xF8 == 0xF0: needed = 4
      // Not a lead byte at all: malformed, and waiting cannot repair it.
      default: needed = 1
      }
      return back >= needed ? bytes.count : index
    }
    // Four bytes without a lead: malformed too; hand it all to the decoder.
    return bytes.count
  }
}
