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
  systemProperty("tasks.dir", layout.projectDirectory.dir("tasks").asFile.path)
}

// So the documented command line (`--scenarios evaluation/scenarios`) resolves relative paths the
// way the person typing it at the repository root expects.
tasks.named<JavaExec>("run") { workingDir = rootProject.projectDir }
