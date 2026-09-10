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
 * Receives [ResponseMetadata] exactly once for a response that completes successfully.
 *
 * `system_fingerprint` is backend identity, not confirmation that requested sampling parameters
 * were applied. Never invoked for a response that ends in failure — an HTTP error, a stream
 * failure, a timeout, or a transport error — since a failed response never confirms which backend,
 * if any, produced it.
 */
public fun interface ResponseMetadataSink {
  public fun onMetadata(metadata: ResponseMetadata)
}
