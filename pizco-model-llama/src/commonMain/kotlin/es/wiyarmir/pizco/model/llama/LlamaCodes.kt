package es.wiyarmir.pizco.model.llama

/**
 * The stable strings the three hosts share: the reasons this module attaches to a rejected model
 * output, and the `ModelFailure` codes the engine bindings (JNI, Swift) report for engine failures.
 *
 * A decode reason is repairable through core's budgeted repair loop; a failure code is terminal.
 * Keeping both here means the JVM adapter, the Apple bridge and the evaluation grader name the same
 * thing with the same string.
 */
public object LlamaCodes {

  // Decode reasons: the output was produced but is not exactly one valid envelope.

  /** The output does not begin with a JSON object (leading prose, a code fence, nothing at all). */
  public const val NO_LEADING_OBJECT: String = "no leading object"

  /** The object did not parse as JSON. */
  public const val MALFORMED_JSON: String = "malformed json"

  /** A complete object was followed by something other than whitespace. */
  public const val TRAILING_TEXT: String = "trailing text"

  /** `action` was absent or not a string. */
  public const val MISSING_ACTION: String = "missing action"

  /** `action` named something other than respond, call or ask_user. */
  public const val UNKNOWN_ACTION: String = "unknown action"

  /** A `call` named a tool outside the request's tool list. */
  public const val UNKNOWN_TOOL: String = "unknown tool"

  /** A required envelope member was absent or had the wrong type. */
  public const val MALFORMED_ENVELOPE: String = "malformed envelope"

  /** Generation stopped on the output-token limit before the envelope was complete. */
  public const val INCOMPLETE_ENVELOPE: String = "incomplete envelope"

  // Engine failure codes, reported by the bindings as ModelFailure.code.

  /** A generation is already admitted; this engine serves one at a time. */
  public const val BUSY: String = "llama_busy"

  /** The rendered prompt does not fit in `n_ctx - maxOutputTokens`. */
  public const val CONTEXT_OVERFLOW: String = "llama_context_overflow"

  /** The run's remaining wall time elapsed during generation. */
  public const val DEADLINE: String = "llama_deadline"

  /** The engine reported a native error. */
  public const val NATIVE_ERROR: String = "llama_native_error"
}
