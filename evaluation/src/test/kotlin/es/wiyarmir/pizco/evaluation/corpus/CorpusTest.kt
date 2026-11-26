package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.evaluation.ScenarioFiles
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * `evaluation/corpus-v1/` against its own record (M4.3 spec §1): the frozen allocation and every
 * per-task rule over the 100 authored tasks.
 */
class CorpusTest : CorpusContract(Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1")) {

  @Test
  fun noRequestSharesASentenceFrameWithADevelopmentTask() {
    val development =
      ScenarioFiles.loadAll(Paths.get(System.getProperty("tasks.dir") ?: "tasks"))
        .flatMap { requests(it) }
        .map { Overlap.frame(it) }
        .toSet()
    for (task in tasks) {
      for (request in requests(task)) {
        assertTrue(
          Overlap.frame(request) !in development,
          "${task.id}: '$request' reuses a development frame",
        )
      }
    }
  }
}
