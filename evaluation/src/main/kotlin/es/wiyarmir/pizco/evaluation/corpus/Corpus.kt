package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import es.wiyarmir.pizco.evaluation.live.Stratum
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.evaluation.live.stratum
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name

/**
 * Reads `evaluation/corpus-v1/`. Only `<nn>-<slug>.json` files are tasks: the freeze record and the
 * Markdown records beside them are never decoded as scenarios. [graded] is [ScenarioFiles.load]'s:
 * false reads an ungraded set such as the smoke set.
 */
object CorpusFiles {
  val TASK_FILE: Regex = Regex("""\d{2,3}-[a-z0-9-]+\.json""")

  fun loadAll(dir: Path, graded: Boolean = true): List<Scenario> {
    val files =
      Files.list(dir).use { stream ->
        stream.filter { TASK_FILE.matches(it.name) }.sorted(compareBy { it.name }).toList()
      }
    val filesById = mutableMapOf<String, Path>()
    return files.map { file ->
      val scenario = ScenarioFiles.load(file, graded)
      val previous = filesById.put(scenario.id, file)
      check(previous == null) { "duplicate scenario id '${scenario.id}' in $previous and $file" }
      scenario
    }
  }
}

/** The frozen allocation and clarification limits recorded in `corpus-v1/CORPUS.md`. */
object CorpusAllocation {
  const val CORPUS_SIZE: Int = 100

  /** The `| stratum | category | n |` table: tasks per category. */
  fun parse(markdown: String): Map<TaskCategory, Int> =
    perCategory(markdown, listOf("stratum", "category", "n")) { (stratum, category, n) ->
      val parsed = TaskCategory.valueOf(category)
      require(parsed.stratum == Stratum.valueOf(stratum)) {
        "$category belongs to ${parsed.stratum}, not $stratum"
      }
      parsed to n.toInt()
    }

  /** The "Clarification" `| category | maxInteractions |` table. */
  fun maxInteractions(markdown: String): Map<TaskCategory, Int> =
    perCategory(markdown, listOf("category", "maxInteractions")) { (category, limit) ->
      TaskCategory.valueOf(category) to limit.toInt()
    }

  private fun perCategory(
    markdown: String,
    header: List<String>,
    row: (List<String>) -> Pair<TaskCategory, Int>,
  ): Map<TaskCategory, Int> {
    val result = linkedMapOf<TaskCategory, Int>()
    for ((category, value) in markdownTable(markdown, header).map(row)) {
      require(result.put(category, value) == null) { "$category is listed twice under $header" }
    }
    return result
  }
}

/**
 * The rows of the Markdown table in [markdown] whose header row is [header] (compared
 * case-insensitively), as trimmed cells with backticks removed. Exactly one such table must exist.
 * As in GFM, cells split on unescaped pipes only, and `\|` reads as `|` in cell text.
 */
internal fun markdownTable(markdown: String, header: List<String>): List<List<String>> {
  fun cells(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split(UNESCAPED_PIPE).map {
      it.replace("\\|", "|").trim().removeSurrounding("`")
    }
  val lines = markdown.lines()
  val starts =
    lines.indices.filter { i ->
      lines[i].trimStart().startsWith("|") &&
        cells(lines[i]).map { it.lowercase() } == header.map { it.lowercase() }
    }
  require(starts.size == 1) { "expected one table headed $header, found ${starts.size}" }
  return lines
    .drop(starts.single() + 2)
    .takeWhile { it.trimStart().startsWith("|") }
    .map { line ->
      cells(line).also { require(it.size == header.size) { "malformed row under $header: $line" } }
    }
}

private val UNESCAPED_PIPE = Regex("""(?<!\\)\|""")
