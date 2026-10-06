package es.wiyarmir.pizco.model.llama

/** The AAR carries `libpizco_llama_jni.so` for arm64-v8a; the platform loader finds it. */
internal actual fun loadPizcoLlamaLibrary() {
  System.loadLibrary("pizco_llama_jni")
}
