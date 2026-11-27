plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.ktfmt)
  application
}

ktfmt { googleStyle() }

kotlin { jvmToolchain(21) }

application { mainClass.set("es.wiyarmir.pizco.evaluation.MainKt") }

dependencies {
  implementation(project(":pizco-core"))
  implementation(project(":pizco-testing"))
  implementation(project(":examples:shared-domain"))
  implementation(project(":pizco-model-http"))
  // The desktop llama corpus of design §6.1 runs the very same engine binding the apps embed.
  implementation(project(":pizco-model-llama"))
  implementation(libs.ktor.client.cio)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  testImplementation(kotlin("test"))
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.ktor.client.mock)
}

tasks.test {
  useJUnitPlatform()
  systemProperty("scenarios.dir", layout.projectDirectory.dir("scenarios").asFile.path)
  val taskDir = layout.projectDirectory.dir("tasks")
  inputs.dir(taskDir).withPropertyName("tasks").withPathSensitivity(PathSensitivity.RELATIVE)
  systemProperty("tasks.dir", taskDir.asFile.path)
  // `DesktopLlamaScriptTest` dry-runs the committed script from the repository root, which is
  // where a maintainer runs it; declared as an input so editing it re-runs the suite.
  val desktopLlama = layout.projectDirectory.file("desktop-llama.sh")
  inputs
    .file(desktopLlama)
    .withPropertyName("desktopLlama")
    .withPathSensitivity(PathSensitivity.RELATIVE)
  // `CorpusCampaignScriptTest` dry-runs the campaign script the same way.
  inputs
    .file(layout.projectDirectory.file("corpus-campaign.sh"))
    .withPropertyName("corpusCampaign")
    .withPathSensitivity(PathSensitivity.RELATIVE)
  systemProperty("repo.dir", rootProject.projectDir.path)
  // The comparison suite reads the committed run sets from the source tree, the way the HTTP
  // module reads its fixtures (R-61). Declared as inputs as well as a property: editing a
  // committed report must re-run the suite. Only the run sets a test reads are inputs, so a
  // campaign writing its own directory under `reports/` does not invalidate the suite.
  val reports = layout.projectDirectory.dir("reports")
  for (set in
    listOf(
      "2026-09-10-qwen3.5-9b-all",
      "2026-09-10-qwen3.5-9b-state-dependent",
      "2026-09-10-qwen3.8-27b-all",
      "2026-09-10-qwen3.8-27b-state-dependent",
    )) {
    inputs
      .dir(reports.dir(set))
      .withPropertyName("reports/$set")
      .withPathSensitivity(PathSensitivity.RELATIVE)
  }
  // `HistoricalCompatibilityTest` (M4.4 §1.8) decodes the three 2026-11-25 manifests and one eval-1
  // attempt record, and hashes the development tasks against them.
  for (set in
    listOf(
      "2026-11-25-corpus-v1-eval-1",
      "2026-11-25-development-benchmark-eval-1",
      "2026-11-25-development-benchmark-eval-1-scoping",
    )) {
    inputs
      .file(reports.file("$set/campaign.json"))
      .withPropertyName("reports/$set/campaign.json")
      .withPathSensitivity(PathSensitivity.RELATIVE)
  }
  inputs
    .file(
      reports.file(
        "2026-11-25-corpus-v1-eval-1/attempts/01-quick-trio-for-two/r1/candidate-all-constrained.json"
      )
    )
    .withPropertyName("reports/2026-11-25-corpus-v1-eval-1/attempt")
    .withPathSensitivity(PathSensitivity.RELATIVE)
  // `RunnerLogTest.historicalProgressDecodesIdentically` (M4.4 §1.4) re-encodes eval-1's progress.
  inputs
    .file(reports.file("2026-11-25-corpus-v1-eval-1/progress.json"))
    .withPropertyName("reports/2026-11-25-corpus-v1-eval-1/progress.json")
    .withPathSensitivity(PathSensitivity.RELATIVE)
  systemProperty("reports.dir", reports.asFile.path)
  // `SmokeRecordsTest` (M4.4 Task 13) and `SmokeModeTest` read the committed smoke run 1, through a
  // copy; `recordedContract` reads its manifest.
  val smokeRun = reports.dir("2026-11-26-smoke-v1/run-1")
  inputs
    .dir(smokeRun)
    .withPropertyName("reports/2026-11-26-smoke-v1/run-1")
    .withPathSensitivity(PathSensitivity.RELATIVE)
  systemProperty("smoke.run.dir", smokeRun.asFile.path)
  // `ShippedContractIdentityTest` (M4.4 Task 19) compares the shipped identities with batch 1's and
  // eval-2's records and the instructions hash with every M4.4 manifest: smoke run 1's (an input
  // above), both development batches' and eval-2's.
  for (set in
    listOf(
      "2026-11-26-development-v2-batch-1",
      "2026-11-26-development-v2-batch-2",
      "2026-11-27-corpus-v2-eval-2",
    )) {
    inputs
      .file(reports.file("$set/campaign.json"))
      .withPropertyName("reports/$set/campaign.json")
      .withPathSensitivity(PathSensitivity.RELATIVE)
  }
  // The M4.3 corpus and its records (`CORPUS.md`, `INGREDIENTS.md`), read from the source tree.
  val corpus = layout.projectDirectory.dir("corpus-v1")
  inputs.dir(corpus).withPropertyName("corpus").withPathSensitivity(PathSensitivity.RELATIVE)
  systemProperty("corpus.dir", corpus.asFile.path)
  // corpus-v2 (M4.4 §6): its records, the prior-constraint sidecar and the overlap reference.
  val corpus2 = layout.projectDirectory.dir("corpus-v2")
  inputs.dir(corpus2).withPropertyName("corpus2").withPathSensitivity(PathSensitivity.RELATIVE)
  systemProperty("corpus2.dir", corpus2.asFile.path)
  // The corpus-graded development copy (M4.4 §1.9), the selection set of M4.4.
  val development = layout.projectDirectory.dir("development-v2")
  inputs
    .dir(development)
    .withPropertyName("development")
    .withPathSensitivity(PathSensitivity.RELATIVE)
  systemProperty("development.dir", development.asFile.path)
  // The never-scored smoke set (M4.4 §1.10): `SmokeSetTest`, and the overlap reference and its
  // currency test, which list the smoke tasks among the prior sets.
  val smoke = layout.projectDirectory.dir("smoke-v1")
  inputs.dir(smoke).withPropertyName("smoke").withPathSensitivity(PathSensitivity.RELATIVE)
  systemProperty("smoke.dir", smoke.asFile.path)
  // `-Dcorpus.generate=true` runs the on-demand candidate generator (`CorpusGenerator`).
  providers.systemProperty("corpus.generate").orNull?.let { systemProperty("corpus.generate", it) }
  // `-Doverlap.generate=true` writes `corpus-v2/OVERLAP.md` (`OverlapReferenceGenerator`).
  providers.systemProperty("overlap.generate").orNull?.let {
    systemProperty("overlap.generate", it)
  }
}

// So the documented command line (`--scenarios evaluation/scenarios`) resolves relative paths the
// way the person typing it at the repository root expects.
tasks.named<JavaExec>("run") { workingDir = rootProject.projectDir }
