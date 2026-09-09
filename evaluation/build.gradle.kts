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
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  testImplementation(kotlin("test"))
  testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
  useJUnitPlatform()
  systemProperty("scenarios.dir", layout.projectDirectory.dir("scenarios").asFile.path)
}
