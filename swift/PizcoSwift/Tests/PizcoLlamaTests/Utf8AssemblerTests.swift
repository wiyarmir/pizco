import Testing

@testable import PizcoLlama

/// R-157's Swift half: `pl_gen_step` hands back raw piece bytes that do split a character across
/// two tokens, and `LlamaExtractor` takes a `String`. These are the Kotlin `Utf8AssemblerTest`'s
/// cases, so the two bindings are held to one rule.
@Suite("UTF-8 reassembly")
struct Utf8AssemblerTests {

  @Test("a character split across two pieces is withheld until it is complete")
  func splitCharacter() {
    var assembler = Utf8Assembler()
    let euro: [UInt8] = [0xE2, 0x82, 0xAC]  // €
    #expect(assembler.feed(euro[0..<2]) == "")
    #expect(assembler.feed(euro[2..<3]) == "€")
    #expect(assembler.finish() == "")
  }

  @Test("complete pieces pass straight through")
  func completePieces() {
    var assembler = Utf8Assembler()
    #expect(assembler.feed(Array("Added ".utf8)[...]) == "Added ")
    #expect(assembler.feed(Array("two apples.".utf8)[...]) == "two apples.")
    #expect(assembler.finish() == "")
  }

  @Test("a four-byte character split three ways arrives once, whole")
  func fourByteCharacter() {
    var assembler = Utf8Assembler()
    let confused: [UInt8] = [0xF0, 0x9F, 0x98, 0x95]  // 😕
    #expect(assembler.feed(confused[0..<1]) == "")
    #expect(assembler.feed(confused[1..<3]) == "")
    #expect(assembler.feed(confused[3..<4]) == "😕")
  }

  @Test("a sequence left incomplete at the end of generation is decoded, not dropped")
  func incompleteAtTheEnd() {
    var assembler = Utf8Assembler()
    #expect(assembler.feed([0x61, 0xE2, 0x82][...]) == "a")
    // The terminal decode must see every byte the model produced, replacement characters included.
    #expect(assembler.finish() == String(decoding: [0xE2, 0x82] as [UInt8], as: UTF8.self))
    #expect(assembler.finish() == "")
  }
}
