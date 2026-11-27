package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.evaluation.RequestConstraints
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty

/**
 * Writes `evaluation/corpus-v2/OVERLAP.md`, the outcome-free reference of the prior task sets (M4.4
 * §6.2), and prints the tag-word and title-word shares of the requests. Run on demand with
 * `-Doverlap.generate=true`.
 */
class OverlapReferenceGenerator {

  @Test
  @EnabledIfSystemProperty(named = "overlap.generate", matches = "true")
  fun writeTheOverlapReference() {
    val evaluation = Paths.get(System.getProperty("repo.dir") ?: "..").resolve("evaluation")
    val corpusV1 = evaluation.resolve("corpus-v1")
    val corpusV2 = evaluation.resolve("corpus-v2")
    val smoke = evaluation.resolve("smoke-v1")

    val prior = linkedMapOf<String, List<Scenario>>()
    prior["corpus-v1"] = CorpusFiles.loadAll(corpusV1)
    prior["tasks"] = ScenarioFiles.loadAll(evaluation.resolve("tasks"))
    if (Files.isDirectory(smoke)) prior["smoke-v1"] = CorpusFiles.loadAll(smoke, graded = false)
    val sidecar =
      PizcoJson.decodeFromString<Map<String, RequestConstraints>>(
        corpusV2.resolve("PRIOR-CONSTRAINTS.json").readText()
      )

    println("corpus-v1 word shares: ${Overlap.wordShares(prior.getValue("corpus-v1"))}")
    val candidates = CorpusFiles.loadAll(corpusV2)
    if (candidates.isNotEmpty()) println("corpus-v2 word shares: ${Overlap.wordShares(candidates)}")

    val definitions = Overlap.familyDefinitions(corpusV1.resolve("CORPUS.md").readText())
    corpusV2.resolve("OVERLAP.md").writeText(Overlap.reference(prior, sidecar, definitions))
  }
}
