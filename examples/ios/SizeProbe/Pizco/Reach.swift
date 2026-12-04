import Foundation
import PizcoLlama
import PizcoSwift

/// What a host reaches (P-15): a `Session` opened and run once over the HTTP adapter, and over a
/// `LlamaAdapter` from a loaded `LlamaEngine`. Each runs only when its launch arguments are
/// present, which the compiler cannot know, so the linker keeps both paths as a host's build
/// would. No weights are bundled: the model is a path on the device.
func reach() async {
  let arguments = UserDefaults.standard
  if let baseUrl = arguments.string(forKey: "pizco.baseUrl"),
    let model = arguments.string(forKey: "pizco.model"),
    let adapter = try? ModelAdapter.http(baseUrl: baseUrl, model: model)
  {
    await send(adapter)
    adapter.close()
  }
  if let modelPath = arguments.string(forKey: "pizco.modelPath"),
    let engine = try? await LlamaEngine.load(LlamaConfig(modelPath: modelPath))
  {
    let llama = await engine.adapter(constrained: true)
    await send(llama.modelAdapter())
    try? await engine.close()
  }
}

private func send(_ adapter: ModelAdapter) async {
  guard
    let session = try? Session(
      id: "size-probe", config: SessionConfig(instructions: "Answer."), adapter: adapter)
  else { return }
  _ = await session.open()
  _ = await session.run("Hello.", sink: { _ in })
  _ = await session.close()
}
