package es.wiyarmir.pizco.model.llama

/**
 * The pinned values of R-150 that are identities rather than knobs.
 *
 * `LlamaConfig` and `LlamaSampling` already carry the pinned *settings* as their defaults. What is
 * left are the strings that name what answered — the engine build, the template family and the hash
 * of the template text, and the backend an Apple host offloads to — which a caller records next to
 * a result rather than passes to the engine. They live here so a recorder (the evaluation harness's
 * serving configuration, among others) never transcribes a literal out of `pinned.properties`;
 * `PinnedDefaultsTest` fails if the two drift apart.
 */
public object LlamaPinned {

  /** The llama.cpp release the shim builds. */
  public const val ENGINE_BUILD: String = "b10978"

  /** The family `llama_chat_apply_template` detects for the pinned GGUF, and therefore renders. */
  public const val TEMPLATE_FAMILY: String = "chatml"

  /** SHA-256 of the Jinja template text embedded in the pinned GGUF: a model swap is detectable. */
  public const val TEMPLATE_SHA256: String =
    "8428c815ac94d82064e35ff1e841dcbe260e7e53a8d0bd3b94afa2eefa9bccab"

  /** What an Apple host offloads to when `LlamaConfig.gpuLayers` is non-zero. */
  public const val BACKEND_APPLE: String = "metal"

  /** What Android runs on, and what any host with `gpuLayers = 0` runs on. */
  public const val BACKEND_CPU: String = "cpu"
}
