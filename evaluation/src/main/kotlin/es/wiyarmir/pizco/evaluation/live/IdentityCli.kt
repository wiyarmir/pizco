package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.evaluation.USAGE
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * `identity --model <gguf>`: what a GGUF file says it is, and its digest, as one key-sorted JSON
 * line. A model is accepted for a run only after this has been read; nothing is loaded.
 *
 * [argv] is everything after the `identity` subcommand. Exit 0 with the identity on stdout, or 2
 * with the reason on stderr for a missing argument, a path that is not a file, or a file that is
 * not a GGUF.
 */
internal fun runIdentity(argv: List<String>): Int {
  if (argv.size != 2 || argv[0] != "--model") return identityUsage("identity needs --model <gguf>")
  val path = Path.of(argv[1])
  if (!Files.isRegularFile(path)) return identityUsage("not a file: $path")

  val metadata =
    try {
      GgufHeader.read(path)
    } catch (e: IllegalArgumentException) {
      return notAGguf(path, e)
    } catch (e: IllegalStateException) {
      return notAGguf(path, e)
    } catch (e: IOException) {
      return notAGguf(path, e)
    }

  val template = metadata.chatTemplate
  println(
    JsonObject(
      sortedMapOf(
        "path" to JsonPrimitive(path.toAbsolutePath().toString()),
        "bytes" to JsonPrimitive(Files.size(path)),
        "sha256" to JsonPrimitive(LlamaLive.sha256Of(path)),
        "architecture" to JsonPrimitive(metadata.architecture),
        "fileType" to JsonPrimitive(metadata.fileType),
        "name" to text(metadata.name),
        "basename" to text(metadata.basename),
        "sizeLabel" to text(metadata.sizeLabel),
        "finetune" to text(metadata.finetune),
        "quantizedBy" to text(metadata.quantizedBy),
        "templateSha256" to text(metadata.chatTemplateSha256),
        "templateContainsImStart" to JsonPrimitive(template?.contains("<|im_start|>") == true),
      )
    )
  )
  return 0
}

private fun text(value: String?) = value?.let(::JsonPrimitive) ?: JsonNull

private fun notAGguf(path: Path, cause: Exception): Int {
  System.err.println("not a GGUF file: $path (${cause.message})")
  return 2
}

private fun identityUsage(message: String): Int {
  System.err.println("$message\n$USAGE")
  return 2
}
