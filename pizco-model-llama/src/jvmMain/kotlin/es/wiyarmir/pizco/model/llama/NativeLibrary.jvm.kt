package es.wiyarmir.pizco.model.llama

import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The jvm artefact carries the JNI library as a resource, because a jar has no `java.library.path`
 * of its own. It is extracted once per process into a temporary file and loaded from there.
 *
 * Only macOS arm64 is published: it exists to run the desktop evaluation and this module's own
 * model-gated tests on the maintainer's machine, not as a portable distribution.
 */
internal actual fun loadPizcoLlamaLibrary() {
  val resource = "/native/macos-arm64/libpizco_llama_jni.dylib"
  val stream =
    checkNotNull(LlamaConfig::class.java.getResourceAsStream(resource)) {
      "$resource is missing from the classpath: run :pizco-model-llama:buildNativeMacos"
    }
  val extracted = Files.createTempFile("pizco_llama_jni", ".dylib")
  stream.use { Files.copy(it, extracted, StandardCopyOption.REPLACE_EXISTING) }
  extracted.toFile().deleteOnExit()
  System.load(extracted.toAbsolutePath().toString())
}
