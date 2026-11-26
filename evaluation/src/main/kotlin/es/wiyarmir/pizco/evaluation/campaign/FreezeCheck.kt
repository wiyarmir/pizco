package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.PizcoJson
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlinx.serialization.Serializable

/**
 * The recorded freeze of spec §5.2. A campaign runs only at the frozen commit `A` or at a
 * descendant whose sole difference from `A` is the recording file, with a working tree that is
 * clean except for the campaign's own output directory. The freeze comes from `FREEZE.json` and
 * from nowhere else: no environment variable supplies it.
 */
object FreezeCheck {
  @Serializable
  data class Freeze(val evaluationVersion: String, val frozenCommit: String, val frozenTree: String)

  sealed interface Result {
    data class Ok(val frozenCommit: String, val head: String) : Result

    data class Refused(val reason: String, val files: List<String>) : Result
  }

  fun read(freezeFile: Path): Freeze =
    PizcoJson.decodeFromString(Freeze.serializer(), freezeFile.readText())

  /**
   * [git] receives every argument after `git`, with `-C <repoRoot>` first. The freeze file is
   * excluded from the diff (it is the one file `B` adds) and, while it is still untracked at `A`
   * itself, from the cleanliness check; [outDir] is excluded from the cleanliness check only, and
   * only once it is shown to hold no frozen input: it must lie below the repository root (or
   * outside the repository) and contain no tracked file.
   */
  fun verify(
    repoRoot: Path,
    freezeFile: Path,
    outDir: Path,
    git: (List<String>) -> String = ::runGit,
  ): Result {
    if (!Files.isRegularFile(freezeFile)) {
      return Result.Refused("no FREEZE.json at $freezeFile", listOf(freezeFile.toString()))
    }
    val freeze =
      try {
        read(freezeFile)
      } catch (e: IllegalArgumentException) {
        return Result.Refused("unreadable $freezeFile: ${e.message}", listOf(freezeFile.toString()))
      }
    val freezeRelative = relative(repoRoot, freezeFile)
    val outRelative = relative(repoRoot, outDir)
    if (repoRoot.toAbsolutePath().normalize().startsWith(outDir.toAbsolutePath().normalize())) {
      return Result.Refused(
        "out directory is the repository or above it: excluding it would hide every frozen input",
        listOf(outDir.toString()),
      )
    }
    fun run(vararg args: String): String = git(listOf("-C", repoRoot.toString()) + args)

    return try {
      if (outRelative != null) {
        // The index and the HEAD tree both: a removal staged with `git rm --cached` empties the
        // index listing while the frozen files are still in HEAD.
        val tracked =
          (lines(run("ls-files", "--", ":(literal)$outRelative")) +
              lines(run("ls-tree", "-r", "--name-only", "HEAD", "--", ":(literal)$outRelative")))
            .distinct()
            .sorted()
        if (tracked.isNotEmpty()) {
          return Result.Refused("out directory overlaps tracked files", tracked)
        }
      }
      val head = run("rev-parse", "HEAD").trim()
      val changed =
        lines(
          run(
            "diff",
            "--name-only",
            freeze.frozenCommit,
            "HEAD",
            "--",
            ".",
            *listOfNotNull(freezeRelative?.let { ":(exclude,literal)$it" }).toTypedArray(),
          )
        )
      if (changed.isNotEmpty()) {
        return Result.Refused(
          "HEAD $head differs from the frozen commit ${freeze.frozenCommit} outside the freeze record",
          changed,
        )
      }
      val dirty =
        lines(
            run(
              "status",
              "--porcelain",
              "--untracked-files=all",
              "--",
              ".",
              *listOfNotNull(outRelative?.let { ":(exclude,literal)$it" }).toTypedArray(),
            )
          )
          .filterNot { freezeRelative != null && it == "?? $freezeRelative" }
          .map { it.substring(3) }
      if (dirty.isNotEmpty()) {
        Result.Refused("the working tree is not clean outside the campaign directory", dirty)
      } else Result.Ok(freeze.frozenCommit, head)
    } catch (e: IllegalStateException) {
      Result.Refused("git could not verify the freeze: ${e.message}", emptyList())
    }
  }

  /**
   * [path] relative to [root], with `/` separators, or null when it lies outside the repository.
   */
  private fun relative(root: Path, path: Path): String? {
    val absoluteRoot = root.toAbsolutePath().normalize()
    val absolute = path.toAbsolutePath().normalize()
    if (!absolute.startsWith(absoluteRoot)) return null
    return absoluteRoot.relativize(absolute).joinToString("/")
  }

  private fun lines(output: String): List<String> = output.lines().filter { it.isNotBlank() }
}

/** Runs `git` with [args] and returns its standard output; a non-zero exit throws with stderr. */
internal fun runGit(args: List<String>): String {
  val process = ProcessBuilder(listOf("git") + args).start()
  val stdout = process.inputStream.bufferedReader().readText()
  val stderr = process.errorStream.bufferedReader().readText()
  val code = process.waitFor()
  check(code == 0) { "git ${args.joinToString(" ")} exited $code: ${stderr.trim()}" }
  return stdout
}
