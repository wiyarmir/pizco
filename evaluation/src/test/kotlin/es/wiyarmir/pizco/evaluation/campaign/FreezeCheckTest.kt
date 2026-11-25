package es.wiyarmir.pizco.evaluation.campaign

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import org.junit.jupiter.api.io.TempDir

/**
 * The recorded-freeze verification of spec §5.2 against a real repository the test builds: a
 * freezing commit `A`, optionally its recording child `B`, and whatever the working tree holds.
 */
class FreezeCheckTest {
  @TempDir lateinit var repo: Path

  private val freezeFile
    get() = repo.resolve("evaluation/corpus-v1/FREEZE.json")

  private val outDir
    get() = repo.resolve("evaluation/reports/campaign")

  private fun git(vararg args: String): String =
    runGit(
      listOf(
        "-C",
        repo.toString(),
        "-c",
        "user.name=test",
        "-c",
        "user.email=test@example.invalid",
        "-c",
        "commit.gpgsign=false",
      ) + args
    )

  private fun write(relative: String, text: String) {
    val file = repo.resolve(relative)
    Files.createDirectories(file.parent)
    file.writeText(text)
  }

  private fun commitAll(message: String): String {
    git("add", "-A")
    git("commit", "-q", "-m", message)
    return git("rev-parse", "HEAD").trim()
  }

  private lateinit var frozen: String

  private fun writeFreeze(commit: String = frozen) {
    val tree = git("rev-parse", "$commit^{tree}").trim()
    write(
      "evaluation/corpus-v1/FREEZE.json",
      """{"evaluationVersion":"eval-1","frozenCommit":"$commit","frozenTree":"$tree"}""",
    )
  }

  private fun verify() = FreezeCheck.verify(repo, freezeFile, outDir)

  @BeforeTest
  fun freezingCommit() {
    git("init", "-q")
    write("evaluation/src/Runner.kt", "fun main() {}\n")
    write("evaluation/corpus-v1/001-task.json", "{}\n")
    frozen = commitAll("A: the freezing commit")
  }

  @Test
  fun theFrozenCommitItselfIsAccepted() {
    writeFreeze()

    val result = assertIs<FreezeCheck.Result.Ok>(verify())

    assertEquals(frozen, result.frozenCommit)
    assertEquals(frozen, result.head)
  }

  @Test
  fun aRecordingOnlyChildIsAccepted() {
    writeFreeze()
    val recording = commitAll("B: record the freeze")

    val result = assertIs<FreezeCheck.Result.Ok>(verify())

    assertEquals(frozen, result.frozenCommit)
    assertEquals(recording, result.head)
  }

  @Test
  fun aChildThatChangesASourceFileIsRefusedWithThatFile() {
    writeFreeze()
    write("evaluation/src/Runner.kt", "fun main() { println() }\n")
    commitAll("B: record the freeze and change the runner")

    val refused = assertIs<FreezeCheck.Result.Refused>(verify())

    assertEquals(listOf("evaluation/src/Runner.kt"), refused.files)
    assertContains(refused.reason, frozen)
  }

  @Test
  fun anUntrackedSourceFileIsRefused() {
    writeFreeze()
    commitAll("B: record the freeze")
    write("evaluation/src/Extra.kt", "val x = 1\n")

    val refused = assertIs<FreezeCheck.Result.Refused>(verify())

    assertEquals(listOf("evaluation/src/Extra.kt"), refused.files)
  }

  @Test
  fun anUntrackedOutDirectoryIsIgnored() {
    writeFreeze()
    commitAll("B: record the freeze")
    write("evaluation/reports/campaign/campaign.json", "{}\n")
    write("evaluation/reports/campaign/attempts/a/r1/x.json", "{}\n")

    assertIs<FreezeCheck.Result.Ok>(verify())
  }

  @Test
  fun anOutDirectoryContainingTrackedFilesIsRefused() {
    writeFreeze()
    commitAll("B: record the freeze")
    // The harness source is modified, and the chosen output directory would hide it.
    write("evaluation/src/Runner.kt", "fun main() { println() }\n")

    val refused =
      assertIs<FreezeCheck.Result.Refused>(
        FreezeCheck.verify(repo, freezeFile, repo.resolve("evaluation"))
      )

    assertEquals("out directory overlaps tracked files", refused.reason)
    assertEquals(
      listOf(
        "evaluation/corpus-v1/001-task.json",
        "evaluation/corpus-v1/FREEZE.json",
        "evaluation/src/Runner.kt",
      ),
      refused.files,
    )
  }

  @Test
  fun aStagedRemovalUnderTheOutDirectoryIsStillRefused() {
    write("out/kept.txt", "frozen\n")
    frozen = commitAll("A: the freezing commit, with a file under out/")
    writeFreeze()
    commitAll("B: record the freeze")
    git("rm", "-q", "--cached", "-r", "out")
    write("out/kept.txt", "modified\n")

    val refused =
      assertIs<FreezeCheck.Result.Refused>(
        FreezeCheck.verify(repo, freezeFile, repo.resolve("out"))
      )

    assertEquals("out directory overlaps tracked files", refused.reason)
    assertEquals(listOf("out/kept.txt"), refused.files)
  }

  @Test
  fun anOutDirectoryNameIsMatchedLiterallyNotAsAGlob() {
    writeFreeze()
    commitAll("B: record the freeze")
    // `eval*` as a glob would match the tracked `evaluation/`; as a literal name it holds nothing.
    write("eval*/campaign.json", "{}\n")

    assertIs<FreezeCheck.Result.Ok>(FreezeCheck.verify(repo, freezeFile, repo.resolve("eval*")))
  }

  @Test
  fun anOutDirectoryAboveTheRepoIsRefused() {
    writeFreeze()
    commitAll("B: record the freeze")

    for (out in listOf(repo, repo.parent)) {
      val refused = assertIs<FreezeCheck.Result.Refused>(FreezeCheck.verify(repo, freezeFile, out))
      assertContains(refused.reason, "repository")
      assertEquals(listOf(out.toString()), refused.files)
    }
  }

  @Test
  fun aMissingFreezeFileIsRefused() {
    val refused = assertIs<FreezeCheck.Result.Refused>(verify())

    assertEquals(listOf(freezeFile.toString()), refused.files)
    assertContains(refused.reason, "FREEZE.json")
  }
}
