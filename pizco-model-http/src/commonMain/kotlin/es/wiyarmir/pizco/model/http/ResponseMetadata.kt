package es.wiyarmir.pizco.model.http

/**
 * Server-reported identity of the backend that served one response.
 *
 * `system_fingerprint` identifies the backend configuration (model weights, runtime) that produced
 * the response; it is not confirmation that sampling parameters such as [OpenAiChatConfig.seed] or
 * [OpenAiChatConfig.temperature] were honoured.
 *
 * @property systemFingerprint the chunk's `system_fingerprint`, or null when no chunk carried one.
 * @property model the chunk's `model`, or null when no chunk carried one.
 */
public data class ResponseMetadata(val systemFingerprint: String?, val model: String?)

/**
 * Receives [ResponseMetadata] once per response.
 *
 * `system_fingerprint` is backend identity, not confirmation that requested sampling parameters
 * were applied.
 */
public fun interface ResponseMetadataSink {
  public fun onMetadata(metadata: ResponseMetadata)
}
