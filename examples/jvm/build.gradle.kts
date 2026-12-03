plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.ktfmt)
  application
}

ktfmt { googleStyle() }

// The release under test. Required, with no default: a consumer states the version it consumes.
val pizcoVersion: String =
  providers.gradleProperty("pizcoVersion").orNull ?: error("pass -PpizcoVersion=<release version>")

application { mainClass.set("es.wiyarmir.pizco.example.jvm.DinnerDemoKt") }

dependencies {
  implementation("es.wiyarmir.pizco:pizco-core:$pizcoVersion")
  implementation("es.wiyarmir.pizco:pizco-model-http:$pizcoVersion")
  implementation("es.wiyarmir.pizco:shared-domain:$pizcoVersion")
  // On the main classpath: the scripted model is how a host drives a session without a model.
  implementation("es.wiyarmir.pizco:pizco-testing:$pizcoVersion")
  // The HTTP adapter takes a caller-owned Ktor client.
  implementation(libs.ktor.client.core)
  testImplementation(kotlin("test"))
  testImplementation(libs.kotlinx.coroutines.test)
  // DinnerFixtureAuthoring records the fixture through MockEngine.
  testImplementation(libs.ktor.client.mock)
}

tasks.test { useJUnitPlatform() }

// The suite reports before the demo runs when both are requested.
tasks.named("run") { mustRunAfter(tasks.test) }
