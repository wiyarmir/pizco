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
    /** [frozenCommit] is null for [cleanExceptOut], which reads no freeze. */
    data class Ok(val frozenCommit: String?, val head: String) : Result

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
    outAboveRoot(repoRoot, outDir, "frozen")?.let {
      return it
    }
    fun run(vararg args: String): String = git(listOf("-C", repoRoot.toString()) + args)

    return try {
      trackedInOut({ run(*it) }, outRelative)?.let {
        return it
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
        dirtyOutside({ run(*it) }, outRelative) {
          freezeRelative != null && it == "?? $freezeRelative"
        }
      if (dirty.isNotEmpty()) {
        Result.Refused(NOT_CLEAN, dirty)
      } else Result.Ok(freeze.frozenCommit, head)
    } catch (e: IllegalStateException) {
      Result.Refused("git could not verify the freeze: ${e.message}", emptyList())
    }
  }

  /**
   * The tree check of an unfrozen run that must start clean (the exploratory replay, M4.4 §4): the
   * working tree is clean except [outDir], which must lie below the repository root (or outside the
   * repository) and contain no tracked file, exactly as [verify] requires. No freeze is read;
   * [Result.Ok.head] is HEAD.
   */
  fun cleanExceptOut(
    repoRoot: Path,
    outDir: Path,
    git: (List<String>) -> String = ::runGit,
  ): Result {
    outAboveRoot(repoRoot, outDir, "tracked")?.let {
      return it
    }
    val outRelative = relative(repoRoot, outDir)
    fun run(vararg args: String): String = git(listOf("-C", repoRoot.toString()) + args)

    return try {
      trackedInOut({ run(*it) }, outRelative)?.let {
        return it
      }
      val head = run("rev-parse", "HEAD").trim()
      val dirty = dirtyOutside({ run(*it) }, outRelative) { false }
      if (dirty.isNotEmpty()) Result.Refused(NOT_CLEAN, dirty) else Result.Ok(null, head)
    } catch (e: IllegalStateException) {
      Result.Refused("git could not verify the working tree: ${e.message}", emptyList())
    }
  }

  private const val NOT_CLEAN = "the working tree is not clean outside the campaign directory"

  /** [inputs] names what an excluded [outDir] would hide: `frozen` or `tracked` inputs. */
  private fun outAboveRoot(repoRoot: Path, outDir: Path, inputs: String): Result.Refused? =
    if (repoRoot.toAbsolutePath().normalize().startsWith(outDir.toAbsolutePath().normalize())) {
      Result.Refused(
        "out directory is the repository or above it: excluding it would hide every $inputs input",
        listOf(outDir.toString()),
      )
    } else null

  /**
   * The index and the HEAD tree both: a removal staged with `git rm --cached` empties the index
   * listing while the files are still in HEAD.
   */
  private fun trackedInOut(
    run: (Array<out String>) -> String,
    outRelative: String?,
  ): Result.Refused? {
    if (outRelative == null) return null
    val tracked =
      (lines(run(arrayOf("ls-files", "--", ":(literal)$outRelative"))) +
          lines(
            run(arrayOf("ls-tree", "-r", "--name-only", "HEAD", "--", ":(literal)$outRelative"))
          ))
        .distinct()
        .sorted()
    return if (tracked.isEmpty()) null
    else Result.Refused("out directory overlaps tracked files", tracked)
  }

  /** Every changed or untracked path outside [outRelative], less the porcelain lines [allowed]. */
  private fun dirtyOutside(
    run: (Array<out String>) -> String,
    outRelative: String?,
    allowed: (String) -> Boolean,
  ): List<String> =
    lines(
        run(
          arrayOf(
            "status",
            "--porcelain",
            "--untracked-files=all",
            "--",
            ".",
            *listOfNotNull(outRelative?.let { ":(exclude,literal)$it" }).toTypedArray(),
          )
        )
      )
      .filterNot(allowed)
      .map { it.substring(3) }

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
